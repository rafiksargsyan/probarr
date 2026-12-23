package com.rsargsyan.probarr.main_ctx.core.domain.aggregate;

import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AddReleaseResult;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.BlacklistEntry;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.BlacklistReason;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Locale;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Release;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.ReleaseCandidate;
import com.rsargsyan.probarr.main_ctx.core.exception.InvalidTitleException;
import jakarta.persistence.*;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Entity
public class Movie extends AggregateRoot {

  @Getter
  @Column(nullable = false)
  private String originalTitle;

  @Getter
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private Locale originalLocale;

  @Getter
  private LocalDate releaseDate;

  @Getter
  private Integer runtimeMinutes;

  @Getter
  @Column(unique = true)
  private Long tmdbId;

  @Getter
  @Column(unique = true)
  private String imdbId;

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<String> alternativeTitles = new ArrayList<>();

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<Integer> alternativeReleaseYears = new ArrayList<>();

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<BlacklistEntry> blackList = new ArrayList<>();

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<String> whiteList = new ArrayList<>();

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<String> coolDownList = new ArrayList<>();

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<ReleaseCandidate> releaseCandidates = new ArrayList<>();

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<Release> releases = new ArrayList<>();

  @Getter
  private Instant lastScanAt;

  @Getter
  private Instant lastEnrichedAt;

  @Getter
  private boolean forceScan = false;

  @Getter
  private boolean scanning = false;

  @Getter
  private Instant scanStartedAt;

  @SuppressWarnings("unused")
  Movie() {}

  public Movie(String originalTitle, Locale originalLocale, LocalDate releaseDate,
               Integer runtimeMinutes, Long tmdbId, String imdbId) {
    if (originalTitle == null || originalTitle.isBlank()) {
      throw new InvalidTitleException();
    }
    this.originalTitle = originalTitle;
    this.originalLocale = originalLocale;
    this.releaseDate = releaseDate;
    this.runtimeMinutes = runtimeMinutes;
    this.tmdbId = tmdbId;
    this.imdbId = imdbId;
  }

  public void update(String originalTitle, Locale originalLocale, LocalDate releaseDate,
                     Integer runtimeMinutes, Long tmdbId, String imdbId) {
    if (originalTitle == null || originalTitle.isBlank()) {
      throw new InvalidTitleException();
    }
    this.originalTitle = originalTitle;
    this.originalLocale = originalLocale;
    this.releaseDate = releaseDate;
    this.runtimeMinutes = runtimeMinutes;
    this.tmdbId = tmdbId;
    this.imdbId = imdbId;
    touch();
  }

  public void setTmdbId(Long tmdbId) {
    this.tmdbId = tmdbId;
    touch();
  }

  public void setAlternativeTitles(List<String> titles) {
    this.alternativeTitles = new ArrayList<>(titles);
    touch();
  }

  public void addReleaseCandidate(ReleaseCandidate candidate) {
    boolean exists = releaseCandidates.stream()
        .anyMatch(rc -> rc.infoHash().equals(candidate.infoHash()));
    if (!exists) {
      releaseCandidates.add(candidate);
      touch();
    }
  }

  public void removeReleaseCandidate(String infoHash) {
    if (releaseCandidates.removeIf(rc -> rc.infoHash().equalsIgnoreCase(infoHash))) {
      touch();
    }
  }

  public void updateReleaseCandidateTorrentId(String infoHash, String torrentDownloadId) {
    for (int i = 0; i < releaseCandidates.size(); i++) {
      ReleaseCandidate rc = releaseCandidates.get(i);
      if (rc.infoHash().equalsIgnoreCase(infoHash)) {
        releaseCandidates.set(i, rc.withTorrentDownloadId(torrentDownloadId));
        touch();
        return;
      }
    }
  }

  public void addToCoolDown(String infoHash) {
    String h = infoHash.toLowerCase();
    if (!coolDownList.contains(h)) {
      coolDownList.add(h);
      touch();
    }
  }

  public void removeFromCoolDown(String infoHash) {
    if (coolDownList.remove(infoHash.toLowerCase())) {
      touch();
    }
  }

