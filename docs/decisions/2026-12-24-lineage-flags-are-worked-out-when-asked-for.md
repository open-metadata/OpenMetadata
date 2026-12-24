# Lineage flags are worked out when somebody asks

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `LineageHealthTest`
- **Related:** ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row

## Context

Lineage had no metrics of its own, so slow or failing lineage was first heard of from users.

## Decision

- `LineageRequestFilter` times every request to the lineage endpoints, and `LineageMetrics` is the
  only class that knows the names of the metrics. Labels come from short fixed lists.
- A flag is one constant of `LineageFlag`: its rule, its severity and what to check first. The Health
  page shows raised flags, and `lineage_flag_level` is 0, 1 for a warning or 2 for critical, so one
  alert rule covers flags added later.
- **Nothing runs on a timer.** Counts are kept for each of the last minutes, at most an hour, and the rules are
  applied when the page is opened or the metrics are read. They describe the server that answers.
- The starting limits are settings under `lineage`: more than 1% of requests failing over 5 minutes
  is critical; more than 5% of reads over 500 ms, or of writes over 2 s, in 10 minutes is a warning
  (the 95th percentile is over a limit exactly when more than 5% of requests are). Fewer than 20
  requests flag nothing. They are starting values, to be set once from real measurements.
- Reading from the tables adds six flags: over 5% of walks cut short in 30 minutes; the cache kept an
  entry that had changed, critical if twice in a day; the cache is full and misses over half of its
  lookups in an hour; a source has over 10% of its edges refused in an hour; a source removed at
  least 100 edges in an hour and more than it reported; copies to search still fail after 5 minutes.
- `check-lineage` has no flag. It is run by hand, prints what differs and exits with 1.
- An impact answer slower than `lineage.slowReadMillis` leaves a line in the log with its assets and
  the time of each step. An asset's name never becomes a label.
- **`monitoring/lineage-dashboard.json` and `monitoring/lineage-alerts.yml` ship with the server.** Two
  alert rules on `lineage_flag_level` cover every flag.
- **Metrics do not count what is stored.** The number of edges by source would read the whole edge
  table each time the metrics are read. The migration runs in the command line tool, which nothing
  scrapes, and reports its counts in its output.
- A batch is judged by its time per edge. A bulk load would otherwise always look slow.
- A request the caller got wrong (4xx) is not a failure. A raised flag never fails the liveness
  check, because restarting a server does not repair a database.

## Consequences

A quiet server flags nothing, even when its few requests fail. An export counts as the time to accept
it, not to write the file. Lineage read by an AI agent through MCP is not measured yet.
