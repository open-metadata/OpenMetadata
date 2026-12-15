---
description: Rules every IT follows: what an IT is, where it lives and runs, the golden rules R1 to R9 and how to meet them today on the shared server (I1 to I11)
paths: "openmetadata-integration-tests/**"
---

# Integration tests (ITs)

The rules in `java-tests.md` apply too. Cite rules by id. The R rules are the target. Some name a
test kit that does not exist yet (`@World`, `Seed`, personas, drivers); until it does, about 600 IT
classes run at the same time on one shared server, and the I rules say how to meet each R rule
today. An I rule marked interim ends when its R rule can be met. Where each lane and workflow
runs: ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane.

## What an IT is (every new IT)

An IT drives the product through its public API and checks the result through the API. When the
stored data itself is the subject, it may read the database or the search engine, only for ids it
created; it reads rows through `TestSuiteBootstrap.getJdbi()`, never `Entity.getJdbi`. A test that
does any of the following is not an IT (a store test is the one exception, below); do not write it
as one:

- it calls `Entity.set...`, `Entity.getEntityRepository`, `Entity.getCollectionDAO`,
  `Entity.getJdbi`, or any repository or DAO;
- it replaces a process-wide object: the secrets manager, an AI provider, the search repository,
  the SQL logger;
- it runs migration code, or drives a scheduler, a consumer or a Quartz job directly;
- it needs neither a database nor a server (it is a unit test).

Interim: until the kit can seed old rows and run a migration, a new migration IT may run migration
code and lives in `platform.migration` (I9). A migration IT on its own scratch database runs
concurrently; it is serial (I5) only when it migrates the server's schema.

## Store tests

A store test is an IT whose subject is one adapter: a JDBI store or DAO. It runs the adapter on a
private schema cloned from the migrated server schema, with only the tables it needs (MySQL
`CREATE TABLE ... LIKE`, PostgreSQL `CREATE TABLE ... (LIKE ... INCLUDING ALL)`), through its own
`Jdbi`. It never uses `Entity.getJdbi` or the server's tables, owns all its data, and runs
concurrently. Where an in-memory fake of the adapter exists, the store test runs the fake's contract
suite against the real adapter, so the fake cannot drift. The clone copies columns, keys and
indexes, not foreign keys, seeded rows, views or functions: a store that depends on one of those
recreates it in its schema. This is how new SQL runs on both databases
(`REVIEW.md`). (Sources: Fowler, "IntegrationTest", narrow integration tests; Fowler,
"ContractTest".)

## Rules: the target (R) and how to meet it today (I)

R3, R5 and R6 are quoted in full; each I rule names the R rule it serves. R2 is the list above;
R9 is U5 and E7 in `java-tests.md`.

- R3. Own your data. Everything a test changes, it created, inside its TestNamespace, with the Seed
  builders. Never change or delete what you did not create. Personas are read-only.
  - I1 (R3 today). Create everything you change under your `TestNamespace` (`ns.prefix(...)`).
    Seeded workflow definitions, roles, policies, teams (Organization), the admin user, bots,
    settings and app configs are read-only. If a test needs a changed copy, it creates its own
    (its own workflow definition, policy, role, alert). Track every alert and workflow you deploy
    (`ns.trackRoot`) so it is hard-deleted after the test: while it exists it is a scheduled
    consumer that reads every event of its entity types, whoever wrote them. Give it the narrowest
    source, never `all` unless `all` is the subject; a name filter stops it sending, not reading.
- I2 (R4). Scope every assertion. Filter every list, search, count, event and SQL check to your own
  names or ids. Never assert on totals, `paging.total`, global counters, cache stats, "no other
  events", or the size of an unfiltered list. Workflows and alerts you deploy carry a filter on
  your own FQNs (`filterScopedTo`, `filterByFqn`). Wait for your own alert's tick
  (`QuietAlert.awaitScheduledTickIsOver`), not for a quiet global stream (`QuietAlert.settle`).
  An SQL counter keeps only the statements of your own requests (request URI path or bound ids).
