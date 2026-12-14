package org.openmetadata.service.events.consumer.runtime;

/** Which queue a free general worker takes its next consumer from. */
@FunctionalInterface
interface TurnOrder {
  /** {@code pick} counts the general picks so far. */
  boolean fromBacklog(long pick, boolean freshWaiting, boolean backlogWaiting);

  /** Fresh work first, except one pick in {@code share} goes to the backlog while it waits. */
  static TurnOrder oneIn(int share) {
    return (pick, freshWaiting, backlogWaiting) ->
        backlogWaiting && (!freshWaiting || pick % share == share - 1);
  }
}