  // Moves the infoHash to the blacklist rather than just dropping it, so a future scan can't
  // silently re-grab the exact release an admin just chose to delete - see addRelease/
  // MovieProcessorTransactionService, which only ever offers a candidate for re-processing when
  // it isn't already on one of these lists.
  public void removeRelease(String infoHash) {
    boolean removed = releases.removeIf(r -> r.infoHash().equalsIgnoreCase(infoHash));
    if (!removed) return;
    String h = infoHash.toLowerCase();
    whiteList.remove(h);
    boolean alreadyBlacklisted = blackList.stream().anyMatch(e -> e.infoHash().equals(h));
    if (!alreadyBlacklisted) {
      blackList.add(new BlacklistEntry(h, BlacklistReason.MANUAL));
    }
    touch();
  }

  public void addToBlackList(String infoHash, BlacklistReason reason) {
    String h = infoHash.toLowerCase();
    boolean exists = blackList.stream().anyMatch(e -> e.infoHash().equals(h));
    if (!exists) {
      blackList.add(new BlacklistEntry(h, reason));
      touch();
    }
  }

  public void removeFromBlackList(String infoHash) {
    if (blackList.removeIf(e -> e.infoHash().equals(infoHash.toLowerCase()))) {
      touch();
    }
  }

  public void clearCoolDown() {
    if (!coolDownList.isEmpty()) {
      coolDownList.clear();
      touch();
    }
  }

  public void clearBlackListByReason(BlacklistReason reason) {
    if (blackList.removeIf(e -> e.reason() == reason)) {
      touch();
    }
  }

  public boolean isBlacklisted(String infoHash) {
    return blackList.stream().anyMatch(e -> e.infoHash().equals(infoHash.toLowerCase()));
  }

  public boolean isWhiteListed(String infoHash) {
    return whiteList.contains(infoHash.toLowerCase());
  }

  public boolean isOnCoolDown(String infoHash) {
    return coolDownList.contains(infoHash.toLowerCase());
  }

  public void addToWhiteList(String infoHash) {
    String h = infoHash.toLowerCase();
    if (!whiteList.contains(h)) {
      whiteList.add(h);
      touch();
    }
  }

  public void removeFromWhiteList(String infoHash) {
    if (whiteList.remove(infoHash.toLowerCase())) {
      touch();
    }
  }

  public void markScanning() {
    this.scanning = true;
    this.scanStartedAt = Instant.now();
    touch();
  }

  public void markScanDone() {
    this.scanning = false;
    touch();
  }

  public boolean isScanningStale(Duration timeout) {
    return scanning && scanStartedAt != null && scanStartedAt.plus(timeout).isBefore(Instant.now());
  }

  public void setForceScan(boolean forceScan) {
    this.forceScan = forceScan;
    touch();
  }

  public Set<Integer> getAllReleaseYears() {
    Set<Integer> years = alternativeReleaseYears != null ? new HashSet<>(alternativeReleaseYears) : new HashSet<>();
    if (releaseDate != null) years.add(releaseDate.getYear());
    return years;
  }

  public boolean enrichFromTmdb(String titleEnUs, String titleRu, List<String> romanizedTitles,
                                LocalDate releaseDate, Integer runtimeMinutes, String imdbId,
                                List<Integer> alternativeReleaseYears) {
    boolean updated = false;

    if (releaseDate != null && !releaseDate.equals(this.releaseDate)) {
      this.releaseDate = releaseDate;
      updated = true;
    }
    if (runtimeMinutes != null && !runtimeMinutes.equals(this.runtimeMinutes)) {
      this.runtimeMinutes = runtimeMinutes;
      updated = true;
    }
    if (imdbId != null && !imdbId.isBlank() && !imdbId.equals(this.imdbId)) {
      this.imdbId = imdbId;
      updated = true;
    }
    if (this.alternativeTitles.isEmpty()) {
      List<String> titles = new ArrayList<>();
      if (titleEnUs != null) titles.add(titleEnUs);
      if (titleRu != null) titles.add(titleRu);
      titles.addAll(romanizedTitles);
      if (!titles.isEmpty()) {
        this.alternativeTitles = titles;
        updated = true;
      }
    }
    if (alternativeReleaseYears != null && !alternativeReleaseYears.isEmpty()) {
      List<Integer> distinct = alternativeReleaseYears.stream().distinct().sorted().toList();
      if (!distinct.equals(this.alternativeReleaseYears)) {
        this.alternativeReleaseYears = new ArrayList<>(distinct);
        updated = true;
      }
    }

    this.lastEnrichedAt = Instant.now();
    if (updated) touch();
    return updated;
  }

