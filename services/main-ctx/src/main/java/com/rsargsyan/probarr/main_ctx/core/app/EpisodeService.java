package com.rsargsyan.probarr.main_ctx.core.app;

import com.rsargsyan.probarr.main_ctx.Config;
import com.rsargsyan.probarr.main_ctx.core.Util;
import com.rsargsyan.probarr.main_ctx.core.app.dto.ClientEpisodeDTO;
import com.rsargsyan.probarr.main_ctx.core.app.dto.ClientFullReleaseDTO;
import com.rsargsyan.probarr.main_ctx.core.app.dto.EpisodeCreationDTO;
import com.rsargsyan.probarr.main_ctx.core.app.dto.EpisodeDTO;
import com.rsargsyan.probarr.main_ctx.core.domain.aggregate.Episode;
import com.rsargsyan.probarr.main_ctx.core.domain.aggregate.TVShow;
import com.rsargsyan.probarr.main_ctx.core.domain.valueobject.BlacklistReason;
import com.rsargsyan.probarr.main_ctx.core.exception.ResourceNotFoundException;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.EpisodeRepository;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.TVShowRepository;
import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

@Slf4j
@Service
public class EpisodeService {

  private final EpisodeRepository episodeRepository;
  private final TVShowRepository tvShowRepository;
  private final TVShowScanTransactionService tvShowScanTransactionService;
  private final Config config;

  @Autowired
  public EpisodeService(EpisodeRepository episodeRepository,
                        TVShowRepository tvShowRepository,
                        TVShowScanTransactionService tvShowScanTransactionService,
                        Config config) {
    this.episodeRepository = episodeRepository;
    this.tvShowRepository = tvShowRepository;
    this.tvShowScanTransactionService = tvShowScanTransactionService;
    this.config = config;
  }

  public ClientEpisodeDTO getClientEpisodeByTvShowId(String tvShowIdStr, int seasonNumber, int episodeNumber) {
    Long tvShowId = Util.validateTSID(tvShowIdStr);
    Episode episode = episodeRepository
        .findByTvShowIdAndSeasonNumberAndEpisodeNumber(tvShowId, seasonNumber, episodeNumber)
        .orElseThrow(ResourceNotFoundException::new);
    return ClientEpisodeDTO.from(episode);
  }

  public ClientEpisodeDTO getClientEpisodeByTvShowTmdbId(Long tmdbId, int seasonNumber, int episodeNumber) {
    TVShow tvShow = tvShowRepository.findByTmdbId(tmdbId).orElseThrow(ResourceNotFoundException::new);
    Episode episode = episodeRepository
        .findByTvShowIdAndSeasonNumberAndEpisodeNumber(tvShow.getId(), seasonNumber, episodeNumber)
        .orElseThrow(ResourceNotFoundException::new);
    return ClientEpisodeDTO.from(episode);
  }

  public ClientEpisodeDTO getClientEpisodeByTvShowTvdbId(Long tvdbId, int seasonNumber, int episodeNumber) {
    TVShow tvShow = tvShowRepository.findByTvdbId(tvdbId).orElseThrow(ResourceNotFoundException::new);
    Episode episode = episodeRepository
        .findByTvShowIdAndSeasonNumberAndEpisodeNumber(tvShow.getId(), seasonNumber, episodeNumber)
        .orElseThrow(ResourceNotFoundException::new);
    return ClientEpisodeDTO.from(episode);
  }

  public List<ClientFullReleaseDTO> getClientEpisodeReleasesByTvShowId(String tvShowIdStr, int seasonNumber, int episodeNumber) {
    Long tvShowId = Util.validateTSID(tvShowIdStr);
    return toFullReleases(findEpisode(tvShowId, seasonNumber, episodeNumber));
  }

  public List<ClientFullReleaseDTO> getClientEpisodeReleasesByTvShowTmdbId(Long tmdbId, int seasonNumber, int episodeNumber) {
    TVShow tvShow = tvShowRepository.findByTmdbId(tmdbId).orElseThrow(ResourceNotFoundException::new);
    return toFullReleases(findEpisode(tvShow.getId(), seasonNumber, episodeNumber));
  }

  public List<ClientFullReleaseDTO> getClientEpisodeReleasesByTvShowTvdbId(Long tvdbId, int seasonNumber, int episodeNumber) {
    TVShow tvShow = tvShowRepository.findByTvdbId(tvdbId).orElseThrow(ResourceNotFoundException::new);
    return toFullReleases(findEpisode(tvShow.getId(), seasonNumber, episodeNumber));
  }

  private Episode findEpisode(Long tvShowId, int seasonNumber, int episodeNumber) {
    return episodeRepository
        .findByTvShowIdAndSeasonNumberAndEpisodeNumber(tvShowId, seasonNumber, episodeNumber)
        .orElseThrow(ResourceNotFoundException::new);
  }

  private static List<ClientFullReleaseDTO> toFullReleases(Episode episode) {
    return episode.getReleases().stream().map(ClientFullReleaseDTO::from).toList();
  }

