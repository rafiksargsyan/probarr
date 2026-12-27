package com.rsargsyan.probarr.main_ctx.core.ports.client;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public interface IndexerClient {

  List<IndexerRelease> searchMovies(String title);

  /** The show's releases, searched by its title only. */
  List<IndexerRelease> searchTvShow(String title);

  /** Searched as "<title> S02": trackers return one page per query, so this reaches older seasons. */
  List<IndexerRelease> searchTvShowSeason(String title, int seasonNumber);

  /**
   * All the results, each torrent once: the same one comes back from several searches. Keyed by
   * lower-cased infoHash, else by download URL.
   */
  static List<IndexerRelease> distinct(List<List<IndexerRelease>> results) {
    Map<String, IndexerRelease> byKey = new LinkedHashMap<>();
    for (List<IndexerRelease> list : results) {
      for (IndexerRelease r : list) {
        String key = r.infoHash() != null && !r.infoHash().isBlank() ? r.infoHash().toLowerCase() : r.downloadUrl();
        byKey.putIfAbsent(key, r);
      }
    }
    return List.copyOf(byKey.values());
  }

  /**
   * Seed count per lower-cased infoHash. The same torrent can come back from several indexers;
   * the highest count wins.
   */
  static Map<String, Integer> seedersByInfoHash(List<IndexerRelease> releases) {
    Map<String, Integer> result = new HashMap<>();
    for (IndexerRelease r : releases) {
      if (r.infoHash() == null || r.infoHash().isBlank() || r.seeders() == null) continue;
      result.merge(r.infoHash().toLowerCase(), r.seeders(), Math::max);
    }
    return result;
  }

  record IndexerRelease(
      String title,
      String tracker,
      String infoUrl,
      String downloadUrl,
      String magnetUri,
      String infoHash,
      Long sizeInBytes,
      Integer seeders,
      Instant publishDate
  ) {}
}
