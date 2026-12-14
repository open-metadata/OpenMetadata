package org.openmetadata.service.events.consumer.api;

/**
 * One commit's transaction, fenced by the turn's token. Only data access objects attached through
 * it join the transaction; any other runs on a connection of its own.
 */
public interface TurnTransaction {
  /** A data access object bound to this transaction; {@code daoType} is a SQL-object interface. */
  <D> D attach(Class<D> daoType);
}
