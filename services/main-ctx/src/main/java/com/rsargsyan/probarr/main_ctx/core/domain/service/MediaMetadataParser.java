package com.rsargsyan.probarr.main_ctx.core.domain.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.rsargsyan.probarr.main_ctx.core.domain.localentity.AudioTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.localentity.SubtitleTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AudioVoiceType;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.HdrFormat;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.MediaInfo;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Release;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsAuthor;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsType;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns a file's ffprobe metadata (-show_format -show_streams, JSON) into release details.
 *
 * Every audio and subtitle stream becomes a track. The ones the legacy selection algorithm uses -
 * those its original filtering and merging keeps - are flagged {@code legacy}; that filtering is
 * unchanged, it just no longer drops the other tracks.
 */
public final class MediaMetadataParser {

  private static final Set<String> TEXT_SUBTITLE_CODECS = Set.of("subrip", "ass", "webvtt");
  private static final Pattern PIX_FMT_BIT_DEPTH = Pattern.compile("p(\\d{2})(le|be)$");

  private MediaMetadataParser() {}

  // An audio track shorter than this share of the video is treated as broken (e.g. a dub that
  // only covers the first minutes) and left out, so the release isn't offered in its language.
  private static final double MIN_AUDIO_TO_VIDEO_DURATION = 0.9;

  public static List<AudioTrack> extractAudioTracks(JsonNode streams, Locale originalLocale) {
    Double videoSeconds = null;
    for (JsonNode s : streams) {
      if (!"video".equals(s.path("codec_type").asText()) || s.path("disposition").path("attached_pic").asInt(0) == 1) continue;
      Double d = streamDurationSeconds(s);
      if (d != null && (videoSeconds == null || d > videoSeconds)) videoSeconds = d;
    }
    int numUndefinedAudio = 0;
    for (JsonNode s : streams) {
      if (!"audio".equals(s.path("codec_type").asText())) continue;
      if (isTruncated(s, videoSeconds)) continue;
      String lc = s.path("tags").path("language").asText(null);
      if (lc == null || "und".equals(lc)) numUndefinedAudio++;
    }
    List<AudioTrack> all = new ArrayList<>();
    List<AudioTrack> legacy = new ArrayList<>();
    for (JsonNode s : streams) {
      if (!"audio".equals(s.path("codec_type").asText())) continue;
      if (isTruncated(s, videoSeconds)) continue;
      int channels = s.path("channels").asInt(0);
      String langCode = s.path("tags").path("language").asText(null);
      // Legacy: with several undefined-language audio tracks, none of them is used
      boolean legacyCandidate = !((langCode == null || "und".equals(langCode)) && numUndefinedAudio > 1);
      String streamTitle = s.path("tags").path("title").asText(null);
      Locale language = Locale.fromISO639_2(langCode).orElse(null);
      AudioAuthor author = AudioAuthorParser.parse(streamTitle);
      AudioVoiceType voiceType = AudioVoiceTypeParser.parse(streamTitle, author, language, originalLocale);
      if (voiceType == AudioVoiceType.ORIGINAL && originalLocale != null) {
        language = originalLocale;
      } else if (language != null && originalLocale != null) {
        String detectedTag = language.getTag();
        String originalTag = originalLocale.getTag();
        if (originalTag.startsWith(detectedTag + "-")) language = originalLocale;
      }
      if (language != null && streamTitle != null) language = refineLocaleFromTitle(language, streamTitle);
      if (language == null) legacyCandidate = false;
      AudioTrack track = new AudioTrack(s.path("index").asInt(), language, channels == 0 ? null : channels,
          voiceType, author, text(s, "codec_name"), text(s, "profile"), text(s, "channel_layout"),
          positiveInt(s, "sample_rate"), streamBitrate(s), false, streamTitle);
      all.add(track);
      if (legacyCandidate) addAudioTrack(legacy, track);
    }
    Set<Integer> legacyIndices = legacy.stream().map(AudioTrack::streamIndex).collect(Collectors.toSet());
    return all.stream().map(t -> t.withLegacy(legacyIndices.contains(t.streamIndex()))).toList();
  }

  private static boolean isTruncated(JsonNode stream, Double videoSeconds) {
    if (videoSeconds == null || videoSeconds <= 0) return false;
    Double audioSeconds = streamDurationSeconds(stream);
    return audioSeconds != null && audioSeconds < MIN_AUDIO_TO_VIDEO_DURATION * videoSeconds;
  }

