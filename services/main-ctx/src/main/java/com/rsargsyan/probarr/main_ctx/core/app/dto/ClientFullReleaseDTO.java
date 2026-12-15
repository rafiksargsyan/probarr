package com.rsargsyan.probarr.main_ctx.core.app.dto;

import com.rsargsyan.probarr.main_ctx.core.domain.localentity.AudioTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.localentity.SubtitleTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioVoiceType;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.MediaInfo;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Release;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsType;

import java.time.Instant;
import java.util.List;

/**
 * A release with everything probarr knows about it: legacy and non-legacy releases (including ones
 * the legacy algorithm replaced), every audio/subtitle track, and the technical details.
 */
public record ClientFullReleaseDTO(
    String infoHash,
    // In the legacy view (what the regular endpoints return): legacy and not replaced
    boolean legacyView,
    // Came from a candidate the legacy algorithm considers
    boolean legacy,
    // infoHash of the release that replaced this one in the legacy view, if any
    String replacedBy,
    List<String> replacedInfoHashes,
    String filePath,
    Long fileSizeBytes,
    String resolution,
    Integer width,
    Integer height,
    String ripType,
    String edition,
    Integer runtimeSeconds,
    Integer seeders,
    Instant addedAt,
    String torrentSource,
    Integer fileIndex,
    String magnetUri,
    boolean hasTorrentFile,
    MediaInfo mediaInfo,
    List<AudioTrackDTO> audioTracks,
    List<SubtitleTrackDTO> subtitleTracks
) {
  public static ClientFullReleaseDTO from(Release r) {
    String src = r.torrentSource();
    boolean isMagnet = src != null && src.startsWith("magnet:");
    return new ClientFullReleaseDTO(
        r.infoHash(),
        r.inLegacyView(),
        r.inLegacy(),
        r.replacedBy(),
        r.replacedInfoHashes(),
        r.filePath(),
        r.fileSizeBytes(),
        r.resolution() != null ? r.resolution().name() : null,
        r.width(),
        r.height(),
        r.ripType() != null ? r.ripType().name() : null,
        r.edition() != null ? r.edition().name() : null,
        r.runtimeSeconds(),
        r.seeders(),
        r.addedAt(),
        src,
        r.fileIndex(),
        isMagnet ? src : null,
        !isMagnet && src != null,
        r.mediaInfo(),
        r.audioTracks() == null ? List.of() : r.audioTracks().stream().map(AudioTrackDTO::from).toList(),
        r.subtitleTracks() == null ? List.of() : r.subtitleTracks().stream().map(SubtitleTrackDTO::from).toList()
    );
  }

  public record AudioTrackDTO(int streamIndex, Locale language, Integer channels, boolean commentary,
                              AudioVoiceType voiceType, AudioAuthor author, String codec, String profile,
                              String channelLayout, Integer sampleRate, Long bitrate, boolean legacy, String title) {
    public static AudioTrackDTO from(AudioTrack t) {
      return new AudioTrackDTO(t.streamIndex(), t.language(), t.channels(),
          t.voiceType() == AudioVoiceType.COMMENTARY, t.voiceType(), t.author(), t.codec(), t.profile(),
          t.channelLayout(), t.sampleRate(), t.bitrate(), t.inLegacy(), t.title());
    }
  }

  public record SubtitleTrackDTO(int streamIndex, Locale language, SubsType subsType, SubsAuthor author,
                                 String codec, boolean legacy, String title) {
    public static SubtitleTrackDTO from(SubtitleTrack t) {
      return new SubtitleTrackDTO(t.streamIndex(), t.language(), t.subsType(), t.author(), t.codec(),
          t.inLegacy(), t.title());
    }
  }
}
