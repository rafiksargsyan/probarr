package com.rsargsyan.probarr.main_ctx.core.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rsargsyan.probarr.main_ctx.Config;
import com.rsargsyan.probarr.main_ctx.core.domain.aggregate.Episode;
import com.rsargsyan.probarr.main_ctx.core.domain.localentity.AudioTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.localentity.SubtitleTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.service.MediaMetadataParser;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AddReleaseResult;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioVoiceType;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.BlacklistReason;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.TorrentTracker;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Release;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.ReleaseCandidate;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsType;
import com.rsargsyan.probarr.main_ctx.core.ports.client.GrabberrClient;
import com.rsargsyan.probarr.main_ctx.core.ports.client.ObjectStorageClient;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.EpisodeRepository;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.SeasonRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

@Slf4j
@Service
public class EpisodeProcessorTransactionService {

  private final EpisodeRepository episodeRepository;
  private final SeasonRepository seasonRepository;
  private final GrabberrClient grabberrClient;
  private final ObjectStorageClient objectStorageClient;
  private final ObjectMapper objectMapper;
  private final HttpClient httpClient;
  private final Config config;

  @Autowired
  public EpisodeProcessorTransactionService(EpisodeRepository episodeRepository,
                                             SeasonRepository seasonRepository,
                                             GrabberrClient grabberrClient,
                                             ObjectStorageClient objectStorageClient,
                                             ObjectMapper objectMapper,
                                             Config config) {
    this.episodeRepository = episodeRepository;
    this.seasonRepository = seasonRepository;
    this.grabberrClient = grabberrClient;
    this.objectStorageClient = objectStorageClient;
    this.objectMapper = objectMapper;
    this.config = config;
    this.httpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(config.jackettTorrentDownloadTimeoutSeconds))
        .build();
  }

  @Transactional
  public void processEpisode(Long episodeId) {
    Episode episode = episodeRepository.findById(episodeId)
        .orElseThrow(() -> new IllegalArgumentException("Episode not found: " + episodeId));

    if (episode.getReleaseCandidates().isEmpty()) return;

    List<ReleaseCandidate> candidates = episode.getReleaseCandidates().stream()
        .sorted(releaseCandidateComparator())
        .toList();

    String label = episodeLabel(episode);
    boolean shouldBreak = false;

    for (int i = 0; i < candidates.size(); i++) {
      ReleaseCandidate rc = candidates.get(i);
      if (episode.isBlacklisted(rc.infoHash())) continue;
      if (episode.isWhiteListed(rc.infoHash())) continue;
      if (episode.isOnCoolDown(rc.infoHash())) continue;
      // Excluded from the legacy algorithm (AV1, Dolby Vision, LQ group, low-bitrate BluRay):
      // processed like any other candidate, stored as a non-legacy release
      boolean legacy = !rc.excludedFromLegacy();
      if (rc.tracker() != null && rc.tracker().isLanguageSpecific()
          && rc.tracker() != TorrentTracker.RUTOR
          && rc.tracker() != TorrentTracker.RUTRACKER_ORG
          && rc.tracker() != TorrentTracker.RUTRACKER_RU
          && rc.tracker() != TorrentTracker.KINOZAL) {
        boolean betterAlreadyAccepted = false;
        for (int j = 0; j < i; j++) {
          ReleaseCandidate prevRc = candidates.get(j);
          if (rc.tracker() == prevRc.tracker()
              && !prevRc.excludedFromLegacy()
              && episode.isAcceptedByLegacy(prevRc.infoHash())) {
            betterAlreadyAccepted = true;
            break;
          }
        }
        if (betterAlreadyAccepted) {
          // Superseded only in the legacy algorithm: still processed and added to the release
          // list, but as a non-legacy release
          log.debug("rc={} for episode='{}' superseded by better release from same tracker, processing as non-legacy",
              rc.infoHash(), label);
          legacy = false;
        }
      }

      try {
        // Once we know grabberr's own id for this candidate's torrent, always look it up by id -
        // grabberr's resolved infoHash (known only after magnet/torrent resolution) can differ
        // from what the indexer originally reported at search time, which would otherwise make
        // the candidate permanently unfindable via findByInfoHash after a successful submission.
        Optional<GrabberrClient.TorrentDownloadDTO> torrentOpt = rc.torrentDownloadId() != null
            ? grabberrClient.findById(rc.torrentDownloadId())
            : grabberrClient.findByInfoHash(rc.infoHash());

        if (torrentOpt.isEmpty()) {
          log.info("Submitting torrent for rc={} episode='{}'", rc.infoHash(), label);
          try {
            GrabberrClient.TorrentDownloadDTO submitted;
            if (rc.downloadUrl().startsWith("magnet:")) {
              submitted = grabberrClient.submitTorrent(rc.downloadUrl());
            } else {
              String magnetOrNull = resolveRedirectToMagnet(rc.downloadUrl());
              if (magnetOrNull != null) {
                submitted = grabberrClient.submitTorrent(magnetOrNull);
              } else {
                byte[] torrentBytes = fetchTorrentBytes(rc.downloadUrl());
                submitted = grabberrClient.submitTorrentFile(torrentBytes);
              }
            }
            episode.updateReleaseCandidateTorrentId(rc.infoHash(), submitted.id());
          } catch (org.springframework.web.client.HttpClientErrorException e) {
            log.warn("Permanent error submitting torrent rc={}: {}, adding to cool-down", rc.infoHash(), e.getMessage());
            episode.addToCoolDown(rc.infoHash());
          } catch (java.net.http.HttpTimeoutException e) {
            log.warn("Timed out fetching torrent rc={}: {}, adding to cool-down", rc.infoHash(), e.getMessage());
            episode.addToCoolDown(rc.infoHash());
          } catch (Exception e) {
            log.warn("Failed to submit torrent rc={}: {}, will retry next cycle", rc.infoHash(), e.getMessage());
          }
          shouldBreak = true;
        } else {
          if (rc.torrentDownloadId() == null) {
            episode.updateReleaseCandidateTorrentId(rc.infoHash(), torrentOpt.get().id());
          }
          GrabberrClient.TorrentDownloadDTO torrent = torrentOpt.get();

          if (torrent.status() == GrabberrClient.TorrentStatus.QUEUED
              || torrent.status() == GrabberrClient.TorrentStatus.FETCHING_METADATA) {
            int timeoutSeconds = torrent.status() == GrabberrClient.TorrentStatus.QUEUED
                ? config.queuedTimeoutSeconds
                : config.metadataFetchTimeoutSeconds;
            // FETCHING_METADATA counts from when fetching started (older grabberr doesn't send it:
            // fall back to the submission time, as before)
            Instant since = torrent.status() == GrabberrClient.TorrentStatus.FETCHING_METADATA
                && torrent.fetchingMetadataAt() != null
                ? torrent.fetchingMetadataAt()
                : torrent.createdAt();
            Instant deadline = since != null ? since.plusSeconds(timeoutSeconds) : null;
            if (deadline != null && Instant.now().isAfter(deadline)) {
              log.warn("Torrent rc={} stuck in {} past timeout, moving to cool-down",
                  rc.infoHash(), torrent.status());
              deleteTorrentDownloadQuietly(torrent.id(), rc.infoHash());
              episode.addToCoolDown(rc.infoHash());
            } else {
              shouldBreak = true;
            }
          } else if (torrent.status() == GrabberrClient.TorrentStatus.FAILED) {
            log.warn("Torrent rc={} failed metadata fetch, blacklisting", rc.infoHash());
            episode.addToBlackList(rc.infoHash(), BlacklistReason.TORRENT_FAILED);
            deleteTorrentDownloadQuietly(torrent.id(), rc.infoHash());
          } else { // READY
            boolean singleSeason = seasonRepository.findByTvShowId(episode.getTvShow().getId()).size() == 1;
            GrabberrClient.TorrentFile mediaFile = findMediaFile(torrent.files(), episode, episode.getTvShow().getNames(), singleSeason);
            if (mediaFile == null) {
              log.warn("No media file found for rc={} episode='{}', blacklisting", rc.infoHash(), label);
              episode.addToBlackList(rc.infoHash(), BlacklistReason.NO_MEDIA_FILE);
              deleteTorrentDownloadQuietly(torrent.id(), rc.infoHash());
            } else {
              // The size limit belongs to the legacy algorithm only: a larger file is still
              // processed and added to the release list, as a non-legacy release
              if (legacy && mediaFile.sizeBytes() > config.maxFileSizeBytes) {
                log.info("Media file larger than legacy limit ({} bytes > {} bytes) for rc={}, processing as non-legacy",
                    mediaFile.sizeBytes(), config.maxFileSizeBytes, rc.infoHash());
                legacy = false;
              }
              GrabberrClient.FileDownloadDTO fileStatus = grabberrClient.getFileStatus(torrent.id(), mediaFile.index());
              if (fileStatus == null) {
                log.info("Claiming file index={} for rc={}", mediaFile.index(), rc.infoHash());
                grabberrClient.claimFile(torrent.id(), mediaFile.index());
                shouldBreak = true;
              } else if (fileStatus.status() == GrabberrClient.FileDownloadStatus.DOWNLOADED
                  || fileStatus.status() == GrabberrClient.FileDownloadStatus.DONE
                  || isStillDownloadingWithMetadata(fileStatus)) {
                // Prefer the metadata grabberr captured when the download finished. Without it
                // (grabberr's own ffprobe failed), the file has to be cached so it can be probed
                // from S3 - whether or not caching is enabled.
                String metadata = fileStatus.metadata();
                if (metadata == null && fileStatus.signedUrl() == null) {
                  log.info("No grabberr metadata for rc={}, requesting S3 cache to probe it", rc.infoHash());
                  grabberrClient.cacheFile(torrent.id(), mediaFile.index());
                } else {
                  if (metadata == null) {
                    metadata = probeSignedUrl(fileStatus.signedUrl(), rc);
                  }
                  // null = accepted, otherwise why the release was rejected
                  BlacklistReason rejection = metadata == null
                      ? BlacklistReason.PROBE_FAILED
                      : processMediaFile(episode, rc, mediaFile, fileStatus, metadata, legacy);
                  if (rejection == null) {
                    episode.addToWhiteList(rc.infoHash());
                  } else {
                    episode.addToBlackList(rc.infoHash(), rejection);
                  }
                  // Only releases the legacy algorithm accepted are cached
                  if (!config.fileCachingEnabled || !episode.isAcceptedByLegacy(rc.infoHash())) {
                    unclaimFileAfterCommit(torrent.id(), mediaFile.index(), rc.infoHash());
                  } else if (fileStatus.status() == GrabberrClient.FileDownloadStatus.DOWNLOADED
                      || isStillDownloadingWithMetadata(fileStatus)) {
                    // Still downloading: the cache request is recorded and grabberr caches the
                    // file once it's downloaded
                    requestCacheQuietly(torrent.id(), mediaFile.index(), rc.infoHash());
                  }
                }
                shouldBreak = true;
              } else if (fileStatus.status() == GrabberrClient.FileDownloadStatus.FAILED) {
                log.warn("File download failed for rc={}, blacklisting", rc.infoHash());
                episode.addToBlackList(rc.infoHash(), BlacklistReason.FILE_DOWNLOAD_FAILED);
                unclaimFileQuietly(torrent.id(), mediaFile.index(), rc.infoHash());
              } else {
                boolean timedOut = isFileDownloadTimedOut(fileStatus, mediaFile.sizeBytes());
                if (timedOut) {
                  log.warn("File download timed out for rc={} status={}, unclaiming and moving to cool-down",
                      rc.infoHash(), fileStatus.status());
                  unclaimFileQuietly(torrent.id(), mediaFile.index(), rc.infoHash());
                  episode.addToCoolDown(rc.infoHash());
                } else {
                  shouldBreak = true;
                }
              }
            }
          }
        }
      } catch (ResourceAccessException e) {
        log.warn("Grabberr unreachable while processing rc={} for episode '{}': {}",
            rc.infoHash(), label, e.getMessage());
        shouldBreak = true;
      } catch (Exception e) {
        log.error("Error processing rc={} for episode '{}': {}", rc.infoHash(), label, e.getMessage());
        episode.addToBlackList(rc.infoHash(), BlacklistReason.PROCESSING_ERROR);
      }

      if (shouldBreak) break;
    }

    boolean allDone = candidates.stream().allMatch(rc ->
        episode.isBlacklisted(rc.infoHash())
        || episode.isWhiteListed(rc.infoHash())
        || episode.isOnCoolDown(rc.infoHash()));
    if (allDone) {
      // Candidates kept for direct-stream selection (excluded from legacy) and those on cool-down
      // (retried once it's cleared) stay; only settled ones are dropped
      // Logged only when something was dropped: kept candidates make this true on every pass
      int dropped = episode.removeSettledReleaseCandidates();
      if (dropped > 0) {
        log.info("All candidates processed for episode '{}': dropped {} settled, kept {} (cool-down or excluded from legacy)",
            label, dropped, episode.getReleaseCandidates().size());
      }
    }

    episodeRepository.save(episode);
  }

  /**
   * Finds the media file in the torrent that corresponds to this episode.
   * For multi-episode torrents, matches by episode number in the filename (e.g. E03, E003).
   *
   * @param singleSeason true if the show has exactly one season - allows falling back to a bare
   *                     "EP07"/"E07" filename prefix with no season marker at all, since there's
   *                     no other season it could ambiguously mean (safe here even without the
   *                     extra care that same fallback needs at release-title level, since by
   *                     this point the torrent is already a confirmed candidate for one season).
   */
  private GrabberrClient.TorrentFile findMediaFile(List<GrabberrClient.TorrentFile> files, Episode episode,
                                                    List<String> showNames, boolean singleSeason) {
    List<GrabberrClient.TorrentFile> videoFiles = files.stream()
        .filter(f -> {
          String name = f.name().toLowerCase();
          return (name.endsWith(".mkv") || name.endsWith(".mp4") || name.endsWith(".avi"))
              && !name.contains("sample");
        })
        .toList();

    if (videoFiles.isEmpty()) return null;

    // Single file: return it directly
    if (videoFiles.size() == 1) return videoFiles.get(0);

    Integer epNum = episode.getEpisodeNumber();
    Integer absNum = episode.getAbsoluteNumber();
    Integer seasonNum = episode.getSeasonNumber();
    boolean isAnime = episode.getTvShow().isAnime();

    if (epNum != null || absNum != null) {
      int num = epNum != null ? epNum : absNum;
      int season = seasonNum != null ? seasonNum : 1;

      // Pattern 1: s01e05 format, also with a separator before the E: s01.e05, s01 e05, s01_e05
      Pattern sxePattern = Pattern.compile(
          String.format("s0*%d[\\s._-]*e0*%d[^\\d]", season, num), Pattern.CASE_INSENSITIVE);
      // Pattern 2: 1x05 format
      Pattern nxnPattern = Pattern.compile(
          String.format("0*%dx0*%d[^\\d]", season, num), Pattern.CASE_INSENSITIVE);
      // Pattern 3: season + bare dash + number, no "E" marker at all - "S2 - 12" meaning
      // "season 2, episode 12" (BD-batch groups like Moozzi2 commonly name files this way). The
      // season marker is what signals relative numbering here - it's the same reasoning the
      // release-title resolver's seasonDashEp tier already relies on for the identical shape.
      Pattern seasonDashPattern = Pattern.compile(
          String.format("s0*%d\\s*-\\s*0*%d(?!\\d)", season, num), Pattern.CASE_INSENSITIVE);

      // First pass: match against full path
      List<GrabberrClient.TorrentFile> candidates = videoFiles.stream()
          .filter(f -> {
            String name = f.name().toLowerCase();
            return sxePattern.matcher(name).find() || nxnPattern.matcher(name).find()
                || seasonDashPattern.matcher(name).find();
          })
          .collect(java.util.stream.Collectors.toList());

      // Second pass: if multiple, narrow down to base filename only
      if (candidates.size() > 1) {
        candidates = candidates.stream()
            .filter(f -> {
              String name = f.name().toLowerCase();
              int slash = name.lastIndexOf('/');
              String baseName = slash >= 0 ? name.substring(slash + 1) : name;
              return sxePattern.matcher(baseName).find() || nxnPattern.matcher(baseName).find()
                  || seasonDashPattern.matcher(baseName).find();
            })
            .collect(java.util.stream.Collectors.toList());
      }

      if (candidates.size() == 1) return candidates.get(0);

      // Fallback: <show title><separator><number>: "Jujutsu Kaisen 05" (spaced) or
      // "Planet.Earth.10" (dotted scene-style naming) - try both forms of each name, and accept
      // either whitespace or a dot as the separator between the matched name and the number.
      // This pattern has no season qualifier, so for anime shows it must key on the absolute
      // number (unique across the whole show) rather than the season-relative one: in a batch
      // that numbers files absolutely, "<title> 17" means absolute episode 17, not season-
      // relative episode 17, and trying the relative number here would risk a confident match
      // against a different, real episode. When absNum == num (season 1) this is still just one
      // number either way, so no case is lost by preferring absNum.
      int titleNum = (isAnime && absNum != null) ? absNum : num;
      for (String showName : showNames) {
        String dottedName = showName.replaceAll("\\s+", ".");
        for (String nameVariant : new java.util.LinkedHashSet<>(List.of(showName, dottedName))) {
          Pattern titlePattern = Pattern.compile(
              Pattern.quote(nameVariant) + "[\\s.]+0*" + titleNum + "(?!\\d)",
              Pattern.CASE_INSENSITIVE);
          List<GrabberrClient.TorrentFile> titleMatched = videoFiles.stream()
              .filter(f -> titlePattern.matcher(f.name()).find())
              .toList();
          if (titleMatched.size() == 1) return titleMatched.get(0);
        }
      }

      // Bare "E41"/"EP41" or "Episode 41" with no show title in the filename at all - anime
      // shows only, keyed on the absolute number and not gated by singleSeason: unlike a bare
      // season-relative number (ambiguous across seasons without the singleSeason guard below),
      // an absolute episode number is unique across the whole show regardless of season count.
      // Anime batches/BDRips commonly number files by this absolute count with no season marker
      // at all, e.g. "[VCB-Studio] Jujutsu Kaisen 41 [BDRip 1080p x265 FLAC].mkv".
      if (isAnime && absNum != null) {
        Pattern bareAbsEpPattern = Pattern.compile("(?<![a-zA-Z0-9])ep?0*" + absNum + "(?!\\d)", Pattern.CASE_INSENSITIVE);
        List<GrabberrClient.TorrentFile> bareAbsMatched = videoFiles.stream()
            .filter(f -> bareAbsEpPattern.matcher(f.name()).find())
            .toList();
        if (bareAbsMatched.size() == 1) return bareAbsMatched.get(0);

        Pattern bareAbsWordPattern = Pattern.compile("(?<![a-zA-Z0-9])episode[\\s.]*0*" + absNum + "(?!\\d)", Pattern.CASE_INSENSITIVE);
        List<GrabberrClient.TorrentFile> bareAbsWordMatched = videoFiles.stream()
            .filter(f -> bareAbsWordPattern.matcher(f.name()).find())
            .toList();
        if (bareAbsWordMatched.size() == 1) return bareAbsWordMatched.get(0);
      }

      // Single-season shows only: bare "EP07"/"E07" with no season marker and no show title in
      // the filename at all (e.g. a localized title): "EP07.Великие равнины (Great Plains).mkv"
      if (singleSeason) {
        // (?<![a-zA-Z0-9]) instead of \b - \b treats '_' as a word character (no boundary
        // between '_' and 'e'), which would silently miss underscore-separated scene names
        // like "PE_II_EP01_ISLANDS...".
        Pattern bareEpPattern = Pattern.compile("(?<![a-zA-Z0-9])ep?0*" + num + "(?!\\d)", Pattern.CASE_INSENSITIVE);
        List<GrabberrClient.TorrentFile> bareMatched = videoFiles.stream()
            .filter(f -> bareEpPattern.matcher(f.name()).find())
            .toList();
        if (bareMatched.size() == 1) return bareMatched.get(0);

        // Same idea, spelled-out word instead of the "E"/"EP" abbreviation: "Episode3",
        // "Episode 3", "Episode.3".
        Pattern bareEpisodeWordPattern = Pattern.compile("(?<![a-zA-Z0-9])episode[\\s.]*0*" + num + "(?!\\d)", Pattern.CASE_INSENSITIVE);
        List<GrabberrClient.TorrentFile> bareWordMatched = videoFiles.stream()
            .filter(f -> bareEpisodeWordPattern.matcher(f.name()).find())
            .toList();
        if (bareWordMatched.size() == 1) return bareWordMatched.get(0);
      }
    }

    return null;
  }

  /**
   * Grabberr can read a large file's metadata before the download finishes (through TorBox). The
   * release is then judged right away; unclaiming it afterwards stops the download.
   */
  private static boolean isStillDownloadingWithMetadata(GrabberrClient.FileDownloadDTO fileStatus) {
    return (fileStatus.status() == GrabberrClient.FileDownloadStatus.SUBMITTED
        || fileStatus.status() == GrabberrClient.FileDownloadStatus.DOWNLOADING)
        && fileStatus.metadata() != null;
  }

  private boolean isFileDownloadTimedOut(GrabberrClient.FileDownloadDTO fileStatus, long fileSizeBytes) {
    if (fileStatus.status() == GrabberrClient.FileDownloadStatus.SUBMITTED) {
      return fileStatus.createdAt() != null
          && Instant.now().isAfter(fileStatus.createdAt().plusSeconds(config.fileSubmittedTimeoutSeconds));
    }

    if (fileStatus.status() == GrabberrClient.FileDownloadStatus.TRANSFERRING) {
      Instant baseline = fileStatus.transferringStartedAt() != null
          ? fileStatus.transferringStartedAt()
          : fileStatus.createdAt();
      if (baseline == null) return false;
      long elapsedSeconds = Instant.now().getEpochSecond() - baseline.getEpochSecond();
      return elapsedSeconds > config.fileTransferringTimeoutSeconds;
    }

    Instant baseline = fileStatus.downloadingAt() != null
        ? fileStatus.downloadingAt()
        : fileStatus.createdAt();
    if (baseline == null) return false;

    long elapsedSeconds = Instant.now().getEpochSecond() - baseline.getEpochSecond();

    if (elapsedSeconds > config.fileDownloadingTimeoutSeconds) return true;

    if (elapsedSeconds >= config.fileProgressObservationSeconds) {
      float progress = fileStatus.progress() != null ? fileStatus.progress() : 0f;
      long downloadedBytes = (long) (progress * fileSizeBytes);
      long speedBytesPerSecond = downloadedBytes / elapsedSeconds;
      if (speedBytesPerSecond < config.fileMinDownloadSpeedBytes) {
        log.warn("File download too slow: {} B/s (min {} B/s)", speedBytesPerSecond, config.fileMinDownloadSpeedBytes);
        return true;
      }
    }

    return false;
  }

  /** Runs ffprobe on the cached S3 copy. Only used when grabberr has no metadata for the file. */
  private String probeSignedUrl(String signedUrl, ReleaseCandidate rc) {
    try {
      ProcessBuilder pb = new ProcessBuilder(
          "ffprobe", "-v", "quiet", "-print_format", "json", "-show_format", "-show_streams", signedUrl);
      pb.redirectErrorStream(true);
      Process process = pb.start();
      String output = new String(process.getInputStream().readAllBytes());
      int exitCode = process.waitFor();
      if (exitCode != 0) {
        log.warn("ffprobe failed (exit={}) for rc={}: {}", exitCode, rc.infoHash(), output.strip());
        return null;
      }
      return output;
    } catch (Exception e) {
      log.error("ffprobe failed for rc={}: {}", rc.infoHash(), e.getMessage());
      return null;
    }
  }

  /** Returns null if the release was accepted, otherwise the reason it was rejected. */
  private BlacklistReason processMediaFile(Episode episode, ReleaseCandidate rc,
                                   GrabberrClient.TorrentFile mediaFile,
                                   GrabberrClient.FileDownloadDTO fileStatus,
                                   String metadataJson,
                                   boolean legacy) {
    try {
      JsonNode root = objectMapper.readTree(metadataJson);
      JsonNode streams = root.path("streams");
      JsonNode format = root.path("format");

      if (streams.isEmpty() || !"video".equals(streams.get(0).path("codec_type").asText())) {
        log.warn("First stream is not video for rc={}", rc.infoHash());
        return BlacklistReason.NO_VIDEO_STREAM;
      }

      JsonNode videoStream = streams.get(0);
      Integer width = videoStream.hasNonNull("width") ? videoStream.get("width").asInt() : null;
      Integer height = videoStream.hasNonNull("height") ? videoStream.get("height").asInt() : null;

      boolean hasAudio = false;
      for (JsonNode s : streams) {
        if ("audio".equals(s.path("codec_type").asText())) { hasAudio = true; break; }
      }
      if (!hasAudio) {
        log.warn("No audio stream for rc={}", rc.infoHash());
        return BlacklistReason.NO_AUDIO_STREAM;
      }

      int runtimeSeconds = 0;
      String durationStr = format.path("duration").asText(null);
      if (durationStr != null) {
        double duration = Double.parseDouble(durationStr);
        if (episode.getRuntimeSeconds() != null && episode.getRuntimeSeconds() > 0) {
          double expected = episode.getRuntimeSeconds();
          if (Math.abs(duration - expected) > 0.25 * expected) {
            log.warn("Duration mismatch for rc={}: got {}s expected ~{}s", rc.infoHash(), (int) duration, (int) expected);
            return BlacklistReason.DURATION_MISMATCH;
          }
        }
        runtimeSeconds = (int) duration;
      }

      List<AudioTrack> audioTracks = MediaMetadataParser.extractAudioTracks(streams, episode.getTvShow().getOriginalLocale());
      // Same check as before: judged on the tracks the legacy algorithm uses
      if (audioTracks.stream().noneMatch(AudioTrack::inLegacy)) {
        log.warn("No audio tracks with detectable language for rc={}, blacklisting", rc.infoHash());
        return BlacklistReason.NO_AUDIO_TRACKS;
      }
      List<SubtitleTrack> subtitleTracks = MediaMetadataParser.extractSubtitleTracks(streams, episode.getTvShow().getOriginalLocale());

      String torrentSource = resolveTorrentSource(rc.infoHash());

      Release release = new Release(rc.infoHash(), mediaFile.name(),
          fileSizeBytes(fileStatus, mediaFile), rc.resolution(), width, height, rc.ripType(), null,
          runtimeSeconds, audioTracks, subtitleTracks, Instant.now(), torrentSource, mediaFile.index(), null, rc.seeders(),
          MediaMetadataParser.parseMediaInfo(root), legacy, null);

      AddReleaseResult result = episode.addRelease(release);
      log.info("Release for episode '{}' rc={}: {}", episodeLabel(episode), rc.infoHash(),
          result.accepted() ? "accepted" : "already in the release list");
      for (Release replaced : result.replacedReleases()) {
        unclaimReplacedRelease(replaced);
      }
      // Every valid release is kept; addRelease only declines one whose infohash is already in
      // the release list - a duplicate, so it's whitelisted like an accepted one
      return null;

    } catch (Exception e) {
      log.error("processMediaFile failed for rc={}: {}", rc.infoHash(), e.getMessage());
      return BlacklistReason.PROCESSING_ERROR;
    }
  }

  // No fallback to null here on purpose: a Release with no torrentSource is unusable (q62 can
  // never grab it), so a failure to resolve it must abort the whole release creation instead of
  // silently producing a broken Release - propagates to processMediaFile's own catch, which
  // rejects the file and lets it be retried next cycle rather than getting stuck half-created.
  private String resolveTorrentSource(String infoHash) throws IOException, InterruptedException {
    GrabberrClient.TorrentSourceDTO sourceDto = grabberrClient.getTorrentSourceByHash(infoHash);
    String value = sourceDto.value();
    if (value == null) {
      throw new IllegalStateException("Grabberr returned no torrent source for infoHash=" + infoHash);
    }
    if (value.startsWith("magnet:")) return value;
    String s3Key = "torrents/" + infoHash + ".torrent";
    byte[] torrentBytes = fetchTorrentBytes(value);
    objectStorageClient.upload(s3Key, torrentBytes, "application/x-bittorrent");
    return s3Key;
  }

  private String resolveRedirectToMagnet(String downloadUrl) throws IOException, InterruptedException {
    HttpRequest request = HttpRequest.newBuilder()
        .uri(URI.create(downloadUrl))
        .timeout(Duration.ofSeconds(config.jackettTorrentDownloadTimeoutSeconds))
        .GET()
        .build();
    HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
    if (response.statusCode() == 301 || response.statusCode() == 302) {
      String location = response.headers().firstValue("Location").orElse(null);
      if (location != null && location.startsWith("magnet:")) return location;
    }
    return null;
  }

  private byte[] fetchTorrentBytes(String downloadUrl) throws IOException, InterruptedException {
    HttpRequest request = HttpRequest.newBuilder()
        .uri(URI.create(downloadUrl))
        .timeout(Duration.ofSeconds(config.jackettTorrentDownloadTimeoutSeconds))
        .GET()
        .build();
    HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
    if (response.statusCode() == 404) {
      // Jackett's download-link cache entry has expired/is gone - retrying the same URL can
      // never succeed, so treat it as permanent (routes to cool-down, not infinite retry).
      throw HttpClientErrorException.create(HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, new byte[0], null);
    }
    byte[] bytes = response.body();
    if (bytes == null || bytes.length == 0) {
      throw new IllegalStateException("Empty response fetching torrent from: " + downloadUrl);
    }
    return bytes;
  }

  private void deleteTorrentDownloadQuietly(String torrentDownloadId, String infoHash) {
    try {
      grabberrClient.deleteTorrentDownload(torrentDownloadId);
    } catch (Exception e) {
      log.error("Failed to delete torrent download for rc={}: {}", infoHash, e.getMessage());
    }
  }

  // grabberr only reports the size once the file is cached; before that use the torrent's own.
  private static Long fileSizeBytes(GrabberrClient.FileDownloadDTO fileStatus, GrabberrClient.TorrentFile mediaFile) {
    return fileStatus.fileSizeBytes() != null ? fileStatus.fileSizeBytes() : mediaFile.sizeBytes();
  }

  private void requestCacheQuietly(String torrentDownloadId, int fileIndex, String infoHash) {
    try {
      grabberrClient.cacheFile(torrentDownloadId, fileIndex);
    } catch (Exception e) {
      log.warn("Failed to request cache for rc={}: {}", infoHash, e.getMessage());
    }
  }

  // Unclaiming lets grabberr delete the file, so only do it once the release (or the blacklist
  // entry) is committed - otherwise a failed commit would leave us re-downloading it from scratch.
  private void unclaimFileAfterCommit(String torrentDownloadId, int fileIndex, String infoHash) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      unclaimFileQuietly(torrentDownloadId, fileIndex, infoHash);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      @Override
      public void afterCommit() {
        unclaimFileQuietly(torrentDownloadId, fileIndex, infoHash);
      }
    });
  }

  private void unclaimFileQuietly(String torrentDownloadId, int fileIndex, String infoHash) {
    try {
      grabberrClient.unclaimFile(torrentDownloadId, fileIndex);
    } catch (Exception e) {
      log.error("Failed to unclaim file for rc={}: {}", infoHash, e.getMessage());
    }
  }

  private void unclaimReplacedRelease(Release replaced) {
    try {
      grabberrClient.findByInfoHash(replaced.infoHash())
          .ifPresentOrElse(
              torrent -> unclaimFileQuietly(torrent.id(), replaced.fileIndex(), replaced.infoHash()),
              () -> log.warn("No grabberr torrent found for replaced release rc={}, cannot unclaim",
                  replaced.infoHash()));
    } catch (Exception e) {
      log.error("Failed to resolve grabberr torrent for replaced release rc={}: {}", replaced.infoHash(), e.getMessage());
    }
  }

  private Comparator<ReleaseCandidate> releaseCandidateComparator() {
    Comparator<ReleaseCandidate> byRipQualityDesc =
        Comparator.comparingInt((ReleaseCandidate rc) -> rc.ripType().quality()).reversed();
    Comparator<ReleaseCandidate> byResolutionDesc =
        Comparator.comparing(ReleaseCandidate::resolution).reversed();
    // Fixed sentinel for a missing date, not a per-pair tie-and-defer-to-seeders rule - see
    // MovieProcessorTransactionService.releaseCandidateComparator() for why that's non-transitive.
    Comparator<ReleaseCandidate> byDayDesc = Comparator.comparingLong(
        (ReleaseCandidate rc) -> rc.releaseAt() != null ? rc.releaseAt().getEpochSecond() / 86400 : Long.MIN_VALUE)
        .reversed();
    Comparator<ReleaseCandidate> bySeedersDesc =
        Comparator.comparingInt((ReleaseCandidate rc) -> rc.seeders() != null ? rc.seeders() : 0).reversed();

    return Comparator
        // See MovieProcessorTransactionService.releaseCandidateComparator() for why this must be
        // the top-level key rather than a per-pair "either side is low quality" check.
        .comparing((ReleaseCandidate rc) -> rc.ripType().isLowQuality())
        .thenComparing((a, b) -> a.ripType().isLowQuality()
            ? byRipQualityDesc.compare(a, b)
            : byResolutionDesc.compare(a, b))
        .thenComparing(byRipQualityDesc)
        .thenComparing(byDayDesc)
        .thenComparing(bySeedersDesc);
  }

  private String episodeLabel(Episode episode) {
    return String.format("S%02dE%02d",
        episode.getSeasonNumber() != null ? episode.getSeasonNumber() : 0,
        episode.getEpisodeNumber() != null ? episode.getEpisodeNumber() : 0);
  }
}
