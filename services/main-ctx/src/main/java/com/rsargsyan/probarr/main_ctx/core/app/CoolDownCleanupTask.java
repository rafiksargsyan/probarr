package com.rsargsyan.probarr.main_ctx.core.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import com.rsargsyan.probarr.main_ctx.Config;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Slf4j
@Configuration
public class CoolDownCleanupTask {

  @Bean
  public RecurringTask<Void> coolDownCleanup(CoolDownCleanupService coolDownCleanupService, Config config) {
    return Tasks.recurring("cooldown-cleanup",
            Schedules.fixedDelay(Duration.ofSeconds(config.coolDownClearIntervalSeconds)))
        .execute((instance, ctx) -> {
          log.info("Running cool-down cleanup");
          coolDownCleanupService.clearCoolDowns();
        });
  }
}