- R5. World-wide state is set per class. Settings, seeded defaults (workflow definitions, roles,
  policies, templates), security config, providers (secrets, AI, search), feature flags, the
  starting schema and infrastructure faults are declared in the class's @World. A test method
  changes world-wide state at run time only in a world declared sequential.
  - I5 (close to R5; interim, R5 and R6 are the target). Serial work is the exception, and it says
    why. A class is serial only if what it tests is server-wide: security config (SSO, auth); a
    fault in shared infrastructure (pausing the database, Redis or search); a migration over a
    whole table; a full reindex; scheduler control (Quartz standby, stopping a worker); exact
    counts over the shared change-event stream; a server setting; or a seeded default. Such a
    class carries `@Tag(TestTags.SERIAL)` and runs in the `global-state` lane, one class at a
    time; its Javadoc names the shared state it touches and why it cannot be scoped; the PR body
    says why. Move only the method that needs it into a small serial class. The serial lane has
    no RDF store: an RDF class that needs the server to itself keeps `@Isolated` in the `rdf`
    lane, with the same Javadoc reason.
- R6. No locks, no order. No @Isolated, @ResourceLock, @Execution(SAME_THREAD), @Order or
  @TestMethodOrder. Every class runs concurrently with every other. Methods run concurrently,
  except in a world declared sequential (R5). Static fields are static final and hold immutable
  values.
  - I3 (close to R6). Do not add `@Isolated`, a GLOBAL `@ResourceLock`, `@Tag(TestTags.SERIAL)` or
    `@Execution(SAME_THREAD)` to hide shared state. A GLOBAL lock on one method makes the whole
    class run alone.
  - I4 (close to R6; interim, R6 is the target). A resource a few known classes share takes a
    named lock: a constant in `SharedResourceLocks`, declared on every class that writes the
    resource (READ_WRITE) and every class that reads it (READ). A lock protects only the classes
    that declare it.
- I6 (U5 in `java-tests.md`). No test hooks in production code: no static setter, `*ForTest`
  method or singleton so a test can swap something. Each one forces another serial class.
- I7 (close to R7). Wait on your own data, and name the wait. Use Awaitility on a condition about
  entities you created, with an alias that names it and its id, `atMost` from a named constant of
  the class, and an explicit `pollInterval`. No `Thread.sleep`. A fixed `during(...)` window only
  proves that something does not happen, and its alias says what must not happen; when a later
  event of your own marks the end (your alert's tick, I2), wait for that instead. (Source: CI
  failures of RdfResourceIT and DomainIsolationIT that said only "lambda expression ... null within
  10 seconds", naming neither the entity nor the condition.)
- I8 (local addition, no R rule). Restoring in `finally` does not make a server-wide change safe:
  other classes ran while it was changed.
- I9 (R8). One home, one subject per class. To place a new IT, open
  `.github/java-tests/impact-map.json`, find the area that owns the code under test (its `sources`),
  and use that area's `itPackage`, which sits inside `org.openmetadata.it.<context>[.<area>]`.
  Migration ITs go in `platform.migration` for now. Never add a file under
  `org.openmetadata.it.tests` or `org.openmetadata.service..` in this module, except the U3
  interim exception (a split-out of a legacy class stays in its package).
- I10 (R1). Right kind, chosen by class. An IT drives the product through the API and runs in the
  merge queue. A test that needs no server is a unit test next to the code. A measurement is a
  benchmark (`TestTags.BENCHMARK`, `SCALE` or `LOAD` until `openmetadata-benchmarks` exists): it
  never gates a merge, and runs on demand or on a schedule. Lane and kind tags go on the class, from `TestTags`,
  never on a method. An IT never leaves the merge queue because it is slow: make it cheaper (E10).
- I11 (R3, R6). Shared setup is read-only. `@BeforeAll` builds only data that every method reads and
  no method changes. Methods run concurrently, so anything a test changes it creates in the test or
  in `@BeforeEach`. (Source: QuartzTablePurgeMigrationIT and OrganizationPolicyClaimSqlMigrationIT
  run their methods one at a time because each changes the scratch database the class shares;
  SampleDataStorageMigrationIT left the serial lane once each test copied its tables in
  `@BeforeEach`.)