  /**
   * Attempts to add a release, applying comparison logic to determine if it should
   * replace, coexist with, or be rejected in favour of existing releases.
   * Returns true if the release was accepted.
   */
  public AddReleaseResult addRelease(Release newRelease) {
    // Releases outside the legacy algorithm are just kept: they never replace, and are never
    // replaced by, legacy releases.
    if (!newRelease.inLegacy()) return addNonLegacyRelease(newRelease);
    List<Release> toReplace = new ArrayList<>();
    for (Release existing : releases) {
      if (!existing.inLegacyView()) continue;
      Integer cmp = Release.compare(existing, newRelease);
      if (cmp == null) continue;
      if (cmp > 0) return addNonLegacyRelease(newRelease); // existing is strictly better
      if (cmp == 0) {
        if (existing.infoHash().equals(newRelease.infoHash())) return AddReleaseResult.REJECTED;
        if (Release.compare2(existing, newRelease) >= 0) return addNonLegacyRelease(newRelease); // existing wins tiebreaker
        List<String> replaced = collectReplacedHashes(List.of(existing));
        markReplaced(List.of(existing), newRelease.infoHash());
        releases.add(newRelease.withReplacedInfoHashes(replaced));
        touch();
        return new AddReleaseResult(true, List.of(existing));
      }
      toReplace.add(existing); // new is better — mark for replacement
    }
    if (!toReplace.isEmpty()) {
      List<String> replaced = collectReplacedHashes(toReplace);
      markReplaced(toReplace, newRelease.infoHash());
      releases.add(newRelease.withReplacedInfoHashes(replaced));
    } else {
      releases.add(newRelease);
    }
    touch();
    return new AddReleaseResult(true, toReplace);
  }

  private AddReleaseResult addNonLegacyRelease(Release release) {
    if (releases.stream().anyMatch(r -> r.infoHash().equalsIgnoreCase(release.infoHash()))) {
      return AddReleaseResult.REJECTED;
    }
    releases.add(release.withLegacy(false));
    touch();
    return new AddReleaseResult(true, List.of());
  }

  /** Whitelisted by the legacy algorithm, i.e. not merely kept as a non-legacy release. */
  public boolean isAcceptedByLegacy(String infoHash) {
    return isWhiteListed(infoHash)
        && releases.stream().noneMatch(r -> r.infoHash().equalsIgnoreCase(infoHash) && !r.inLegacy());
  }

  // Replaced releases are kept (they can still be good direct-stream options) but leave the
  // legacy view; the new release lists them in replacedInfoHashes, as before.
  private void markReplaced(List<Release> replaced, String replacedByInfoHash) {
    for (int i = 0; i < releases.size(); i++) {
      Release r = releases.get(i);
      if (replaced.stream().anyMatch(x -> x.infoHash().equalsIgnoreCase(r.infoHash()))) {
        releases.set(i, r.withReplacedBy(replacedByInfoHash));
      }
    }
  }

  /** Releases as the legacy APIs show them: non-replaced legacy releases with their legacy tracks. */
  public List<Release> getLegacyReleases() {
    return releases.stream().filter(Release::inLegacyView).map(Release::toLegacyView).toList();
  }

  private static List<String> collectReplacedHashes(List<Release> replaced) {
    List<String> hashes = new ArrayList<>();
    for (Release r : replaced) {
      hashes.add(r.infoHash());
      if (r.replacedInfoHashes() != null) hashes.addAll(r.replacedInfoHashes());
    }
    return hashes;
  }

  /** Refreshes the seed count of releases found in a scan (keys: lower-cased infoHash). */
  public void updateReleaseSeeders(java.util.Map<String, Integer> seedersByInfoHash) {
    boolean changed = false;
    for (int i = 0; i < releases.size(); i++) {
      Release r = releases.get(i);
      Integer seeders = seedersByInfoHash.get(r.infoHash().toLowerCase());
      if (seeders != null && !seeders.equals(r.seeders())) {
        releases.set(i, r.withSeeders(seeders));
        changed = true;
      }
    }
    if (changed) touch();
  }

  public void clearReleaseCandidates() {
    this.releaseCandidates = new ArrayList<>();
    touch();
  }

  /** Drops the candidates that are settled (whitelisted or blacklisted); returns how many were dropped. */
  public int removeSettledReleaseCandidates() {
    int before = releaseCandidates.size();
    if (releaseCandidates.removeIf(rc -> isBlacklisted(rc.infoHash()) || isWhiteListed(rc.infoHash()))) {
      touch();
    }
    return before - releaseCandidates.size();
  }

  public void onScanCompleted() {
    this.lastScanAt = Instant.now();
    this.forceScan = false;
    this.scanning = false;
    touch();
  }
}
