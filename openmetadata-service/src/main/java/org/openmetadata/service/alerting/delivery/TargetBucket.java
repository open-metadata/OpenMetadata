package org.openmetadata.service.alerting.delivery;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * The pace of sends to one target: a token bucket whose rate may be below one a second. A send
 * first asks how long it would wait, without taking; only a send that goes takes. A refusal halves
 * the rate, and every minute without one doubles it back, up to the configured rate.
 */
public final class TargetBucket {
  private static final long NANOS_PER_SECOND = 1_000_000_000L;
  private static final long GROW_EVERY_NANOS = 60 * NANOS_PER_SECOND;
  private static final double SLOWEST = 1.0 / 3600;

  private final double configured;
  private final LongSupplier nanos;
  private double rate;
  private double tokens;
  private long refilledAt;
  private long steadySince;

  /** {@code perSecond} sends a second at most; the bucket holds one send, or a second's worth. */
  public TargetBucket(double perSecond, LongSupplier nanos) {
    this.configured = perSecond;
    this.nanos = nanos;
    this.rate = perSecond;
    this.refilledAt = nanos.getAsLong();
    this.steadySince = refilledAt;
    this.tokens = capacity();
  }

  /** How long the next send would wait for its permit; zero when it can go now. */
  public synchronized Duration waitFor() {
    refill();
    return tokens >= 1
        ? Duration.ZERO
        : Duration.ofNanos((long) ((1 - tokens) / rate * NANOS_PER_SECOND));
  }

  /** Takes the permit of a send that goes now. */
  public synchronized void take() {
    refill();
    tokens -= 1;
  }

  /** The target refused a send: halve the rate. */
  public synchronized void refused() {
    refill();
    rate = Math.max(SLOWEST, rate / 2);
    tokens = Math.min(tokens, capacity());
    steadySince = nanos.getAsLong();
  }

  /** Whether the rate has grown back to the one this bucket was made for. */
  public synchronized boolean recovered() {
    refill();
    return rate >= configured;
  }

  /** The rate this bucket was made for. */
  public double configured() {
    return configured;
  }

  public synchronized double rate() {
    refill();
    return rate;
  }

  private double capacity() {
    return Math.max(1, rate);
  }

  private void refill() {
    long now = nanos.getAsLong();
    growBack(now);
    tokens = Math.min(capacity(), tokens + (now - refilledAt) * rate / NANOS_PER_SECOND);
    refilledAt = now;
  }

  private void growBack(long now) {
    while (rate < configured && now - steadySince >= GROW_EVERY_NANOS) {
      rate = Math.min(configured, rate * 2);
      steadySince += GROW_EVERY_NANOS;
    }
  }
}
