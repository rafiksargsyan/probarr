package com.rsargsyan.probarr.main_ctx.core.app;

import com.rsargsyan.probarr.main_ctx.Config;
import com.rsargsyan.probarr.main_ctx.core.domain.aggregate.Episode;
import com.rsargsyan.probarr.main_ctx.core.domain.aggregate.Season;
import com.rsargsyan.probarr.main_ctx.core.domain.aggregate.TVShow;
import com.rsargsyan.probarr.main_ctx.core.domain.service.AnimeEpisodeNumberResolver;
import com.rsargsyan.probarr.main_ctx.core.domain.service.EpisodeNumberResolver;
import com.rsargsyan.probarr.main_ctx.core.domain.service.ReleaseTitleFilter;
import com.rsargsyan.probarr.main_ctx.core.domain.service.TitleLanguageParser;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.ReleaseCandidate;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Resolution;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.RipType;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.TorrentTracker;
import com.rsargsyan.probarr.main_ctx.core.ports.client.IndexerClient;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.EpisodeRepository;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.SeasonRepository;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.TVShowRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
public class TVShowScanTransactionService {

  private final TVShowRepository tvShowRepository;
  private final SeasonRepository seasonRepository;
  private final EpisodeRepository episodeRepository;
  private final IndexerClient indexerClient;
  private final Config config;

  @Autowired
  public TVShowScanTransactionService(TVShowRepository tvShowRepository,
                                      SeasonRepository seasonRepository,
                                      EpisodeRepository episodeRepository,
                                      IndexerClient indexerClient,
                                      Config config) {
    this.tvShowRepository = tvShowRepository;
    this.seasonRepository = seasonRepository;
    this.episodeRepository = episodeRepository;
    this.indexerClient = indexerClient;
    this.config = config;
  }

