package org.openmetadata.service.events.consumer.api;

import java.util.Set;

/**
 * The change events a consumer can match, by the entity type of the event and by who wrote it. A
 * reader leaves every other event unread: an event outside a consumer's interest can never be one
 * it acts on.
 */
public sealed interface Interest {

  /** Whose changes a consumer reads. */
  enum Authors {
    ANYONE,
    /** Changes written by a bot user are never read. */
    PEOPLE_ONLY
  }

  /** Every entity type. */
  static Interest allTypes() {
    return new All(Authors.ANYONE);
  }

  record All(Authors authors) implements Interest {}

  record Types(Set<String> entityTypes, Authors authors) implements Interest {
    public Types {
      if (entityTypes.isEmpty()) {
        throw new IllegalArgumentException("An empty interest is Nothing");
      }
      entityTypes = Set.copyOf(entityTypes);
    }
  }

  record Nothing() implements Interest {}
}
