package com.rsargsyan.probarr.main_ctx.core.domain.valueobject;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Container and video-stream details from the file's ffprobe metadata - what decides whether a
 * release can be streamed as-is or needs remuxing/transcoding. Any field can be null when ffprobe
 * didn't report it.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MediaInfo(
    // ffprobe format_name, e.g. "matroska,webm" or "mov,mp4,m4a,3gp,3g2,mj2"
    String container,
    Long overallBitrate,
    String videoCodec,
    // e.g. "High", "Main 10"
    String videoProfile,
    // ffprobe's raw level (H.264: 41 = 4.1; HEVC: 153 = 5.1)
    Integer videoLevel,
    // e.g. "hvc1" / "hev1" / "avc1"
    String videoCodecTag,
    Integer bitDepth,
    String pixelFormat,
    HdrFormat hdr,
    // Only for Dolby Vision: profile (5, 7, 8...) and base-layer compatibility id (8.1 -> 1)
    Integer dvProfile,
    Integer dvCompatibilityId,
    Double frameRate,
    Boolean interlaced,
    Long videoBitrate
) {}
