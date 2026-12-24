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
  },
  ANSWERS_CUT_SHORT(
      Severity.WARNING,
      "Many lineage answers are incomplete because they reach a limit. lineage_walk_truncated_total"
          + " says which; raise it if the server has memory to spare.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.areAnswersCutShort();
    }
  },
  CACHE_MISSED_A_CHANGE(
      Severity.WARNING,
      "The lineage cache kept an entry that had changed. It was cleared. Report it with the server"
          + " log, and set lineage.cachePercent to 0 if it happens again.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.cacheWasWrong();
    }

    @Override
    Severity severityIn(final LineageHealth health) {
      return health.cacheWasWrongTwice() ? Severity.CRITICAL : Severity.WARNING;
    }
  },
  CACHE_TOO_SMALL(
      Severity.WARNING,
      "The lineage cache is full and misses most lookups. Raise lineage.cachePercent if the server"
          + " has memory to spare.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.isCacheTooSmall();
    }
  },
  EDGES_REJECTED(
      Severity.WARNING,
      "A source has many of its lineage edges refused. The reasons are in the response and in the"
          + " connector's run.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.areEdgesRejected();
    }
  },
  LARGE_REMOVAL(
      Severity.WARNING,
      "In the last hour a source removed more lineage than it reported. Check whether its connector"
          + " lost access to what it reads.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.isLineageVanishing();
    }
  },
  COPIES_FAILING(
      Severity.CRITICAL,
      "Lineage is stored but its copies to search keep failing. Check that the search engine"
          + " can be reached.") {
    @Override
    boolean isRaised(final LineageHealth health) {
      return health.doCopiesKeepFailing();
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

  Severity severityIn(final LineageHealth health) {
    return severity;
  }

  int levelIn(final LineageHealth health) {
    return isRaised(health) ? severityIn(health).level() : 0;
  }

  public String nextStep() {
    return nextStep;
  }
}
