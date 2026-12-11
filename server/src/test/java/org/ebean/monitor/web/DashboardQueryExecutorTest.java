package org.ebean.monitor.web;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class DashboardQueryExecutorTest {

  @Test
  void limitsConcurrentDashboardReadsAcrossSubmittedTasks() throws Exception {
    try (var executor = new DashboardQueryExecutor()) {
      final CountDownLatch release = new CountDownLatch(1);
      final CountDownLatch started = new CountDownLatch(4);
      final AtomicInteger active = new AtomicInteger();
      final AtomicInteger maximumActive = new AtomicInteger();
      final List<CompletableFuture<Integer>> tasks = IntStream.range(0, 8)
        .mapToObj(index -> executor.submit(() -> {
          final int currentActive = active.incrementAndGet();
          maximumActive.accumulateAndGet(currentActive, Math::max);
          started.countDown();
          try {
            release.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
          } finally {
            active.decrementAndGet();
          }
          return index;
        }))
        .toList();

      final boolean fourStarted;
      try {
        fourStarted = started.await(10, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }

      assertThat(tasks.stream().map(CompletableFuture::join).toList())
        .containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
      assertThat(fourStarted).isTrue();
      assertThat(maximumActive.get()).isEqualTo(4);
    }
  }
}
