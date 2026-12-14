package org.openmetadata.service.governance.workflows.trigger;

import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.service.Entity;

/** The users every bot writes as, so the index can tell a bot's change without a read per event. */
final class BotUsers {
  private BotUsers() {}

  static Set<String> all() {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT name FROM user_entity WHERE isBot = TRUE AND deleted = FALSE")
                    .mapTo(String.class)
                    .stream()
                    .collect(Collectors.toUnmodifiableSet()));
  }
}
