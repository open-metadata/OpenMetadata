package org.openmetadata.service.alerting.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** R8's pacing rules for one target, on a clock the test moves. */
class TargetBucketTest {
  private final AtomicLong nanos = new AtomicLong();

  @Test
  void aSendGoesAtOnceThenTheNextWaitsForTheRate() {
    TargetBucket bucket = new TargetBucket(1, nanos::get);
    assertEquals(Duration.ZERO, bucket.waitFor());
    bucket.take();
    assertEquals(Duration.ofSeconds(1), bucket.waitFor());
    advance(Duration.ofMillis(400));
    assertEquals(Duration.ofMillis(600), bucket.waitFor());
  }

  @Test
  void aRateBelowOneASecondSpacesSendsFurther() {
    TargetBucket bucket = new TargetBucket(0.2, nanos::get);
    bucket.take();
    assertEquals(Duration.ofSeconds(5), bucket.waitFor());
  }

  @Test
  void askingDoesNotTake() {
    TargetBucket bucket = new TargetBucket(1, nanos::get);
    bucket.waitFor();
    bucket.waitFor();
    assertEquals(Duration.ZERO, bucket.waitFor());
  }

  @Test
  void aRefusalHalvesTheRateAndEachMinuteWithoutOneDoublesItBack() {
    TargetBucket bucket = new TargetBucket(4, nanos::get);
    bucket.refused();
    bucket.refused();
    assertEquals(1.0, bucket.rate());
    advance(Duration.ofSeconds(59));
    assertEquals(1.0, bucket.rate());
    advance(Duration.ofSeconds(1));
    assertEquals(2.0, bucket.rate());
    advance(Duration.ofMinutes(5));
    assertEquals(4.0, bucket.rate(), "never past the configured rate");
  }

  private void advance(Duration by) {
    nanos.addAndGet(by.toNanos());
  }
}
