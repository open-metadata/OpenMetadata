package org.openmetadata.service.alerting.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.ProcessingException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.service.alerting.channel.email.EmailOutcome;
import org.openmetadata.service.events.consumer.EventPublisherException;

/**
 * A send got no answer when it timed out, however deep the cause is; one that failed fast, such as
 * a refused connection, did get one.
 */
class NoAnswerTest {

  static Stream<Arguments> failures() {
    return Stream.of(
        Arguments.of(
            "a read that timed out",
            new EventPublisherException(
                "send failed",
                new ProcessingException(new SocketTimeoutException("Read timed out"))),
            true),
        Arguments.of(
            "a connect that timed out",
            new ProcessingException(new HttpConnectTimeoutException("HTTP connect timed out")),
            true),
        Arguments.of(
            "a refused connection",
            new ProcessingException(new ConnectException("Connection refused")),
            false),
        Arguments.of(
            "an unknown host",
            new ProcessingException(new UnknownHostException("hooks.exmaple.com")),
            false),
        Arguments.of(
            "no route to the host",
            new ProcessingException(new NoRouteToHostException("No route to host")),
            false),
        Arguments.of(
            "a send ended at its deadline",
            new ProcessingException(
                "Timed out after 15 s sending to http://localhost/hook", new TimeoutException()),
            true),
        Arguments.of(
            "an error the target answered with",
            new EventPublisherException("the target answered 500"),
            false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("failures")
  void aFailureIsNoAnswerOnlyWhenTheTargetNeverAnswered(
      String what, Exception failure, boolean noAnswer) {
    assertEquals(noAnswer, NoAnswer.in(failure), what);
  }

  @Test
  void aMailServerTheLibraryTimedOutOnIsNoAnswer() {
    EventPublisherException failed =
        assertThrows(
            EventPublisherException.class,
            () ->
                EmailOutcome.await(
                    CompletableFuture.failedFuture(
                        new IllegalStateException(
                            "Failed to send email", new SocketTimeoutException("Read timed out"))),
                    Duration.ofSeconds(1)));
    assertTrue(NoAnswer.in(failed));
  }

  // The alert's own wait also runs while the email queues behind others on this server.
  @Test
  void anEmailStillWaitedOnIsNotNoAnswer() {
    EventPublisherException waitedOut =
        assertThrows(
            EventPublisherException.class,
            () -> EmailOutcome.await(new CompletableFuture<>(), Duration.ZERO));
    assertFalse(NoAnswer.in(waitedOut));
  }
}
