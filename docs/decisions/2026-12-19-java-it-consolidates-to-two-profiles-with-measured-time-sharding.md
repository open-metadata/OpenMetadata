# Java integration tests consolidate to two profiles with measured-time sharding

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial); v2 2026-12-19 (rebalanced from 12 to 13 shards/profile: 6 parallel + 4 isolated using run 50542138443 timings); v3 2026-12-20 (classes join the isolated and rdf pools by their `TestTags` tag); v4 2026-12-20 (shard counts and timings follow ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings); v5 2026-12-21 (no time budget; a class that runs alone is tagged `SERIAL`)
- **Deciders:** Platform
- **Guard:** `.github/scripts/tests/test_select_java_it_shard.py`,
  `.github/scripts/tests/test_ci_speed_java_and_cache.py`,
  `.github/scripts/tests/test_ci_speed_nightly.py`, and
  `.github/scripts/tests/test_ci_speed_status_gates.py`
- **Related:** ADR:2026-12-10-java-integration-lanes-are-out-of-the-merge-queue-until-they-fit-their-limit,
  ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane,
  ADR:2026-12-03-integration-test-lanes-run-offline-from-a-verified-bundle

## Context
Running Java integration tests across three CI profiles (`mysql-elasticsearch`,
`postgres-opensearch`, and `postgres-elasticsearch-redis` / `cache-tests`) duplicated
every test three times while leaving all ~605 concurrent classes and ~119 `@Isolated`
classes inside one unsharded `parallel` runner per profile. Every `parallel` lane hit
its 65-minute timeout on nightly runs, `global-state` took 35–42 minutes serially, and
`rdf` took 21–22 minutes.

## Decision
- Consolidate CI from three database/search/cache profiles to two:
  - `it-mysql-elasticsearch` (`-Pmysql-elasticsearch`): MySQL + Elasticsearch + non-Redis cache + RDF.
  - `it-postgres-opensearch-redis` (`-Ppostgres-os-redis`): PostgreSQL + OpenSearch + Redis cache + RDF.
- Remove the redundant `it-postgres-elasticsearch-redis` job and `java-it-redis` workload
  output so every CI Java IT run covers MySQL, PostgreSQL, Elasticsearch, OpenSearch,
  in-memory cache, Redis cache, and RDF across two profiles instead of three.
- Partition all runnable IT classes per profile into 13 measured-time shards using
  `.github/scripts/select_java_it_shard.py` and `.github/java-tests/it-timings.json`:
  - `parallel-1`..`parallel-6`: concurrent classes only (zero `@Isolated` or `Resources.GLOBAL` tail).
  - `isolated-1`..`isolated-4`: classes tagged `@Tag(TestTags.SERIAL)`, plus any that still
    carry `@Isolated`, `Resources.GLOBAL`, a `globalStateTests` entry or a `retryQueueTests`
    entry, executed serially via `-DintegrationTests.lane=isolated`.
  - `rdf-1`..`rdf-2`: classes tagged `@Tag(TestTags.RDF)` (the `rdfTests` list is gone) with
    `enableRdf=true` (Fuseki), balancing `@Isolated` RDF classes before concurrent ones.
  - Classes tagged `SCALE`, `BENCHMARK` or `LOAD` are in no shard, and `SEARCH_CLUSTER` classes
    stay in the nightly `search-it` suite unless they are also `SERIAL`.
  - `multi-node`: `@Tag("multi-node")` classes in their own dedicated JVM fork.
- Lower the per-shard step timeout from 65 minutes (90-minute job timeout) to 40 minutes
  (50-minute job timeout), targeting under 20 minutes wall-clock per shard.
- Each shard's `-Dit.test` argument must stay below 64 KiB (half of Linux `MAX_ARG_STRLEN`);
  shard generation fails closed otherwise, and the shard count is raised before this cap.
- Keep all legacy Maven lane properties and profiles (`parallel`, `global-state`,
  `multi-node`, `retry-queue`, `rdf`, `cache-tests`) intact in
  `openmetadata-integration-tests/pom.xml` for local development and `plan_local_java_tests.py`.

## Consequences
- Every runnable IT class is dynamically discovered and checked for partition completeness
  (100% coverage, zero duplicates, non-empty shards, argv length under 64 KiB) in
  `validate_ci_rules.sh`, so newly added tests or newly unlocked `@Isolated` classes are
  automatically routed to the right shard without manual workflow edits.
- Total CI compute drops by ~21% while cutting worst-case lane wall-clock from 67+ minutes
  (timing out) to ~16–18 minutes per shard and expanding Redis coverage to RDF tests.

## Amendment
v4 2026-12-20: the fixed shard counts, the single shared timings table and the shard names above
are replaced by ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings:
shard counts follow measured load within the run's runner cap, with no time budget,
per-profile timings are refreshed every night, and lanes are always numbered (`multi-node-1`).
The two profiles, the pools and the 64 KiB limit stand.

v5 2026-12-21: a class that runs alone carries `@Tag(TestLane.SERIAL)` instead of `@Isolated`
and runs in the `serial-N` shards; an RDF class that runs alone carries both tags and runs first
in its `rdf` shard. No IT class carries `@Isolated` any more, though the planner still sends one
that does, or that locks `Resources.GLOBAL`, to a serial shard.
