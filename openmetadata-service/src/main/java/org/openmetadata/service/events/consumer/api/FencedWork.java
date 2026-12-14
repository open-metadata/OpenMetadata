package org.openmetadata.service.events.consumer.api;

/** Work done inside a transaction fenced by a turn's token. */
@FunctionalInterface
public interface FencedWork<T> {
  T run(TurnTransaction tx) throws Exception;
}
