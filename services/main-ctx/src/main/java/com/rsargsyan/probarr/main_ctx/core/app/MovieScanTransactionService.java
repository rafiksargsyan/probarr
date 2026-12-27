package com.rsargsyan.probarr.main_ctx.core.app;

import com.rsargsyan.probarr.main_ctx.Config;
import com.rsargsyan.probarr.main_ctx.core.domain.aggregate.Movie;
import com.rsargsyan.probarr.main_ctx.core.domain.service.ReleaseTitleFilter;
import com.rsargsyan.probarr.main_ctx.core.domain.service.TitleLanguageParser;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Edition;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.ReleaseCandidate;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Resolution;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.LegacyExclusion;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.RipType;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.TorrentTracker;
import com.rsargsyan.probarr.main_ctx.core.ports.client.IndexerClient;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.MovieRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
public class MovieScanTransactionService {

  private static final Pattern YEAR_PATTERN = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");

  private final MovieRepository movieRepository;
  private final IndexerClient indexerClient;
  private final Config config;

  @Autowired
  public MovieScanTransactionService(MovieRepository movieRepository, IndexerClient indexerClient, Config config) {
    this.movieRepository = movieRepository;
    this.indexerClient = indexerClient;
    this.config = config;
  }

  public void scanMovie(Long movieId) {
    Movie movie = movieRepository.findById(movieId)
        .orElseThrow(() -> new IllegalArgumentException("Movie not found: " + movieId));
    if (!movie.getReleaseCandidates().isEmpty()) {
      log.info("Skipping scan for '{}' — {} candidate(s) already pending",
          movie.getOriginalTitle(), movie.getReleaseCandidates().size());
      return;
    }

    String searchTitle = pickMostEnglishTitle(movie.getOriginalTitle(), movie.getAlternativeTitles(), movie.getOriginalLocale());
    log.info("Scanning movie '{}' (search: '{}')", movie.getOriginalTitle(), searchTitle);
    List<IndexerClient.IndexerRelease> releases = indexerClient.searchMovies(searchTitle);
    log.info("Got {} releases from indexer for '{}'", releases.size(), movie.getOriginalTitle());

    List<ReleaseCandidate> candidates = buildCandidates(releases, movie);

    persistCandidates(movieId, candidates, IndexerClient.seedersByInfoHash(releases));
    log.info("Scan complete for '{}': added {} candidate(s)", movie.getOriginalTitle(), candidates.size());
  }

