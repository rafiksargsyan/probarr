package com.rsargsyan.probarr.main_ctx.core.domain.valueobject;

/**
 * Why a release candidate is kept but left out of the legacy (redundancy-avoiding) selection
 * algorithm. These releases were rejected outright before; they're kept now because they can be
 * good direct-stream options.
 */
public enum LegacyExclusion {
  AV1,
  DOLBY_VISION,
  // YIFY / YTS / RARBG / GalaxyRG: small, widely compatible encodes, "low quality" by Radarr's standards
  LQ_GROUP,
  // BluRay encode below the legacy minimum bitrate (1.5 MB/s)
  LOW_BITRATE_BLURAY,
  // No source (BluRay, WEB, HDTV, ...) in the title, common for fansub batches
  UNKNOWN_RIP_TYPE
}
