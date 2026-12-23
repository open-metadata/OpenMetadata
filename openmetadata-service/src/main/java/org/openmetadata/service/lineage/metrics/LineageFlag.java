package org.openmetadata.service.lineage.metrics;

/**
 * A problem with lineage that somebody should act on: the rule that raises it, how bad it is and
 * what to look at first. A new flag is one constant here and one test; the status page, the metric
 * and its alert follow from this list.
 */
public enum LineageFlag {
  READS_FAILING(
      Severity.CRITICAL,
      "Lineage reads are failing. Check the server log, then the search engine.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.isFailing(health.reads());
    }
  },
  READS_SLOW(
      Severity.WARNING,
      "Lineage reads are slow. Compare lineage_read_seconds by endpoint to find which.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.isSlow(health.reads());
    }
  },
  WRITES_FAILING(
      Severity.CRITICAL, "Lineage writes are failing. Check the server log, then the database.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.isFailing(health.writes());
    }
  },
  WRITES_SLOW(
      Severity.WARNING,
      "Lineage writes are slow. Check the database for lock waits, then its load.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.isSlow(health.writes());
    }
  };

  /** The value a raised flag has in {@code lineage_flag_level}; 0 means it is not raised. */
  enum Severity {
    WARNING(1),
    CRITICAL(2);

    private final int level;

    Severity(final int level) {
      this.level = level;
    }

    int level() {
      return level;
    }
  }

  private final Severity severity;
  private final String nextStep;

  LineageFlag(final Severity severity, final String nextStep) {
    this.severity = severity;
    this.nextStep = nextStep;
  }

  abstract boolean isRaised(LineageHealth health);

  int levelIn(final LineageHealth health) {
    return isRaised(health) ? severity.level() : 0;
  }

  public String nextStep() {
    return nextStep;
  }
}
