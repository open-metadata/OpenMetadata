package org.openmetadata.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.base.Ticker;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ToolCallLimiterTest {

  @Test
  void aUserOverTheLimitWaitsForTheNextMinuteWithoutHoldingUpOthers() {
    AtomicLong nanos = new AtomicLong();
    ToolCallLimiter limiter =
        new ToolCallLimiter(
            new Ticker() {
              @Override
              public long read() {
                return nanos.get();
              }
            });

    assertThat(limiter.tryAcquire("alice", 2)).isTrue();
    assertThat(limiter.tryAcquire("alice", 2)).isTrue();
    assertThat(limiter.tryAcquire("alice", 2)).isFalse();
    assertThat(limiter.tryAcquire("bob", 2)).isTrue();

    nanos.addAndGet(ToolCallLimiter.WINDOW.toNanos());

    assertThat(limiter.tryAcquire("alice", 2)).isTrue();
  }
}
