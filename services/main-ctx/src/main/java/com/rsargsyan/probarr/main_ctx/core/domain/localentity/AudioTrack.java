package com.rsargsyan.probarr.main_ctx.core.domain.localentity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioVoiceType;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AudioTrack(
    int streamIndex,
    // Null when the language couldn't be detected (only possible on non-legacy tracks)
    Locale language,
    Integer channels,
    AudioVoiceType voiceType,
    AudioAuthor author,
    String codec,
    String profile,
    String channelLayout,
    Integer sampleRate,
    Long bitrate,
    // Whether the legacy selection algorithm uses this track (it was kept by its filtering and
    // merging). Null for tracks stored before this field existed - those all were legacy.
    Boolean legacy,
    // The track's original title tag, as found in the file. Null when it has none, or when the
    // track was stored before this field existed.
    String title
) {
  // Not named isXxx/getXxx on purpose: it must not end up as an extra property in the stored JSON.
  public boolean inLegacy() {
    return legacy == null || legacy;
  }

  public AudioTrack withLegacy(boolean legacy) {
    return new AudioTrack(streamIndex, language, channels, voiceType, author,
        codec, profile, channelLayout, sampleRate, bitrate, legacy, title);
  }
}
