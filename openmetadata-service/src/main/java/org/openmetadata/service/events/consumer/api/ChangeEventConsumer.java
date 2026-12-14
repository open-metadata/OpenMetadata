package org.openmetadata.service.events.consumer.api;

/**
 * A named reader of {@code change_event}: an alert, the activity feed, the audit log writer, the
 * governance workflow trigger, or a consumer another distribution adds. Implementations are final
 * classes built by their {@link ConsumerSource}; they never see the runtime that drives them.
 *
 * <p>What the runtime promises every consumer:
 *
 * <ul>
 *   <li><b>One runner.</b> At most one turn of a consumer runs at a time, across all servers.
 *   <li><b>Threads.</b> A turn runs on one worker thread, possibly a different one each turn.
 *       Per-request thread-local caches are cleared before and after every turn by the runtime.
 *   <li><b>Failure.</b> {@link LeaseLost} ends the turn; another server may already run the
 *       consumer. {@link ConsumerFailure}, or any other exception, puts only this consumer into
 *       backoff.
 *   <li><b>Poison events.</b> An event a consumer cannot handle is recorded and passed by the
 *       consumer itself. If turns keep failing or dying at the same position, the runtime sets that
 *       event aside ({@link LogConsumer#setAside}), so one event never stops a consumer for good.
 *   <li><b>Evolution.</b> New cases of the sealed types only in a scheduled break for the
 *       distributions that compile against this package; new default methods at any time.
 * </ul>
 */
public sealed interface ChangeEventConsumer permits LogConsumer, TimedConsumer {
  ConsumerKey key();

  /** System consumers may also use the reserved worker, so they never wait behind user alerts. */
  default Priority priority() {
    return Priority.STANDARD;
  }
}
