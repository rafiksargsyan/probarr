package com.rsargsyan.probarr.main_ctx.core.ports.client;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface GrabberrClient {

  TorrentDownloadDTO submitTorrent(String downloadUrl);

  TorrentDownloadDTO submitTorrentFile(byte[] torrentBytes);

  Optional<TorrentDownloadDTO> findByInfoHash(String infoHash);

  Optional<TorrentDownloadDTO> findById(String id);

  FileDownloadDTO claimFile(String torrentDownloadId, int fileIndex);

  FileDownloadDTO getFileStatus(String torrentDownloadId, int fileIndex);

  void unclaimFile(String torrentDownloadId, int fileIndex);

  void deleteTorrentDownload(String torrentDownloadId);

  FileDownloadDTO cacheFile(String torrentDownloadId, int fileIndex);

  TorrentSourceDTO getTorrentSourceByHash(String infoHash);

  record TorrentSourceDTO(String value) {}

  record TorrentDownloadDTO(String id, String infoHash, TorrentStatus status, List<TorrentFile> files,
                            Instant createdAt, Instant fetchingMetadataAt) {}

  record FileDownloadDTO(String id, Integer fileIndex, FileDownloadStatus status,
                         Float progress, String signedUrl, Long fileSizeBytes,
                         Instant createdAt, Instant downloadingAt, Instant transferringStartedAt,
                         String metadata) {}

  record TorrentFile(int index, String name, long sizeBytes) {}

  enum TorrentStatus { QUEUED, FETCHING_METADATA, READY, FAILED }

  enum FileDownloadStatus { SUBMITTED, DOWNLOADING, DOWNLOADED, TRANSFERRING, DONE, FAILED }
}
