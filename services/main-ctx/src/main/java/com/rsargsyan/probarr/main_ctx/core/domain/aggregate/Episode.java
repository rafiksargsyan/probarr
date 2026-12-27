package com.rsargsyan.probarr.main_ctx.core.domain.aggregate;

import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.AddReleaseResult;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.BlacklistEntry;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.BlacklistReason;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.Release;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.ReleaseCandidate;
import com.rsargsyan.probarr.main_ctx.core.exception.InvalidEpisodeException;
import jakarta.persistence.*;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Entity
public class Episode extends AggregateRoot {

  @Getter
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "tvshow_id", nullable = false)
  private TVShow tvShow;

  @Getter
  @Column(name = "season_number")
  private Integer seasonNumber; // null for absolute-numbered episodes

  @Getter
  @Column(name = "episode_number")
  private Integer episodeNumber; // meaningful only when seasonNumber is present

  @Getter
  @Column(name = "absolute_number")
  private Integer absoluteNumber; // null for season-grouped episodes

  @Getter
  private LocalDate airDate;

  @Getter
  private Integer runtimeSeconds;

  @Getter
  private boolean scanning = false;

  @Getter
  private Instant scanStartedAt;

  @Getter
  private Instant lastScanAt;

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<ReleaseCandidate> releaseCandidates = new ArrayList<>();

  @Getter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<Release> releases = new ArrayList<>();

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

  @SuppressWarnings("unused")
  Episode() {}

  public Episode(TVShow tvShow, Integer seasonNumber, Integer episodeNumber,
                 Integer absoluteNumber, LocalDate airDate, Integer runtimeSeconds) {
    validate(seasonNumber, episodeNumber, absoluteNumber);
    this.tvShow = tvShow;
    this.seasonNumber = seasonNumber;
    this.episodeNumber = episodeNumber;
    this.absoluteNumber = absoluteNumber;
    this.airDate = airDate;
    this.runtimeSeconds = runtimeSeconds;
  }

  public void update(Integer seasonNumber, Integer episodeNumber, Integer absoluteNumber,
                     LocalDate airDate, Integer runtimeSeconds) {
    validate(seasonNumber, episodeNumber, absoluteNumber);
    this.seasonNumber = seasonNumber;
    this.episodeNumber = episodeNumber;
    this.absoluteNumber = absoluteNumber;
    this.airDate = airDate;
    this.runtimeSeconds = runtimeSeconds;
    touch();
  }

  private static void validate(Integer seasonNumber, Integer episodeNumber, Integer absoluteNumber) {
    boolean hasSeasonEpisode = seasonNumber != null && episodeNumber != null;
    boolean hasAbsolute = absoluteNumber != null;
    if (!hasSeasonEpisode && !hasAbsolute) {
      throw new InvalidEpisodeException(
          "Episode must have either (seasonNumber + episodeNumber) or absoluteNumber");
    }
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

  /** Why a release found by a scan isn't added as a candidate, null when it is. */
  public String candidateSkipReason(String infoHash) {
    if (isBlacklisted(infoHash)) return "blacklisted";
    if (isWhiteListed(infoHash)) return "already whitelisted";
    // Until the cool-down is cleared: added now, it would only block the next scans
    if (isOnCoolDown(infoHash)) return "on cool-down";
    return null;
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

  // Moves the infoHash to the blacklist rather than just dropping it, so a future scan can't
  // silently re-grab the exact release an admin just chose to delete - mirrors Movie.removeRelease.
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

  // Records a show-level scan that included this episode, without touching the per-episode
  // scanning state.
  public void markScanned() {
    this.lastScanAt = Instant.now();
    touch();
  }

  public void onScanCompleted() {
    this.lastScanAt = Instant.now();
    this.scanning = false;
    touch();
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


  public void clearBlackList() {
    this.blackList = new ArrayList<>();
    touch();
  }

  public void clearCoolDown() {
    this.coolDownList = new ArrayList<>();
    touch();
  }
}