  public List<EpisodeDTO> listEpisodes(String tvShowIdStr, Integer seasonNumber) {
    Long tvShowId = Util.validateTSID(tvShowIdStr);
    return episodeRepository.findByTvShowIdAndSeasonNumber(tvShowId, seasonNumber).stream()
        .map(EpisodeDTO::from)
        .toList();
  }

  public EpisodeDTO getEpisode(String tvShowIdStr, String episodeIdStr) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId)
        .orElseThrow(ResourceNotFoundException::new);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO createEpisode(String tvShowIdStr, EpisodeCreationDTO dto) {
    Long tvShowId = Util.validateTSID(tvShowIdStr);
    TVShow tvShow = tvShowRepository.findById(tvShowId)
        .orElseThrow(ResourceNotFoundException::new);
    Episode episode = new Episode(tvShow, dto.seasonNumber(), dto.episodeNumber(),
        dto.absoluteNumber(), dto.airDate(), dto.runtimeSeconds());
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO updateEpisode(String tvShowIdStr, String episodeIdStr, EpisodeCreationDTO dto) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId)
        .orElseThrow(ResourceNotFoundException::new);
    episode.update(dto.seasonNumber(), dto.episodeNumber(), dto.absoluteNumber(),
        dto.airDate(), dto.runtimeSeconds());
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  public EpisodeDTO triggerScan(String tvShowIdStr, String episodeIdStr) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId)
        .orElseThrow(ResourceNotFoundException::new);
    if (!episode.getReleaseCandidates().isEmpty()) {
      log.info("triggerScan: skipping episode [{}] — {} candidate(s) already pending",
          episodeId, episode.getReleaseCandidates().size());
      return EpisodeDTO.from(episode);
    }
    if (episode.isScanning()) {
      Duration staleTimeout = Duration.ofSeconds(config.episodeScanStaleTimeoutSeconds);
      if (episode.isScanningStale(staleTimeout)) {
        log.warn("triggerScan: episode [{}] has stale scanning state, resetting", episodeId);
        tvShowScanTransactionService.markEpisodeScanDone(episodeId);
      } else {
        log.info("triggerScan: skipping episode [{}] — already scanning", episodeId);
        return EpisodeDTO.from(episode);
      }
    }
    tvShowScanTransactionService.markEpisodeScanning(episodeId);
    Thread.ofVirtual().start(() -> {
      try {
        tvShowScanTransactionService.scanEpisode(episodeId);
      } catch (Exception e) {
        log.error("Async scan failed for episode {}: {}", episodeId, e.getMessage());
        tvShowScanTransactionService.markEpisodeScanDone(episodeId);
      }
    });
    return EpisodeDTO.from(episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new));
  }

  @Transactional
  public EpisodeDTO removeRelease(String tvShowIdStr, String episodeIdStr, String infoHash) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new);
    episode.removeRelease(infoHash);
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO addToBlackList(String tvShowIdStr, String episodeIdStr, String infoHash) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new);
    episode.addToBlackList(infoHash, BlacklistReason.MANUAL);
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO removeFromBlackList(String tvShowIdStr, String episodeIdStr, String infoHash) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new);
    episode.removeFromBlackList(infoHash);
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO addToWhiteList(String tvShowIdStr, String episodeIdStr, String infoHash) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new);
    episode.addToWhiteList(infoHash);
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO removeFromWhiteList(String tvShowIdStr, String episodeIdStr, String infoHash) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new);
    episode.removeFromWhiteList(infoHash);
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO addToCoolDown(String tvShowIdStr, String episodeIdStr, String infoHash) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new);
    episode.addToCoolDown(infoHash);
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public EpisodeDTO removeFromCoolDown(String tvShowIdStr, String episodeIdStr, String infoHash) {
    Long episodeId = Util.validateTSID(episodeIdStr);
    Episode episode = episodeRepository.findById(episodeId).orElseThrow(ResourceNotFoundException::new);
    episode.removeFromCoolDown(infoHash);
    episodeRepository.save(episode);
    return EpisodeDTO.from(episode);
  }

  @Transactional
  public void clearBlackList(String tvShowIdStr, Integer seasonNumber) {
    Long tvShowId = Util.validateTSID(tvShowIdStr);
    List<Episode> episodes = seasonNumber != null
        ? episodeRepository.findByTvShowIdAndSeasonNumber(tvShowId, seasonNumber)
        : episodeRepository.findByTvShowId(tvShowId);
    episodes.forEach(Episode::clearBlackList);
    episodeRepository.saveAll(episodes);
  }

  @Transactional
  public void clearCoolDown(String tvShowIdStr, Integer seasonNumber) {
    Long tvShowId = Util.validateTSID(tvShowIdStr);
    List<Episode> episodes = seasonNumber != null
        ? episodeRepository.findByTvShowIdAndSeasonNumber(tvShowId, seasonNumber)
        : episodeRepository.findByTvShowId(tvShowId);
    episodes.forEach(Episode::clearCoolDown);
    episodeRepository.saveAll(episodes);
  }
}
