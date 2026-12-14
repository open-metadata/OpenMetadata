package org.openmetadata.service.governance.workflows.trigger;

import java.util.Set;

/**
 * A bot's change starts the workflow only when its {@code triggeringBots} list that bot; a person's
 * change carries no bot and passes.
 */
public record BotTriggerFilter(Set<String> botUsers) implements TriggerFilter {
  public BotTriggerFilter {
    botUsers = Set.copyOf(botUsers);
  }

  @Override
  public boolean passes(EntityAtEvent at) {
    return at.changedByBot() == null || botUsers.contains(at.changedByBot());
  }
}
