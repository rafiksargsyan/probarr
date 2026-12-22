package com.rsargsyan.probarr.main_ctx.core.domain.valueobject;

public enum BlacklistReason {
  TORRENT_FAILED,
  NO_AUDIO_TRACKS,
  NO_MEDIA_FILE,
  FILE_TOO_LARGE,
  FILE_DOWNLOAD_FAILED,
  /** Generic rejection; kept for entries written before the specific reasons below existed. */
  PROCESSING_FAILED,
  /** An unexpected exception while processing the release. */
  PROCESSING_ERROR,
  /** ffprobe couldn't read the file (no metadata from grabberr and probing the S3 copy failed). */
  PROBE_FAILED,
  /** The file's first stream isn't a video stream. */
  NO_VIDEO_STREAM,
  /** The file has no audio stream at all. */
  NO_AUDIO_STREAM,
  /** The file's duration doesn't match the expected runtime. */
  DURATION_MISMATCH,
  SUPERSEDED,
  MANUAL
}
