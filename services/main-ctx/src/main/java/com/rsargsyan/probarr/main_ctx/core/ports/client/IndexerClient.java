package com.rsargsyan.probarr.main_ctx.core.ports.client;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public interface IndexerClient {

  List<IndexerRelease> searchMovies(String title);

  List<IndexerRelease> searchTvShowSeason(String title, int seasonNumber);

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
