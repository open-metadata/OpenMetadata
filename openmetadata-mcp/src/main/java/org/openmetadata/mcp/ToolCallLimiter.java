package org.openmetadata.mcp;

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts each user's tool calls in a one-minute window that starts at their first call.
 * ADR:2026-12-15-mcp-limits-tool-calls-per-user
 *
 * <p>Counts live in this server's memory, so a cluster of N servers allows N times the
 * limit, and a user evicted past {@link #MAX_USERS} starts a fresh window. A shared store is the
 * upgrade if one server's view is ever not enough.
 */
final class ToolCallLimiter {
  static final Duration WINDOW = Duration.ofMinutes(1);
  private static final int MAX_USERS = 10_000;

  private final Cache<String, AtomicInteger> callsByUser;

  ToolCallLimiter() {
    this(Ticker.systemTicker());
  }

  ToolCallLimiter(Ticker ticker) {
    this.callsByUser =
        CacheBuilder.newBuilder()
            .ticker(ticker)
            .expireAfterWrite(WINDOW)
            .maximumSize(MAX_USERS)
            .build();
  }

  /** Counts this call and says whether it is within {@code limitPerMinute}. */
  boolean tryAcquire(String userName, int limitPerMinute) {
    try {
      return callsByUser.get(userName, AtomicInteger::new).incrementAndGet() <= limitPerMinute;
    } catch (ExecutionException e) {
      throw new IllegalStateException("Could not count tool calls for " + userName, e);
    }
  }
}