  // ffprobe gives a stream's length as "duration" (mp4) or, for mkv, only as the DURATION tag
  // mkvmerge writes ("00:01:36.032000000"). null when neither is there or parseable.
  static Double streamDurationSeconds(JsonNode stream) {
    String d = stream.path("duration").asText(null);
    if (d != null) {
      try { return Double.parseDouble(d); } catch (NumberFormatException ignored) {}
    }
    JsonNode tags = stream.path("tags");
    String tag = tags.path("DURATION").asText(null);
    if (tag == null) tag = tags.path("DURATION-eng").asText(null);
    if (tag == null) return null;
    Matcher m = Pattern.compile("^(\\d+):(\\d{2}):(\\d{2}(?:\\.\\d+)?)$").matcher(tag.trim());
    if (!m.matches()) return null;
    return Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3));
  }

  public static List<SubtitleTrack> extractSubtitleTracks(JsonNode streams, Locale originalLocale) {
    List<SubtitleTrack> all = new ArrayList<>();
    List<SubtitleTrack> legacy = new ArrayList<>();
    for (JsonNode s : streams) {
      if (!"subtitle".equals(s.path("codec_type").asText())) continue;
      String codecName = s.path("codec_name").asText(null);
      String langCode = s.path("tags").path("language").asText(null);
      String streamTitle = s.path("tags").path("title").asText(null);
      Locale language = Locale.fromISO639_2(langCode).orElse(null);
      if (language != null && originalLocale != null) {
        String detectedTag = language.getTag();
        String originalTag = originalLocale.getTag();
        if (originalTag.startsWith(detectedTag + "-")) language = originalLocale;
      }
      if (language != null && streamTitle != null) language = refineLocaleFromTitle(language, streamTitle);
      SubsAuthor author = SubsAuthorParser.parse(streamTitle);
      SubsType subsType = SubsType.fromTitle(streamTitle);
      SubtitleTrack track = new SubtitleTrack(s.path("index").asInt(), language, subsType, author, codecName, false, streamTitle);
      all.add(track);
      // Legacy: only text subtitles with a known language
      if (TEXT_SUBTITLE_CODECS.contains(codecName) && language != null) addSubtitleTrack(legacy, track);
    }
    Set<Integer> legacyIndices = legacy.stream().map(SubtitleTrack::streamIndex).collect(Collectors.toSet());
    return all.stream().map(t -> t.withLegacy(legacyIndices.contains(t.streamIndex()))).toList();
  }

  public static MediaInfo parseMediaInfo(JsonNode root) {
    JsonNode format = root.path("format");
    JsonNode video = null;
    for (JsonNode s : root.path("streams")) {
      if ("video".equals(s.path("codec_type").asText())
          && s.path("disposition").path("attached_pic").asInt(0) != 1) {
        video = s;
        break;
      }
    }
    String container = text(format, "format_name");
    Long overallBitrate = positiveLong(format.path("bit_rate"));
    if (video == null) {
      return new MediaInfo(container, overallBitrate, null, null, null, null, null, null,
          null, null, null, null, null, null);
    }

    HdrFormat hdr = HdrFormat.SDR;
    Integer dvProfile = null;
    Integer dvCompatibilityId = null;
    for (JsonNode sd : video.path("side_data_list")) {
      if ("DOVI configuration record".equals(sd.path("side_data_type").asText())) {
        hdr = HdrFormat.DOLBY_VISION;
        dvProfile = sd.hasNonNull("dv_profile") ? sd.get("dv_profile").asInt() : null;
        dvCompatibilityId = sd.hasNonNull("dv_bl_signal_compatibility_id")
            ? sd.get("dv_bl_signal_compatibility_id").asInt() : null;
        break;
      }
    }
    if (hdr == HdrFormat.SDR) {
      String transfer = text(video, "color_transfer");
      if ("smpte2084".equals(transfer)) hdr = HdrFormat.HDR10;
      else if ("arib-std-b67".equals(transfer)) hdr = HdrFormat.HLG;
    }

    String pixelFormat = text(video, "pix_fmt");
    Integer level = video.hasNonNull("level") && video.get("level").asInt() > 0 ? video.get("level").asInt() : null;

    return new MediaInfo(
        container,
        overallBitrate,
        text(video, "codec_name"),
        text(video, "profile"),
        level,
        text(video, "codec_tag_string"),
        bitDepth(video, pixelFormat),
        pixelFormat,
        hdr,
        dvProfile,
        dvCompatibilityId,
        frameRate(video),
        interlaced(video),
        streamBitrate(video)
    );
  }

  private static Integer bitDepth(JsonNode video, String pixelFormat) {
    Integer raw = positiveInt(video, "bits_per_raw_sample");
    if (raw != null) return raw;
    if (pixelFormat == null) return null;
    Matcher m = PIX_FMT_BIT_DEPTH.matcher(pixelFormat);
    return m.find() ? Integer.parseInt(m.group(1)) : 8;
  }

  private static Double frameRate(JsonNode video) {
    Double fps = ratio(text(video, "avg_frame_rate"));
    if (fps == null) fps = ratio(text(video, "r_frame_rate"));
    return fps == null ? null : Math.round(fps * 1000) / 1000.0;
  }

  private static Double ratio(String value) {
    if (value == null) return null;
    String[] parts = value.split("/");
    try {
      double num = Double.parseDouble(parts[0]);
      double den = parts.length > 1 ? Double.parseDouble(parts[1]) : 1;
      return num > 0 && den > 0 ? num / den : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static Boolean interlaced(JsonNode video) {
    String fieldOrder = text(video, "field_order");
    if (fieldOrder == null) return null;
    return switch (fieldOrder) {
      case "progressive" -> false;
      case "tt", "bb", "tb", "bt" -> true;
      default -> null;
    };
  }

  // Stream bitrate; MKV usually only has it in the BPS tag
  private static Long streamBitrate(JsonNode stream) {
    Long bitrate = positiveLong(stream.path("bit_rate"));
    if (bitrate != null) return bitrate;
    JsonNode tags = stream.path("tags");
    bitrate = positiveLong(tags.path("BPS"));
    return bitrate != null ? bitrate : positiveLong(tags.path("BPS-eng"));
  }

  private static String text(JsonNode node, String field) {
    String value = node.path(field).asText(null);
    return value == null || value.isBlank() || "unknown".equals(value) ? null : value;
  }

  private static Integer positiveInt(JsonNode node, String field) {
    Long value = positiveLong(node.path(field));
    return value == null ? null : value.intValue();
  }

  // ffprobe reports most numbers as strings
  private static Long positiveLong(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) return null;
    try {
      long value = node.isNumber() ? node.asLong() : Long.parseLong(node.asText().trim());
      return value > 0 ? value : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static Locale refineLocaleFromTitle(Locale locale, String streamTitle) {
    String t = streamTitle.toLowerCase();
    if (locale == Locale.ES) {
      if (t.contains("latin")) return Locale.ES_419;
      if (t.contains("spain")) return Locale.ES_ES;
    }
    if (locale == Locale.FR) {
      if (t.contains("canad") || t.contains("vfq")) return Locale.FR_CA;
      if (t.contains("france") || t.contains("vff")) return Locale.FR_FR;
    }
    if (locale == Locale.PT) {
      if (t.contains("brazil") || streamTitle.contains("BR")) return Locale.PT_BR;
      if (t.contains("portugal")) return Locale.PT_PT;
    }
    return locale;
  }

  private static void addAudioTrack(List<AudioTrack> tracks, AudioTrack track) {
    if (track.voiceType() == AudioVoiceType.COMMENTARY) {
      boolean hasCommentaryForLang = tracks.stream()
          .anyMatch(t -> t.voiceType() == AudioVoiceType.COMMENTARY
              && java.util.Objects.equals(t.language(), track.language()));
      if (!hasCommentaryForLang) tracks.add(track);
      return;
    }
    for (AudioTrack existing : tracks) {
      Integer cmp = Release.compareAudio(existing, track);
      if (cmp != null && cmp >= 0) return;
    }
    tracks.removeIf(existing -> Release.compareAudio(existing, track) != null);
    tracks.add(track);
  }

  private static void addSubtitleTrack(List<SubtitleTrack> tracks, SubtitleTrack track) {
    for (SubtitleTrack existing : tracks) {
      Integer cmp = Release.compareSubs(existing, track);
      if (cmp != null && cmp >= 0) return;
    }
    tracks.removeIf(existing -> {
      Integer cmp = Release.compareSubs(existing, track);
      return cmp != null && cmp < 0;
    });
    tracks.add(track);
  }
}