  @Transactional
  public void scanAndPersist(Long tvShowId) {
    TVShow tvShow = tvShowRepository.findById(tvShowId)
        .orElseThrow(() -> new IllegalArgumentException("TVShow not found: " + tvShowId));

    List<Season> seasons = seasonRepository.findByTvShowId(tvShowId);
    if (seasons.isEmpty()) {
      log.info("No seasons for tvShowId={}", tvShowId);
      return;
    }

    List<Episode> allEpisodes = episodeRepository.findByTvShowId(tvShowId);
    if (allEpisodes.isEmpty()) {
      log.info("No episodes for tvShowId={}", tvShowId);
      return;
    }

    LocalDate airDateCutoff = LocalDate.now().minusMonths(config.tvShowScanSkipAfterAirMonths);
    Instant createdAtCutoff = ZonedDateTime.now(ZoneOffset.UTC)
        .minusMonths(config.tvShowScanSkipAfterCreationMonths).toInstant();

    // Old episodes (aired and created long enough ago) are only included once per the slower
    // old-episode interval. A manual scan from the UI goes through scanEpisode directly and never
    // hits this check.
    Instant oldScanThreshold = Instant.now().minusSeconds(config.tvShowOldEpisodeScanIntervalSeconds);

    // Group episodes by season number for fast lookup, skipping those already in progress, done,
    // or old and scanned recently enough.
    for (Episode e : allEpisodes) {
      if (e.getSeasonNumber() == null) {
        log.info("Excluding episode id={} from this scan: no season number", e.getId());
      } else if (!e.getReleaseCandidates().isEmpty()) {
        log.info("Excluding episode S{}E{} from this scan: already has {} pending candidate(s)",
            e.getSeasonNumber(), e.getEpisodeNumber(), e.getReleaseCandidates().size());
      } else if (isOldAndScannedRecently(e, airDateCutoff, createdAtCutoff, oldScanThreshold)) {
        log.info("Excluding episode S{}E{} from this scan: aired {}, old episode last scanned {}",
            e.getSeasonNumber(), e.getEpisodeNumber(), e.getAirDate(), e.getLastScanAt());
      }
    }
    Map<Integer, List<Episode>> episodesBySeason = allEpisodes.stream()
        .filter(e -> e.getSeasonNumber() != null)
        .filter(e -> e.getReleaseCandidates().isEmpty())
        .filter(e -> !isOldAndScannedRecently(e, airDateCutoff, createdAtCutoff, oldScanThreshold))
        .collect(Collectors.groupingBy(Episode::getSeasonNumber));

    // Max episode number per season for EpisodeNumberResolver (use all episodes, not just eligible)
    Map<Integer, Integer> maxEpBySeason = allEpisodes.stream()
        .filter(e -> e.getSeasonNumber() != null && e.getEpisodeNumber() != null)
        .collect(Collectors.groupingBy(
            Episode::getSeasonNumber,
            Collectors.collectingAndThen(
                Collectors.maxBy(Comparator.comparingInt(Episode::getEpisodeNumber)),
                opt -> opt.map(Episode::getEpisodeNumber).orElse(1)
            )
        ));

    // Cumulative episode count of all seasons before a given one - lets AnimeEpisodeNumberResolver
    // translate an absolute episode range ("25-47", no season marker at all) to this season's
    // relative numbers.
    Map<Integer, Integer> absoluteOffsetBySeason = new java.util.HashMap<>();
    int cumulativeEpisodes = 0;
    for (Integer sn : maxEpBySeason.keySet().stream().sorted().toList()) {
      absoluteOffsetBySeason.put(sn, cumulativeEpisodes);
      cumulativeEpisodes += maxEpBySeason.get(sn);
    }

    String searchTitle = pickMostEnglishTitle(tvShow.getOriginalTitle(), tvShow.getNames(), tvShow.getOriginalLocale());
    log.info("Scanning '{}' (search: '{}', {} season(s), {} episode(s))",
        tvShow.getOriginalTitle(), searchTitle, seasons.size(), allEpisodes.size());

    List<IndexerClient.IndexerRelease> releases = search(searchTitle, episodesBySeason.keySet());
    log.info("Got {} releases from indexer for '{}' (title + {} season search(es))",
        releases.size(), searchTitle, episodesBySeason.size());

    // Refresh seed counts of existing releases, including whitelisted ones skipped below.
    Map<String, Integer> seedersByInfoHash = IndexerClient.seedersByInfoHash(releases);
    allEpisodes.forEach(ep -> ep.updateReleaseSeeders(seedersByInfoHash));

    List<String> showNames = tvShow.getNames();
    boolean singleSeason = seasons.size() == 1;
    int added = 0;

    for (IndexerClient.IndexerRelease r : releases) {
      try {
        if (r.infoHash() == null || r.infoHash().isBlank()) {
          log.info("Skipping '{}': no infoHash", r.title());
          continue;
        }
        if (r.seeders() == null || r.seeders() <= 0) {
          log.info("Skipping '{}': no seeders", r.title());
          continue;
        }
        if (!tvShow.isAnime() && TorrentTracker.fromJackettName(r.tracker()).orElse(null) == TorrentTracker.NYAA) {
          log.info("Skipping '{}': Nyaa releases are anime-only, show is not flagged as anime", r.title());
          continue;
        }

        // Null when the title names no source: kept, but outside the legacy algorithm
        // (LegacyExclusion.UNKNOWN_RIP_TYPE)
        RipType ripType = RipType.fromTitle(r.title());

        Resolution resolution = Resolution.fromTitle(r.title());
        if (resolution == null) {
          // CAM/TS rips, and DVD rips (at most 576p), often carry no resolution tag
          if (ripType != null && (ripType.isLowQuality() || ripType == RipType.DVD)) resolution = Resolution.SD;
          else {
            log.info("Skipping '{}': unrecognized resolution", r.title());
            continue;
          }
        }

        String rejection = ReleaseTitleFilter.reject(r.title(), r.sizeInBytes(), false);
        if (rejection != null) {
          log.info("Skipping '{}': rejected by filter '{}'", r.title(), rejection);
          continue;
        }
        if (tvShow.getReleaseDate() != null && r.publishDate() != null
            && r.publishDate().isBefore(tvShow.getReleaseDate().atStartOfDay().toInstant(java.time.ZoneOffset.UTC))) {
          log.info("Skipping '{}': published {} before show release {}", r.title(), r.publishDate(), tvShow.getReleaseDate());
          continue;
        }

        ReleaseCandidate candidate = new ReleaseCandidate(
            r.infoHash(),
            r.downloadUrl(),
            r.infoUrl(),
            TorrentTracker.fromJackettName(r.tracker()).orElse(null),
            r.sizeInBytes(),
            r.seeders(),
            resolution,
            ripType,
            null,
            r.publishDate(),
            TitleLanguageParser.parse(r.title()),
            r.title(),
            ReleaseTitleFilter.legacyExclusions(r.title())
        );

        for (Season season : seasons) {
          int seasonNumber = season.getSeasonNumber();
          List<Episode> episodes = episodesBySeason.get(seasonNumber);
          if (episodes == null || episodes.isEmpty()) {
            log.info("Skipping '{}' for season {}: no eligible episodes (none exist, or all already have candidates)",
                r.title(), seasonNumber);
            continue;
          }

          int maxEpisodeNumber = maxEpBySeason.getOrDefault(seasonNumber, 1);
          List<Integer> episodeNumbers = tvShow.isAnime()
              ? AnimeEpisodeNumberResolver.resolve(r.title(), seasonNumber, showNames, maxEpisodeNumber, singleSeason,
                  absoluteOffsetBySeason.getOrDefault(seasonNumber, 0))
              : EpisodeNumberResolver.resolve(r.title(), seasonNumber, showNames, maxEpisodeNumber, singleSeason);

          if (episodeNumbers == null) {
            for (Episode ep : episodes) {
              String skip = ep.candidateSkipReason(r.infoHash());
              if (skip != null) {
                log.info("Skipping '{}' for episode S{}E{}: {}", r.title(), seasonNumber, ep.getEpisodeNumber(), skip);
              } else {
                ep.addReleaseCandidate(candidate);
                added++;
              }
            }
          } else if (episodeNumbers.isEmpty()) {
            log.info("Skipping '{}' for season {}: parsed episode range didn't match any known episode (maxEpisodeNumber={})",
                r.title(), seasonNumber, maxEpisodeNumber);
          } else {
            for (int epNum : episodeNumbers) {
              Episode ep = episodes.stream().filter(e -> epNum == e.getEpisodeNumber()).findFirst().orElse(null);
              if (ep == null) {
                log.info("Skipping '{}' for episode S{}E{}: no matching episode entity", r.title(), seasonNumber, epNum);
              } else if (ep.candidateSkipReason(r.infoHash()) != null) {
                log.info("Skipping '{}' for episode S{}E{}: {}", r.title(), seasonNumber, epNum,
                    ep.candidateSkipReason(r.infoHash()));
              } else {
                ep.addReleaseCandidate(candidate);
              }
            }
            added++;
          }
        }
      } catch (Exception e) {
        log.warn("Skipping release '{}': {}", r.title(), e.getMessage());
      }
    }

    episodesBySeason.values().forEach(eps -> eps.forEach(Episode::markScanned));
    episodeRepository.saveAll(allEpisodes);
    log.info("Scan done for '{}': added {} candidate(s)", tvShow.getOriginalTitle(), added);
  }

