package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;
import java.util.Map;

/** Reads the entities a batch of events needs, once each. */
@FunctionalInterface
public interface EntitiesAtEvents {
  Map<EntityAtEventReader.Wanted, EntityAtEvent> read(List<EntityAtEventReader.Wanted> wanted);
}
