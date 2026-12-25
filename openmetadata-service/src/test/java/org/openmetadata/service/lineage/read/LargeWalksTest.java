package org.openmetadata.service.lineage.read;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Who gets a place for a large walk, and when it is given back. */
class LargeWalksTest {
  private final LargeWalks walks = new LargeWalks(2);

  @Test
  void aThirdRequest_getsAPlaceOnceOneIsGivenBack() {
    final LargeWalks.Turn first = walks.turn(false);
    assertTrue(first.take(Duration.ZERO), "the first gets a place");
    assertTrue(walks.turn(false).take(Duration.ZERO), "the second gets a place");
    final LargeWalks.Turn third = walks.turn(false);
    assertFalse(third.take(Duration.ZERO), "there are only two");

    first.close();

    assertTrue(third.take(Duration.ZERO), "the first gave its place back");
  }

  @Test
  void aRequestThatWalksTwice_needsOnePlace() {
    final LargeWalks.Turn turn = walks.turn(false);
    turn.take(Duration.ZERO);

    assertTrue(turn.take(Duration.ZERO), "it has a place already");
    assertTrue(walks.turn(false).take(Duration.ZERO), "and left the other one free");
  }

  @Test
  void bots_leaveHalfOfThePlacesToPeople() {
    assertTrue(walks.turn(true).take(Duration.ZERO), "one bot gets a place");

    assertFalse(walks.turn(true).take(Duration.ZERO), "a second bot does not");
    assertTrue(walks.turn(false).take(Duration.ZERO), "a person does");
  }

  @Test
  void aBotThatWasRefused_doesNotKeepTheNextOneOut() {
    final LargeWalks.Turn person = walks.turn(false);
    person.take(Duration.ZERO);
    walks.turn(false).take(Duration.ZERO);
    assertFalse(walks.turn(true).take(Duration.ZERO), "people have both places");

    person.close();

    assertTrue(walks.turn(true).take(Duration.ZERO), "the place is free for a bot");
  }
}
