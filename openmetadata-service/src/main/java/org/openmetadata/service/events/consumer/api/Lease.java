package org.openmetadata.service.events.consumer.api;

/**
 * A turn's hold on its consumer. True while the time since the last good renewal is below the
 * lease less a margin, on this server's monotonic clock, and no renewal or commit has failed. A
 * server that was frozen past its lease cannot commit, whatever this answers.
 */
public interface Lease {
  boolean held();
}
