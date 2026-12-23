package com.rsargsyan.probarr.main_ctx.core.domain.valueobject;

public enum Edition {
  THEATRICAL,
  EXTENDED,
  DIRECTORS_CUT,
  UNRATED,
  REMASTERED,
  IMAX,
  SPECIAL_EDITION,
  CRITERION;

  /** Editions that are usually longer than the theatrical cut TMDB's runtime describes. */
  public boolean isLongerCut() {
    return this == EXTENDED || this == DIRECTORS_CUT || this == UNRATED || this == SPECIAL_EDITION;
  }

  public static Edition fromTitle(String title) {
    if (title == null) return null;
    String t = title.toLowerCase(java.util.Locale.ROOT);
    if (t.contains("imax")) return IMAX;
    if (t.contains("director") && (t.contains("cut") || t.contains("edition"))) return DIRECTORS_CUT;
    // "Расширенная версия": how Russian trackers mark extended cuts
    if (t.contains("extended") || t.contains("расширенная версия")) return EXTENDED;
    if (t.contains("unrated")) return UNRATED;
    if (t.contains("criterion")) return CRITERION;
    if (t.contains("remaster")) return REMASTERED;
    if (t.contains("special edition")) return SPECIAL_EDITION;
    if (t.contains("theatrical")) return THEATRICAL;
    return null;
  }
}