  // The title search, then one "<title> S02" search per season: each search returns only the
  // trackers' first page, which for a long-running show is mostly its latest seasons
  private List<IndexerClient.IndexerRelease> search(String searchTitle, java.util.Set<Integer> seasonNumbers) {
    List<List<IndexerClient.IndexerRelease>> results = new java.util.ArrayList<>();
    results.add(indexerClient.searchTvShow(searchTitle));
    for (int seasonNumber : seasonNumbers.stream().sorted().toList()) {
      results.add(indexerClient.searchTvShowSeason(searchTitle, seasonNumber));
    }
    return IndexerClient.distinct(results);
  }

  @Transactional
  public void markEpisodeScanning(Long episodeId) {
    episodeRepository.findById(episodeId).ifPresent(ep -> {
      ep.markScanning();
      episodeRepository.save(ep);
    });
  }

  @Transactional
  public void markEpisodeScanDone(Long episodeId) {
    episodeRepository.findById(episodeId).ifPresent(ep -> {
      ep.markScanDone();
      episodeRepository.save(ep);
    });
  }

  @Transactional
  public void scanEpisode(Long episodeId) {
    Episode episode = episodeRepository.findById(episodeId)
        .orElseThrow(() -> new IllegalArgumentException("Episode not found: " + episodeId));
    TVShow tvShow = episode.getTvShow();
    List<String> showNames = tvShow.getNames();
    List<Season> seasons = seasonRepository.findByTvShowId(tvShow.getId());
    boolean singleSeason = seasons.size() == 1;

    Integer seasonNumber = episode.getSeasonNumber();

    Map<Integer, Integer> maxEpBySeason = episodeRepository.findByTvShowId(tvShow.getId()).stream()
        .filter(e -> e.getSeasonNumber() != null && e.getEpisodeNumber() != null)
        .collect(Collectors.groupingBy(
            Episode::getSeasonNumber,
            Collectors.collectingAndThen(
                Collectors.maxBy(Comparator.comparingInt(Episode::getEpisodeNumber)),
                opt -> opt.map(Episode::getEpisodeNumber).orElse(1)
            )
        ));
    int maxEp = seasonNumber != null ? maxEpBySeason.getOrDefault(seasonNumber, 1) : 1;

    // Cumulative episode count of all seasons before this episode's season - lets
    // AnimeEpisodeNumberResolver translate an absolute episode range to this season's relative
    // numbers.
    int absoluteOffset = seasonNumber == null ? 0 : maxEpBySeason.entrySet().stream()
        .filter(e -> e.getKey() < seasonNumber)
        .mapToInt(Map.Entry::getValue)
        .sum();

    String searchTitle = pickMostEnglishTitle(tvShow.getOriginalTitle(), tvShow.getNames(), tvShow.getOriginalLocale());
    List<IndexerClient.IndexerRelease> releases =
        search(searchTitle, seasonNumber != null ? java.util.Set.of(seasonNumber) : java.util.Set.of());
    log.info("Got {} releases from indexer for episode [{}/S{}/E{}]",
        releases.size(), searchTitle, seasonNumber, episode.getEpisodeNumber());

    // Refresh seed counts of existing releases, including whitelisted ones skipped below.
    episode.updateReleaseSeeders(IndexerClient.seedersByInfoHash(releases));

    int added = 0;
    for (IndexerClient.IndexerRelease r : releases) {
      try {
        if (r.infoHash() == null || r.infoHash().isBlank()) {
          log.info("Skipping '{}': no infoHash", r.title());
          continue;
        }
        if (r.seeders() == null || r.seeders() <= 0) {
          log.info("Skipping '{}': no seeders", r.title());
          continue;
        }
        if (!tvShow.isAnime() && TorrentTracker.fromJackettName(r.tracker()).orElse(null) == TorrentTracker.NYAA) {
          log.info("Skipping '{}': Nyaa releases are anime-only, show is not flagged as anime", r.title());
          continue;
        }

        // Null when the title names no source: kept, but outside the legacy algorithm
        // (LegacyExclusion.UNKNOWN_RIP_TYPE)
        RipType ripType = RipType.fromTitle(r.title());

        Resolution resolution = Resolution.fromTitle(r.title());
        if (resolution == null) {
          // CAM/TS rips, and DVD rips (at most 576p), often carry no resolution tag
          if (ripType != null && (ripType.isLowQuality() || ripType == RipType.DVD)) resolution = Resolution.SD;
          else {
            log.info("Skipping '{}': unrecognized resolution", r.title());
            continue;
          }
        }

        String rejection = ReleaseTitleFilter.reject(r.title(), r.sizeInBytes(), false);
        if (rejection != null) {
          log.info("Skipping '{}': rejected by filter '{}'", r.title(), rejection);
          continue;
        }

        if (tvShow.getReleaseDate() != null && r.publishDate() != null
            && r.publishDate().isBefore(tvShow.getReleaseDate().atStartOfDay().toInstant(java.time.ZoneOffset.UTC))) {
          log.info("Skipping '{}': published {} before show release {}", r.title(), r.publishDate(), tvShow.getReleaseDate());
          continue;
        }

        ReleaseCandidate candidate = new ReleaseCandidate(
            r.infoHash(), r.downloadUrl(), r.infoUrl(),
            TorrentTracker.fromJackettName(r.tracker()).orElse(null),
            r.sizeInBytes(), r.seeders(), resolution, ripType, null,
            r.publishDate(), TitleLanguageParser.parse(r.title()), r.title(),
            ReleaseTitleFilter.legacyExclusions(r.title())
        );

        if (seasonNumber == null) {
          log.info("Skipping '{}' for episode id={}: episode has no season number", r.title(), episode.getId());
          continue;
        }

        List<Integer> episodeNumbers = tvShow.isAnime()
            ? AnimeEpisodeNumberResolver.resolve(r.title(), seasonNumber, showNames, maxEp, singleSeason, absoluteOffset)
            : EpisodeNumberResolver.resolve(r.title(), seasonNumber, showNames, maxEp, singleSeason);
        boolean matchesThisEpisode = episodeNumbers == null
            || (episode.getEpisodeNumber() != null && episodeNumbers.contains(episode.getEpisodeNumber()));

        if (matchesThisEpisode) {
          String skip = episode.candidateSkipReason(r.infoHash());
          if (skip != null) {
            log.info("Skipping '{}' for episode S{}E{}: {}", r.title(), seasonNumber, episode.getEpisodeNumber(), skip);
          } else {
            episode.addReleaseCandidate(candidate);
            added++;
          }
        } else {
          log.info("Skipping '{}' for episode S{}E{}: does not match this episode",
              r.title(), seasonNumber, episode.getEpisodeNumber());
        }
      } catch (Exception e) {
        log.warn("Skipping release '{}': {}", r.title(), e.getMessage());
      }
    }

    episode.onScanCompleted();
    episodeRepository.save(episode);
    log.info("Scan done for episode [{}]: added {} candidate(s)", episodeId, added);
  }


