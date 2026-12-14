package org.openmetadata.service.events.consumer.api;

/** Lets code on this server ask for an early scan or an early turn. */
public interface ConsumerSignals {
  /** Called on this server after a change_event insert commits. */
  void eventsWritten();

  /**
   * Queues that consumer on this server now, if this server can build it and it is idle, even
   * before its interval has passed. A wake does not cross servers: the next scan of any server
   * finds the same work.
   */
  void wake(ConsumerKey key);
}
