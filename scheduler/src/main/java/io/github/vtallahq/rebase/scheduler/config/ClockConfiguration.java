package io.github.vtallahq.rebase.scheduler.config;

import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfiguration {
  /** The offset lets a demo or crash run reach a rule change without waiting for the real date. */
  @Bean
  Clock clock(@Value("${rebase.clock-offset:PT0S}") Duration offset) {
    return Clock.offset(Clock.systemUTC(), offset);
  }
}
