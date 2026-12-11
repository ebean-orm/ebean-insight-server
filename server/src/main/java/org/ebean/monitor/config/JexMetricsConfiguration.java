package org.ebean.monitor.config;

import io.avaje.inject.Bean;
import io.avaje.inject.Factory;
import io.avaje.inject.Priority;
import io.avaje.jex.http.HttpFilter;
import io.avaje.jex.http.HttpResponseException;
import io.avaje.metrics.jex.JexMetricsFilter;

@Factory
final class JexMetricsConfiguration {

  @Bean
  @Priority(-50)
  JexMetricsFilter jexMetricsFilter() {
    return JexMetricsFilter.builder()
      .excludePaths("/health")
      .build();
  }

  @Bean
  @Priority(-40)
  HttpFilter responseStatusFilter() {
    return (context, chain) -> {
      try {
        chain.proceed();
      } catch (HttpResponseException e) {
        // upstream JexMetricsFilter should really handle this
        context.status(e.status());
        throw e;
      }
    };
  }
}
