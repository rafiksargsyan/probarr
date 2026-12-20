package com.rsargsyan.probarr.main_ctx.core.app;

import com.rsargsyan.probarr.main_ctx.core.ports.repository.EpisodeRepository;
import com.rsargsyan.probarr.main_ctx.core.ports.repository.MovieRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
public class CoolDownCleanupService {

  private final MovieRepository movieRepository;
  private final EpisodeRepository episodeRepository;

  @Autowired
  public CoolDownCleanupService(MovieRepository movieRepository, EpisodeRepository episodeRepository) {
    this.movieRepository = movieRepository;
    this.episodeRepository = episodeRepository;
  }

  public void clearCoolDowns() {
    List<Long> movieIds = movieRepository.findIdsWithCoolDown();
    for (Long id : movieIds) {
      try {
        movieRepository.findById(id).ifPresent(movie -> {
          movie.clearCoolDown();
          movieRepository.save(movie);
        });
      } catch (Exception e) {
        log.error("Failed to clear cool-down for movie id {}: {}", id, e.getMessage());
      }
    }
    log.info("Cleared cool-down list for {} movie(s)", movieIds.size());

    List<Long> episodeIds = episodeRepository.findIdsWithCoolDown();
    for (Long id : episodeIds) {
      try {
        episodeRepository.findById(id).ifPresent(episode -> {
          episode.clearCoolDown();
          episodeRepository.save(episode);
        });
      } catch (Exception e) {
        log.error("Failed to clear cool-down for episode id {}: {}", id, e.getMessage());
      }
    }
    log.info("Cleared cool-down list for {} episode(s)", episodeIds.size());
  }
}
