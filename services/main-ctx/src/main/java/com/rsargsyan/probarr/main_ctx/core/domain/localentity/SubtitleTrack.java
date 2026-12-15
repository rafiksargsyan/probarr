package com.rsargsyan.probarr.main_ctx.core.domain.localentity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsType;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SubtitleTrack(
    int streamIndex,
    // Null when the language couldn't be detected (only possible on non-legacy tracks)
    Locale language,
    SubsType subsType,
    SubsAuthor author,
    // e.g. "subrip", "ass" (text) or "hdmv_pgs_subtitle", "dvd_subtitle" (image)
    String codec,
    // Whether the legacy selection algorithm uses this track. Null for tracks stored before this
    // field existed - those all were legacy.
    Boolean legacy,
    // The track's original title tag, as found in the file. Null when it has none, or when the
    // track was stored before this field existed.
    String title
) {
  // Not named isXxx/getXxx on purpose: it must not end up as an extra property in the stored JSON.
  public boolean inLegacy() {
    return legacy == null || legacy;
  }

  public SubtitleTrack withLegacy(boolean legacy) {
    return new SubtitleTrack(streamIndex, language, subsType, author, codec, legacy, title);
  }
}
