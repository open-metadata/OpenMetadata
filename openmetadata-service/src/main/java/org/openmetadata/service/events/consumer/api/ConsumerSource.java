package org.openmetadata.service.events.consumer.api;

import java.util.List;

/** Lists the consumers a feature provides on this server. Found with ServiceLoader at startup. */
public interface ConsumerSource {
  /** Cheap: keys and versions. A consumer is built again when its version changes. */
  List<ConsumerDefinition> list();

  ChangeEventConsumer build(ConsumerDefinition definition);
}
