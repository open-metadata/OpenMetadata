package org.openmetadata.service.events.consumer.bootstrap;

import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.OpenMetadataApplicationConfig;

/**
 * What a server hands the consumers another distribution adds, when it builds them: its database
 * and its configuration. {@code ServiceLoader} builds those classes with no arguments, so this is
 * how they get the server's parts without reaching for a static.
 */
public record ServerContext(Jdbi jdbi, OpenMetadataApplicationConfig config) {}
