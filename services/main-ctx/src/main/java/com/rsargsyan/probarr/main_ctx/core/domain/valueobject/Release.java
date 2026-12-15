package com.rsargsyan.probarr.main_ctx.core.domain.valueobject;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.rsargsyan.probarr.main_ctx.core.domain.localentity.AudioTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.localentity.SubtitleTrack;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.SubsAuthor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@JsonIgnoreProperties(ignoreUnknown = true)
public record Release(
    String infoHash,
    String filePath,
    Long fileSizeBytes,
    Resolution resolution,
    Integer width,
    Integer height,
    RipType ripType,
    Edition edition,
    Integer runtimeSeconds,
    List<AudioTrack> audioTracks,
    List<SubtitleTrack> subtitleTracks,
    Instant addedAt,
    String torrentSource,
    Integer fileIndex,
    List<String> replacedInfoHashes,
    // Latest seed count the indexer reported for this torrent; refreshed on every scan that finds
    // it. Null for releases stored before this field existed, until their next scan.
    Integer seeders,
    // Container / video details. Null for releases stored before this field existed.
    MediaInfo mediaInfo,
    // Whether the legacy selection algorithm accepted the release. False when it was superseded, over
    // the size limit, or lost the comparison to an existing release. Null for
    // releases stored before this field existed - those all were legacy.
    Boolean legacy,
    // Set when the legacy algorithm replaced this release with a better one (that one's infoHash).
    // The release is kept for the full release list but no longer part of the legacy view.
    String replacedBy
) {

  public Release withReplacedInfoHashes(List<String> hashes) {
    return new Release(infoHash, filePath, fileSizeBytes, resolution, width, height,
        ripType, edition, runtimeSeconds, audioTracks, subtitleTracks,
        addedAt, torrentSource, fileIndex, hashes, seeders, mediaInfo, legacy, replacedBy);
  }

  public Release withSeeders(Integer seeders) {
    return new Release(infoHash, filePath, fileSizeBytes, resolution, width, height,
        ripType, edition, runtimeSeconds, audioTracks, subtitleTracks,
        addedAt, torrentSource, fileIndex, replacedInfoHashes, seeders, mediaInfo, legacy, replacedBy);
  }

  public Release withReplacedBy(String replacedBy) {
    return new Release(infoHash, filePath, fileSizeBytes, resolution, width, height,
        ripType, edition, runtimeSeconds, audioTracks, subtitleTracks,
        addedAt, torrentSource, fileIndex, replacedInfoHashes, seeders, mediaInfo, legacy, replacedBy);
  }

  public Release withLegacy(Boolean legacy) {
    return new Release(infoHash, filePath, fileSizeBytes, resolution, width, height,
        ripType, edition, runtimeSeconds, audioTracks, subtitleTracks,
        addedAt, torrentSource, fileIndex, replacedInfoHashes, seeders, mediaInfo, legacy, replacedBy);
  }

  // The helpers below are deliberately not named isXxx/getXxx: they must not end up as extra
  // properties in the stored JSON.

  /** Accepted by the legacy algorithm (whether or not it was replaced since). */
  public boolean inLegacy() {
    return legacy == null || legacy;
  }

  /** Part of the legacy view: a legacy release that hasn't been replaced. */
  public boolean inLegacyView() {
    return inLegacy() && replacedBy == null;
  }

  public List<AudioTrack> legacyAudioTracks() {
    return audioTracks == null ? List.of() : audioTracks.stream().filter(AudioTrack::inLegacy).toList();
  }

  public List<SubtitleTrack> legacySubtitleTracks() {
    return subtitleTracks == null ? List.of() : subtitleTracks.stream().filter(SubtitleTrack::inLegacy).toList();
  }

  /** This release as the legacy APIs show it: only the tracks the legacy algorithm uses. */
  public Release toLegacyView() {
    return new Release(infoHash, filePath, fileSizeBytes, resolution, width, height,
        ripType, edition, runtimeSeconds, legacyAudioTracks(), legacySubtitleTracks(),
        addedAt, torrentSource, fileIndex, replacedInfoHashes, seeders, mediaInfo, legacy, replacedBy);
  }

  // Priority lists per locale (index 0 = highest priority)
  private static final Map<Locale, List<SubsAuthor>> SUBS_AUTHOR_PRIORITY = Map.of(
      Locale.RU, List.of(
          SubsAuthor.HDREZKA_18PLUS,
          SubsAuthor.COOL_STORY_BLOG_18PLUS,
          SubsAuthor.HDREZKA,
          SubsAuthor.COOL_STORY_BLOG,
          SubsAuthor.TVSHOWS,
          SubsAuthor.KINOMANIA
      )
  );

  private static final Map<Locale, List<AudioAuthor>> AUDIO_AUTHOR_PRIORITY = Map.of(
      Locale.RU, List.of(
          AudioAuthor.PIFAGOR,
          AudioAuthor.MOVIE_DALEN,
          AudioAuthor.BRAVO_RECORDS_GEORGIA,
          AudioAuthor.MOVIE_DUBBING,
          AudioAuthor.READ_HEAD_SOUND,
          AudioAuthor.NOVAMEDIA,
          AudioAuthor.RENTV,
          AudioAuthor.KRAVEC_RECORDS,
          AudioAuthor.LOSTFILM,
          AudioAuthor.KIRILLICA,
          AudioAuthor.IVI,
          AudioAuthor.KINOMANIA,
          AudioAuthor.TVSHOWS,
          AudioAuthor.HDREZKA,
          AudioAuthor.VIRUSEPROJECT,
          AudioAuthor.JASKIER,
          AudioAuthor.HDREZKA_18PLUS,
          AudioAuthor.VIRUSEPROJECT_18PLUS,
          AudioAuthor.JASKIER_18PLUS
      ),
      Locale.UK, List.of(
          AudioAuthor.POSTMODERN,
          AudioAuthor.ONE_PLUS_ONE
      ),
      Locale.BE, List.of(
          AudioAuthor.KINAKONG
      )
  );

  /**
   * Compares two releases to determine which is superior.
   * Returns null if they are incomparable (should coexist), positive if r1 is better,
   * negative if r2 is better, 0 if tied (use compare2 as tiebreaker).
   *
   * Releases with different editions are always incomparable. Only legacy tracks are compared.
   */
  public static Integer compare(Release r1, Release r2) {
    if (r1.edition() != null && r2.edition() != null && r1.edition() != r2.edition()) return null;

    List<AudioTrack> r1Audio = r1.legacyAudioTracks();
    List<AudioTrack> r2Audio = r2.legacyAudioTracks();
    List<AudioTrack> r1Unmatched = new ArrayList<>(r1Audio);
    List<AudioTrack> r2Unmatched = new ArrayList<>(r2Audio);

    for (AudioTrack a1 : r1Audio) {
      for (AudioTrack a2 : r2Audio) {
        Integer cmp = compareAudio(a1, a2);
        if (cmp == null) continue;
        if (cmp <= 0) r1Unmatched.remove(a1);
        if (cmp >= 0) r2Unmatched.remove(a2);
      }
    }

    // Both sides have unique audio not found in the other — incomparable, coexist
    if (!r1Unmatched.isEmpty() && !r2Unmatched.isEmpty()) return null;

    if (r1Unmatched.isEmpty() && r2Unmatched.isEmpty()) {
      // All audios matched — compare by rip quality and resolution
      if (r1.ripType().isLowQuality() || r2.ripType().isLowQuality()) {
        int ripCmp = Integer.compare(r1.ripType().quality(), r2.ripType().quality());
        if (ripCmp != 0) return ripCmp;
      }
      int resCmp = r1.resolution().compareTo(r2.resolution());
      if (resCmp != 0) return resCmp;
    }

    int audioSizeCmp = r1Unmatched.size() - r2Unmatched.size();
    if (audioSizeCmp != 0) {
      if (audioSizeCmp < 0 && r1.resolution() == Resolution.UHD_4K && r2.resolution() != Resolution.UHD_4K) return null;
      if (audioSizeCmp > 0 && r2.resolution() == Resolution.UHD_4K && r1.resolution() != Resolution.UHD_4K) return null;
      return audioSizeCmp;
    }
    return Boolean.compare(r1.edition() != null, r2.edition() != null);
  }

  /**
   * Tiebreaker for releases with compare == 0.
   * Positive means r1 is better, negative means r2 is better.
   */
  public static int compare2(Release r1, Release r2) {
    long sevenDaysMs = 7L * 24 * 60 * 60 * 1000;
    if (Math.abs(r1.addedAt().toEpochMilli() - r2.addedAt().toEpochMilli()) < sevenDaysMs) {
      int ripCmp = Integer.compare(r1.ripType().quality(), r2.ripType().quality());
      if (ripCmp != 0) return ripCmp;
      int subsCmp = Integer.compare(r1.legacySubtitleTracks().size(), r2.legacySubtitleTracks().size());
      if (subsCmp != 0) return subsCmp;
      return 0;
    }
    return r1.addedAt().compareTo(r2.addedAt()); // newer is better
  }

  /**
   * Compares two audio tracks. Returns null if they are not comparable (different
   * languages, or both are commentary tracks). Positive means a1 is better.
   */
  public static Integer compareAudio(AudioTrack a1, AudioTrack a2) {
    if ((a1.voiceType() == AudioVoiceType.COMMENTARY) != (a2.voiceType() == AudioVoiceType.COMMENTARY)) return null;
    if (!Objects.equals(a1.language(), a2.language())) return null;

    int voiceCmp = Integer.compare(voiceTypePriority(a1.voiceType()), voiceTypePriority(a2.voiceType()));
    if (voiceCmp != 0) return voiceCmp;

    // Same voice type — compare authors
    if (a1.author() == null && a2.author() == null) return 0;
    if (a1.author() == null) return -1;
    if (a2.author() == null) return 1;
    if (a1.author() == a2.author()) return 0;

    List<AudioAuthor> priorityList = AUDIO_AUTHOR_PRIORITY.getOrDefault(a1.language(), List.of());
    int i1 = priorityList.indexOf(a1.author());
    int i2 = priorityList.indexOf(a2.author());
    if (i1 == -1 && i2 == -1) return null; // both unknown priority, incomparable
    if (i1 == -1) return -1; // a2 in list, a1 not → a2 wins
    if (i2 == -1) return 1;  // a1 in list, a2 not → a1 wins
    int ret = Integer.compare(i2, i1); // lower index = higher priority
    // LOSTFILM beats HDREZKA DUB regardless of priority list position
    if (a1.voiceType() != AudioVoiceType.DUB && a1.author() == AudioAuthor.HDREZKA && a2.author() == AudioAuthor.LOSTFILM) ret = -1;
    if (a2.voiceType() == AudioVoiceType.DUB && a2.author() == AudioAuthor.HDREZKA && a1.author() == AudioAuthor.LOSTFILM) ret = 1;
    return ret;
  }

  /**
   * Compares two subtitle tracks. Returns null if they are not comparable (different language or type).
   * Positive means s1 is better.
   */
  public static Integer compareSubs(SubtitleTrack s1, SubtitleTrack s2) {
    if (!Objects.equals(s1.language(), s2.language()) || !Objects.equals(s1.subsType(), s2.subsType())) return null;
    if (s1.author() == null && s2.author() == null) return 0;
    if (s1.author() == null) return -1;
    if (s2.author() == null) return 1;
    if (s1.author() == s2.author()) return 0;
    List<SubsAuthor> priorityList = SUBS_AUTHOR_PRIORITY.getOrDefault(s1.language(), List.of());
    int i1 = priorityList.indexOf(s1.author());
    int i2 = priorityList.indexOf(s2.author());
    if (i1 == -1 && i2 == -1) return null;
    if (i1 == -1) return -1;
    if (i2 == -1) return 1;
    return Integer.compare(i2, i1); // lower index = higher priority
  }

  private static int voiceTypePriority(AudioVoiceType v) {
    if (v == null) return -1;
    return switch (v) {
      case ORIGINAL -> 4;
      case DUB -> 3;
      case MVO -> 2;
      case DVO -> 1;
      case SO -> 0;
      case COMMENTARY -> -1;
    };
  }
}