  // airDate == null means we don't know the episode's age, so never treat it as stale.
  private static boolean isOld(Episode e, LocalDate airDateCutoff, Instant createdAtCutoff) {
    return e.getAirDate() != null && !e.getAirDate().isAfter(airDateCutoff)
        && !e.getCreatedAt().isAfter(createdAtCutoff);
  }

  private static boolean isOldAndScannedRecently(Episode e, LocalDate airDateCutoff, Instant createdAtCutoff,
                                                 Instant oldScanThreshold) {
    return isOld(e, airDateCutoff, createdAtCutoff)
        && e.getLastScanAt() != null && e.getLastScanAt().isAfter(oldScanThreshold);
  }

  private static String pickMostEnglishTitle(String original, List<String> alternatives, Locale locale) {
    if (locale != null && locale.isEnglish()) return original;
    List<String> candidates = new java.util.ArrayList<>();
    candidates.add(original);
    if (alternatives != null) candidates.addAll(alternatives);
    return candidates.stream()
        .filter(t -> t != null && !t.isBlank())
        .max(java.util.Comparator.comparingDouble(TVShowScanTransactionService::englishLetterRatio))
        .orElse(original);
  }

  private static double englishLetterRatio(String title) {
    long ascii = title.chars().filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')).count();
    long nonSpace = title.chars().filter(c -> c != ' ').count();
    return nonSpace == 0 ? 0 : (double) ascii / nonSpace;
  }
}
