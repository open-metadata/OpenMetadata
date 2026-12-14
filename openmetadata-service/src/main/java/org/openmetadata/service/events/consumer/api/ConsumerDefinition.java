package org.openmetadata.service.events.consumer.api;

/** One consumer a source can build, and the version of its definition. */
public record ConsumerDefinition(ConsumerKey key, String version, Priority priority) {}
