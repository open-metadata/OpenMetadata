package org.openmetadata.service.alerting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ProcessingException;
import java.net.ConnectException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.channel.IsolatedSends;
import org.openmetadata.service.events.consumer.EventPublisherException;

/** A target that could not be reached is not given up on: each event tries it again. */
class UnreachableTargetTest {

  private static final String TARGET = "https://hooks.example.com/unreachable";
  private final List<String> attempts = new ArrayList<>();
  private final Destination<ChangeEvent> destination = destination();

  @Test
  void aTargetThatCouldNotBeReachedIsTriedAgainForTheNextEvent() {
    sendFailingWith(new ProcessingException(new ConnectException("Connection refused")));
    sendFailingWith(new ProcessingException(new ConnectException("Connection refused")));

    assertEquals(List.of(TARGET, TARGET), attempts, "both events attempted the target");
  }

  private void sendFailingWith(Exception failure) {
    assertThrows(
        EventPublisherException.class,
        () ->
            IsolatedSends.sendToEach(
                List.of(TARGET),
                destination,
                target -> {
                  attempts.add(target);
                  throw failure;
                }));
  }

  @SuppressWarnings("unchecked")
  private static Destination<ChangeEvent> destination() {
    Destination<ChangeEvent> destination = mock(Destination.class);
    when(destination.getSubscriptionDestination()).thenReturn(new SubscriptionDestination());
    return destination;
  }
}
