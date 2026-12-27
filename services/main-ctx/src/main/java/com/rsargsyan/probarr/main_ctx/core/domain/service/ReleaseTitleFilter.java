package com.rsargsyan.probarr.main_ctx.core.domain.service;

import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.LegacyExclusion;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.RipType;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Rejects releases matching Radarr custom formats configured with score -10000
 * (BR-DISK, 3D, Extras, LQ, LQ Release Title, Upscaled, DV, Trailer)
 * plus the Raw-HD quality which was disabled in the quality profile.
 *
 * AV1, Dolby Vision and the YIFY / YTS / RARBG / GalaxyRG groups are not rejected: {@link #legacyExclusions}
 * marks them instead, so they're kept as candidates but ignored by the legacy selection algorithm.
 */
public class ReleaseTitleFilter {

  // --- AV1 ---
  private static final Pattern AV1 = Pattern.compile(
      "\\bAV1\\b",
      Pattern.CASE_INSENSITIVE
  );

  // --- BR-DISK ---
  private static final Pattern BR_DISK = Pattern.compile(
      "^(?!.*\\b((?<!HD[._ -]|HD)DVD|BDRip|720p|MKV|XviD|WMV|d3g|(BD)?REMUX" +
      "|^(?=.*1080p)(?=.*HEVC)|[xh][-_. ]?26[45]|German.*[DM]L" +
      "|((?<=\\d{4}).*German.*([DM]L)?)(?=.*\\b(AVC|HEVC|VC[-_. ]?1|MVC|MPEG[-_. ]?2)\\b))\\b)" +
      "(((?=.*\\b(Blu[-_. ]?ray|BD|HD[-_. ]?DVD)\\b)(?=.*\\b(AVC|HEVC|VC[-_. ]?1|MVC|MPEG[-_. ]?2|BDMV|ISO)\\b))" +
      "|^((?=.*\\b(((?=.*\\b((.*_)?COMPLETE.*|Dis[ck])\\b)(?=.*(Blu[-_. ]?ray|HD[-_. ]?DVD)))" +
      "|3D[-_. ]?BD|BR[-_. ]?DISK|Full[-_. ]?Blu[-_. ]?ray|^((?=.*((BD|UHD)[-_. ]?(25|50|66|100|ISO)))))))).*",
      Pattern.CASE_INSENSITIVE
  );

  // --- 3D ---
  private static final Pattern THREE_D = Pattern.compile(
      "(?<=\\b[12]\\d{3}\\b).*\\b(3d|sbs|half[ .-]ou|half[ .-]sbs)\\b" +
      "|\\b(BluRay3D|BD3D)\\b",
      Pattern.CASE_INSENSITIVE
  );

  // --- Extras ---
  private static final Pattern EXTRAS = Pattern.compile(
      "(?<=\\b[12]\\d{3}\\b).*\\b(Extras|Bonus|Extended[ ._-]Clip)\\b" +
      "|(?<=\\bS\\d+\\b).*\\b(Extras|Bonus|Extended[ ._-]Clip)\\b",
      Pattern.CASE_INSENSITIVE
  );

  // --- LQ (Release Title) ---
  private static final Pattern LQ_TITLE = Pattern.compile(
      "\\b(1XBET)\\b" +
      "|\\b(BEN[ ._-]THE[ ._-]MEN)\\b" +
      "|(?=.*?(\\b2160p\\b))(?=.*?(\\bBiTOR\\b))" +
      "|(?<!-)\\b(jennaortega(UHD)?)\\b" +
      "|\\b(TeeWee)\\b" +
      "|\\b(Will1869)\\b",
      Pattern.CASE_INSENSITIVE
  );

  // --- LQ (Release Group) ---
  private static final Pattern LQ_GROUP = Pattern.compile(
      "(?i)^(24xHD|41RGB|4K4U|AROMA|aXXo|AZAZE|BARC0DE|BdC|beAst|BRiNK|C4K|CDDHD|CHAOS|CHD|CHX|CiNE" +
      "|CREATiVE24|CrEwSaDe|CTFOH|d3g|DDR|DepraveD|DNL|EPiC|EuReKA|EVO|FaNGDiNG0|FGT|FRDS|FZHD" +
      "|GHD|GHOSTS|GPTHD|HDS|HDT|HDTime|HDWinG|HiQVE|iNTENSO|iPlanet|iVy|jennaortega(UHD)?" +
      "|JFF|KiNGDOM|KIRA|L0SERNIGHT|LAMA|Leffe|Liber8|LiGaS|MarkII|MeGusta|mHD|mSD|MTeam|MT" +
      "|MySiLU|NhaNc3|nHD|nikt0|nSD|OFT|PATOMiEL|PiRaTeS|PRODJi|PSA|PTNK|RDN|Rifftrax" +
      "|RU4HD|SANTi|SasukeducK|Scene|ShieldBearer|STUTTERSHIT|SWTYBLZ|tarunk9c|TBS|TG|TEKNO3D" +
      "|Tigole|TIKO|VIDEOHOLE|VISIONPLUSHDR(-X|1000)?|WAF|WiKi|worldmkv|x0r|XLF|Zero00|Zeus)$"
  );

  // Pahe and NoGroup have partial match patterns — keep them separate
  private static final Pattern LQ_GROUP_PARTIAL = Pattern.compile(
      "(?i)(Pahe(\\.(ph|in))?\\b|NoGr(ou)?p|\\b24xHD\\b)"
  );

  // LQ groups that are kept (marked) rather than rejected. Matched anywhere in the title, since
  // they're often written in brackets ("[YTS.MX]") rather than as a "-GROUP" suffix.
  private static final Pattern MARKED_LQ_GROUP = Pattern.compile(
      "\\b(YIFY|YTS|RARBG|GalaxyRG(265)?)\\b",
      Pattern.CASE_INSENSITIVE
  );

  // --- Upscaled ---
  private static final Pattern UPSCALED = Pattern.compile(
      "(?=.*\\b(HEVC)\\b)(?=.*\\b(AI)\\b)" +
      "|\\b(Re-?grade)\\b" +
      "|\\b(The[ ._-]?Upscaler)\\b" +
      "|(?<=\\b[12]\\d{3}\\b).*\\b(UPS|Up(s(caled?|UHD)|(Rez)))\\b",
      Pattern.CASE_INSENSITIVE
  );

  // --- DV (Dolby Vision) ---
  private static final Pattern DV = Pattern.compile(
      "\\b(dv|dovi|dolby[ .]?v(ision)?)\\b",
      Pattern.CASE_INSENSITIVE
  );

  // --- Trailer (title part; size check done separately) ---
  // Whole words only; UNICODE_CHARACTER_CLASS so \\b also works around the Cyrillic words.
  private static final Pattern TRAILER_TITLE = Pattern.compile(
      "\\b(trailer|\u0442\u0440\u0435\u0439\u043b\u0435\u0440|\u0442\u0438\u0437\u0435\u0440|tizer|soundtrack)\\b",
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS
  );

  private static final long TWO_GB = 2L * 1024 * 1024 * 1024;

  /**
   * Returns the name of the matching format/quality if the release should be rejected, or null if it passes.
   *
   * @param checkTrailer whether to apply the small-"trailer" check. Callers turn it off for TV
   *                     (episodes are routinely under the size threshold) and for titles whose own
   *                     name contains one of the trailer words (e.g. "Trailer Park Boys").
   */
  public static String reject(String title, Long sizeBytes, boolean checkTrailer) {
    if (title == null) return null;

    if (BR_DISK.matcher(title).find())   return "BR-DISK";
    if (THREE_D.matcher(title).find())   return "3D";
    if (EXTRAS.matcher(title).find())    return "Extras";
    if (LQ_TITLE.matcher(title).find())  return "LQ (Release Title)";
    if (UPSCALED.matcher(title).find())  return "Upscaled";

    if (checkTrailer && TRAILER_TITLE.matcher(title).find() && sizeBytes != null && sizeBytes < TWO_GB)
      return "Trailer";

    String group = extractGroup(title);
    if (group != null) {
      if (LQ_GROUP.matcher(group).matches())         return "LQ";
      if (LQ_GROUP_PARTIAL.matcher(group).find())    return "LQ";
    }

    return null;
  }

  /** Reasons to keep the release but leave it out of the legacy selection algorithm. */
  public static List<LegacyExclusion> legacyExclusions(String title) {
    List<LegacyExclusion> result = new ArrayList<>();
    if (title == null) return result;
    if (AV1.matcher(title).find())             result.add(LegacyExclusion.AV1);
    if (DV.matcher(title).find())              result.add(LegacyExclusion.DOLBY_VISION);
    if (MARKED_LQ_GROUP.matcher(title).find()) result.add(LegacyExclusion.LQ_GROUP);
    if (RipType.fromTitle(title) == null)      result.add(LegacyExclusion.UNKNOWN_RIP_TYPE);
    return result;
  }

  /** True if any of the given names (a movie's or show's own titles) contains a trailer word. */
  public static boolean containsTrailerWord(List<String> names) {
    if (names == null) return false;
    return names.stream().anyMatch(n -> n != null && TRAILER_TITLE.matcher(n).find());
  }

  private static String extractGroup(String title) {
    int lastDash = title.lastIndexOf('-');
    if (lastDash < 0 || lastDash == title.length() - 1) return null;
    String group = title.substring(lastDash + 1).trim();
    // Strip trailing junk like [hash], (1080p), etc.
    group = group.replaceAll("[\\[({].*", "").trim();
    return group.isEmpty() ? null : group;
  }
}
