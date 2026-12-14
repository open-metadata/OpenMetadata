package org.openmetadata.service.alerting.channel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** A refusal's Retry-After, in seconds or as an HTTP date, and one nobody can read. */
class RefusalTest {

  // A date already past asks for no wait at all, which no clock can change.
  @ParameterizedTest(name = "Retry-After \"{0}\" waits {1}")
  @MethodSource("retryAfters")
  void aRetryAfterIsReadInSecondsOrAsADate(String retryAfter, Optional<Duration> wait) {
    assertEquals(
        wait,
        Refusal.of(429, retryAfter).retryAfter(),
        "the wait Retry-After " + retryAfter + " asks for");
  }

  static Stream<Arguments> retryAfters() {
    return Stream.of(
        Arguments.of("7", Optional.of(Duration.ofSeconds(7))),
        Arguments.of("Wed, 21 Oct 2015 07:28:00 GMT", Optional.of(Duration.ZERO)),
        Arguments.of("soon", Optional.empty()),
        Arguments.of("", Optional.empty()),
        Arguments.of(null, Optional.empty()));
  }
}
