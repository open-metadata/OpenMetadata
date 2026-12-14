package org.openmetadata.service.events.consumer.bootstrap;

import org.openmetadata.service.events.consumer.api.ConsumerSource;

/**
 * Makes the consumer source another distribution adds when that source needs the server it runs
 * on. {@code ServiceLoader} builds it with no arguments; the runtime asks it once, when it starts,
 * for the source on this server.
 */
@FunctionalInterface
public interface ConsumerSourceFactory {
  ConsumerSource on(ServerContext server);
}
