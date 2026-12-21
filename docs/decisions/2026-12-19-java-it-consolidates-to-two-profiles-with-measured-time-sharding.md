# Java integration tests consolidate to two profiles with measured-time sharding

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial); v2 2026-12-19 (rebalanced from 12 to 13 shards/profile: 6 parallel + 4 isolated using run 50542138443 timings)
- **Deciders:** Platform
- **Guard:** `.github/scripts/tests/test_select_java_it_shard.py`,
  `.github/scripts/tests/test_ci_speed_java_and_cache.py`,
  `.github/scripts/tests/test_ci_speed_nightly.py`, and
  `.github/scripts/tests/test_ci_speed_status_gates.py`
- **Related:** ADR:2026-12-10-java-integration-lanes-are-out-of-the-merge-queue-until-they-fit-their-limit,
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
  - `isolated-1`..`isolated-4`: all `@Isolated`, `Resources.GLOBAL`, `globalStateTests`,
    and `retryQueueTests` classes executed serially via `-DintegrationTests.lane=isolated`.
  - `rdf-1`..`rdf-2`: RDF classes with `enableRdf=true` (Fuseki), balancing `@Isolated` RDF
    classes before concurrent ones.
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
