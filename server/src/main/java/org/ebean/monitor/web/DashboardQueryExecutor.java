package org.ebean.monitor.web;

import io.avaje.inject.PreDestroy;
import jakarta.inject.Singleton;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * Runs dashboard reads concurrently while limiting database load across requests.
 */
@Singleton
public final class DashboardQueryExecutor implements AutoCloseable {

  private static final int MAX_CONCURRENT_READS = 4;

  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final Semaphore permits = new Semaphore(MAX_CONCURRENT_READS, true);

  /**
   * Submit a blocking dashboard read to a virtual thread with a shared concurrency limit.
   */
  public <T> CompletableFuture<T> submit(Supplier<T> query) {
    return CompletableFuture.supplyAsync(() -> {
      try {
        permits.acquire();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new CompletionException("Interrupted waiting for a dashboard query permit", e);
      }
      try {
        return query.get();
      } finally {
        permits.release();
      }
    }, executor);
  }

  @PreDestroy
  @Override
  public void close() {
    executor.close();
  }
}