  private List<ReleaseCandidate> buildCandidates(List<IndexerClient.IndexerRelease> releases, Movie movie) {
    List<String> blackList = movie.getBlackList().stream().map(e -> e.infoHash()).toList();
    List<String> whiteList = movie.getWhiteList();
    List<String> ownTitles = new ArrayList<>();
    ownTitles.add(movie.getOriginalTitle());
    if (movie.getAlternativeTitles() != null) ownTitles.addAll(movie.getAlternativeTitles());
    // Don't take "Trailer" in a release title as a sign of a trailer if the movie's own name has it.
    boolean checkTrailer = !ReleaseTitleFilter.containsTrailerWord(ownTitles);
    List<ReleaseCandidate> result = new ArrayList<>();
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
        if (blackList.contains(r.infoHash())) {
          log.info("Skipping '{}': blacklisted", r.title());
          continue;
        }
        if (whiteList.contains(r.infoHash())) {
          log.info("Skipping '{}': already whitelisted", r.title());
          continue;
        }
        // Skipped until the cool-down is cleared: added now, it would only block the next scans
        if (movie.isOnCoolDown(r.infoHash())) {
          log.info("Skipping '{}': on cool-down", r.title());
          continue;
        }
        if (TorrentTracker.fromJackettName(r.tracker()).orElse(null) == TorrentTracker.NYAA) {
          log.info("Skipping '{}': Nyaa releases are anime-only, not used for movies", r.title());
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
        String rejection = ReleaseTitleFilter.reject(r.title(), r.sizeInBytes(), checkTrailer);
        if (rejection != null) {
          log.info("Skipping '{}': rejected by filter '{}'", r.title(), rejection);
          continue;
        }
        if (movie.getReleaseDate() != null && r.publishDate() != null
            && r.publishDate().isBefore(movie.getReleaseDate().atStartOfDay().toInstant(java.time.ZoneOffset.UTC))) {
          log.info("Skipping '{}': published {} before movie release {}", r.title(), r.publishDate(), movie.getReleaseDate());
          continue;
        }
        if (movie.getReleaseDate() != null) {
          java.util.Set<Integer> allYears = movie.getAllReleaseYears();
          Matcher m = YEAR_PATTERN.matcher(r.title());
          List<Integer> yearsInTitle = new ArrayList<>();
          while (m.find()) yearsInTitle.add(Integer.parseInt(m.group(1)));
          if (!yearsInTitle.isEmpty() && yearsInTitle.stream().noneMatch(allYears::contains)) {
            log.info("Skipping '{}': title years {} don't match release years {}", r.title(), yearsInTitle, allYears);
            continue;
          }
        }
        List<LegacyExclusion> legacyExclusions = ReleaseTitleFilter.legacyExclusions(r.title());
        if (movie.getRuntimeMinutes() != null && r.sizeInBytes() != null && r.sizeInBytes() > 0) {
          long runtimeSeconds = movie.getRuntimeMinutes() * 60L;
          long bitrateKbps = (r.sizeInBytes() * 8L) / (runtimeSeconds * 1000L);
          if (bitrateKbps < config.minBitrateKbps) {
            log.info("Skipping '{}': bitrate {}kbps below minimum {}kbps", r.title(), bitrateKbps, config.minBitrateKbps);
            continue;
          }
          if (ripType == RipType.BR && r.sizeInBytes() / runtimeSeconds < 1_500_000) {
            legacyExclusions.add(LegacyExclusion.LOW_BITRATE_BLURAY);
          }
        }
        result.add(new ReleaseCandidate(
            r.infoHash(),
            r.downloadUrl(),
            r.infoUrl(),
            TorrentTracker.fromJackettName(r.tracker()).orElse(null),
            r.sizeInBytes(),
            r.seeders(),
            resolution,
            ripType,
            Edition.fromTitle(r.title()),
            r.publishDate(),
            TitleLanguageParser.parse(r.title()),
            r.title(),
            legacyExclusions
        ));
        if (!legacyExclusions.isEmpty()) {
          log.info("Keeping '{}' outside the legacy algorithm: {}", r.title(), legacyExclusions);
        }
      } catch (Exception e) {
        log.warn("Skipping release '{}': {}", r.title(), e.getMessage());
      }
    }
    return result;
  }

  @Transactional
  public void markScanning(Long movieId) {
    Movie movie = movieRepository.findById(movieId)
        .orElseThrow(() -> new IllegalArgumentException("Movie not found: " + movieId));
    movie.markScanning();
    movieRepository.save(movie);
  }

  @Transactional
  public void markScanDone(Long movieId) {
    movieRepository.findById(movieId).ifPresent(movie -> {
      movie.markScanDone();
      movieRepository.save(movie);
    });
  }

  @Transactional
  public void persistCandidates(Long movieId, List<ReleaseCandidate> candidates,
                                Map<String, Integer> seedersByInfoHash) {
    Movie movie = movieRepository.findById(movieId)
        .orElseThrow(() -> new IllegalArgumentException("Movie not found: " + movieId));
    // Whitelisted releases are skipped as candidates, but their seed count is still refreshed.
    movie.updateReleaseSeeders(seedersByInfoHash);
    candidates.forEach(movie::addReleaseCandidate);
    movie.onScanCompleted();
    movieRepository.save(movie);
  }

  private static String pickMostEnglishTitle(String original, List<String> alternatives, Locale locale) {
    if (locale != null && locale.isEnglish()) return original;
    List<String> candidates = new java.util.ArrayList<>();
    candidates.add(original);
    if (alternatives != null) candidates.addAll(alternatives);
    return candidates.stream()
        .filter(t -> t != null && !t.isBlank())
        .max(java.util.Comparator.comparingDouble(MovieScanTransactionService::englishLetterRatio))
        .orElse(original);
  }

  private static double englishLetterRatio(String title) {
    long ascii = title.chars().filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')).count();
    long nonSpace = title.chars().filter(c -> c != ' ').count();
    return nonSpace == 0 ? 0 : (double) ascii / nonSpace;
  }
}
