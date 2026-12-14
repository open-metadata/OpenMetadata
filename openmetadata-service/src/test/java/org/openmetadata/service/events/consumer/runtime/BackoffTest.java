package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class BackoffTest {
  private final Backoff exact = new Backoff(() -> 0.5);

  @Test
  void theWaitDoublesFromOneSecondToFiveMinutes() {
    assertEquals(Duration.ofSeconds(1), exact.after(1));
    assertEquals(Duration.ofSeconds(2), exact.after(2));
    assertEquals(Duration.ofSeconds(4), exact.after(3));
    assertEquals(Duration.ofMinutes(5), exact.after(20));
  }

  @Test
  void theWaitIsSpreadByAFifthEitherWay() {
    assertEquals(Duration.ofMillis(800), new Backoff(() -> 0.0).after(1));
    assertEquals(Duration.ofMillis(1200), new Backoff(() -> 1.0).after(1));
  }
}
