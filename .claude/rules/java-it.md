---
description: Rules every IT follows: the golden rules R1 to R9, their exceptions R2a to R2c, and how to meet them today on the shared server (I1 to I12, I21 to I23). The one place these rules are stated
paths: "openmetadata-integration-tests/**"
---

# Integration tests (ITs)

The one place these rules are stated; `java-tests.md` applies too. The R rules are the target;
until the kit exists, the I rules say how to meet them on the shared server. Kit, lanes, triage:
`openmetadata-integration-tests/IT_PLAYBOOK.md`. Why: ADR:2026-12-18-its-follow-the-golden-rules.

## Golden rules

- R1. **Lowest level.** Test a behaviour at the lowest level that can see it: a unit test if it
  needs neither a database, a search engine nor a running server; otherwise an IT.
- R2. **The API is the only door.** An IT acts and asserts through the kit's `ApiClient`. When the
  stored form is the subject, it may read the database or search through the kit's read-only
  `SqlReader` and `SearchReader`, scoped to its own ids. It never imports, calls or replaces
  anything in `org.openmetadata.service..` (no `Entity`, repositories, DAOs, `Jdbi` or static
  setters).
- R3. **Own your data.** Everything a test changes, it created, inside its `TestNamespace`, with the
  `Seed` builders. It never changes or deletes what it did not create. Personas are read-only.
- R4. **Scope every assertion.** Assert only on entities the test created: filter every list, search
  or count in an assertion to the test's namespace or to its ids. Never on global totals, global
  counters, "every event" or the size of an unfiltered list.
- R5. **World-wide state is set per class.** Settings, seeded defaults (workflow definitions, roles,
  policies, templates), security config, providers (secrets, AI, search), feature flags, the
  starting schema and infrastructure faults are declared in the class's `@World`, and the world is
  created with them. A test method changes world-wide state at run time (a setting, a system entity,
  an operation on all data such as reindex) only in a world declared `sequential`.
- R6. **No locks, no order.** No `@Isolated`, `@ResourceLock`, `@Execution(SAME_THREAD)`, `@Order`
  or `@TestMethodOrder`. Every class runs concurrently with every other. Methods run concurrently,
  except in a world declared `sequential` (R5). Static fields are `static final` and hold immutable
  values.
- R7. **No sleeping, no private polling.** Async work runs through kit drivers (`alerts().runOnce`,
  `workflows().runPending`, `apps().runOnce`, `search().awaitIndexed`) or through `Waits.until` on a
  condition about your own data.
- R8. **One home.** One subject per class, in its domain package from the catalog, and every domain
  has an owner. Behaviour every entity shares is tested once by the per-type conformance check
  (3.4), never inherited: no class extends `BaseEntityIT`.
- R9. **Fix the product, not the test.** If a behaviour cannot be tested under R1 to R8, add a
  product seam (3.6), never a test hook (U5). A flaky IT is quarantined in `java-quarantine.json`
  with an owner, an issue and an expiry of at most 30 days; it is never slept around or retried.
- R2a. **A row no API can produce.** When the subject is data no API can write (a row in a legacy
  shape, an old or corrupt payload), the test inserts that row with plain SQL through
  `TestSuiteBootstrap.getJdbi()`, for ids it owns, before the server has served it (the server
  caches entities), with one comment saying why no API can produce it; everything else goes through
  the API (E13). Interim, until `Seed` can: to change a row the API created, write it through
  `getJdbi()` and evict it with `ServerCaches.evict`, the only in-process call R2a allows, naming
  the interim in the comment.
- R2b. **Store tests.** A store test is an IT whose subject is one adapter: a JDBI store or DAO. It
  runs the adapter through its own `Jdbi` on a private schema cloned from the migrated one, owns all
  its data, runs concurrently, and runs the contract suite of the adapter's fake when one exists.
  SQL behaviour itself (paging, locking, two writers racing) is a store test.
- R2c. **What a request costs.** When the subject is the cost of a request (the SQL statements it
  runs), the test counts only the statements of its own requests, through the kit's
  `QueryCounter`. Before it counts, it may evict its own entities from the server's caches, so
  the count does not depend on what an earlier request left there. It asserts that the count does
  not grow with the data (one item and forty cost the same), and changes nothing else in the
  server. Interim, until the kit has it: `SqlQueryCounter.forRequests(fragment)` and
  `ServerCaches.evict`, for the test's own ids, are the in-process calls R2c allows.

## Meeting them today

- I1. (R3 today) Create everything you change under your `TestNamespace` (`ns.prefix(...)`). Seeded
  defaults, teams, the admin user, bots, settings and app configs are read-only: make your own copy.
  Track every alert and workflow you deploy (`ns.trackRoot`), with the narrowest source.
- I2. (R4) Alerts and workflows you deploy filter on your own FQNs (`filterScopedTo`,
  `filterByFqn`); wait for your own alert's tick (`QuietAlert.awaitScheduledTickIsOver`), never a
  quiet global stream; an SQL counter keeps only your own requests' statements.
- I3. (R6) Do not add `@Isolated`, a GLOBAL `@ResourceLock`, `@Tag(TestLane.SERIAL)` or
  `@Execution(SAME_THREAD)` to hide shared state. The guardrail
  (ADR:2026-12-20-java-test-guardrails-freeze-legacy-debt) fails a new `@Isolated`,
  `@Execution(SAME_THREAD)` or lock outside `SharedResourceLocks`.
- I4. (R6, interim) A resource a few known classes share takes a named lock: a constant in
  `SharedResourceLocks`, declared READ_WRITE on every class that writes it and READ on every reader.
  The constants are a closed list: a new one fails both guardrail checks until its name is added
  to the baseline, which its code owners review.
- I5. (R5, interim) A class is serial only if its subject is server-wide (security config, an
  infrastructure fault, a whole-table migration, a full reindex, scheduler control, exact counts on
  the shared event stream, a server setting, a seeded default). It carries `@Tag(TestLane.SERIAL)`;
  its Javadoc and PR body name the shared state and why it cannot be scoped; only the method that
  needs it moves to a small serial class. An RDF class also keeps `@Tag(TestLane.RDF)`: its `rdf`
  shard runs it one class at a time, with RDF on, before the other RDF classes. A class calling
  `/v1/rdf/sparql/agent` must.
- I6. (R9) No test hooks in production code: no static setter, `*ForTest` method or singleton so a
  test can swap something (U5).
- I7. (R7, interim) Awaitility on a condition about your own entities, with an alias naming it and
  its id, `atMost` from a named class constant and an explicit `pollInterval`; a `during(...)`
  window only proves absence, and its alias says what must not happen.
- I8. (R5) A restore in `finally` cannot make a server-wide change safe: other classes ran meanwhile.
- I9. (R8) A new IT goes in the `itPackage` of the area in `.github/java-tests/impact-map.json` that
  owns the code under test; migration ITs go in `platform.migration` for now (U3).
- I10. (R1) Lane and kind tags go on the class, from `TestLane`, never on a method. A measurement
  carries `TestLane.BENCHMARK`, `SCALE` or `LOAD` and never gates. Interim: `search-it`
  (`TestLane.SEARCH_CLUSTER`) runs nightly; a migration IT may run migration code on its own scratch
  database, serial only when it migrates the server's schema.
- I11. (R3, R6) `@BeforeAll` builds only data that every method reads and no method changes;
  anything a test changes, it creates in the test or in `@BeforeEach`.
- I12. (R2, interim) An IT reads stored rows through `TestSuiteBootstrap.getJdbi()`, only for ids it
  created. It is not an IT if it calls `Entity.set...`, `Entity.getEntityRepository`,
  `Entity.getCollectionDAO`, `Entity.getJdbi` or any repository or DAO; replaces a process-wide
  object (secrets manager, AI provider, search repository, SQL logger); runs migration code or
  drives a scheduler, consumer or Quartz job directly; or needs neither database nor server. R2a,
  R2b, R2c and the I10 migration interim are the only exceptions. Until the kit has its own,
  `Entity`'s constants (`Entity.TABLE`) are allowed. The guardrail's `no_service_internals` rule
  fails any other reference to the server, by import or full name, or call on `Entity`, in a
  class the baseline does not list.
- I21. (E3, R8, interim) Until the conformance check exists (3.4), the behaviour every entity shares
  lives in `BaseEntityIT`, and no class copies it.
- I22. (E10, interim) Until the test cost report exists, the test plan states for each IT how much
  data it creates and roughly how long it runs; an IT that creates more than about 50 entities, or
  runs longer than 30 s, says why smaller data cannot show the behaviour.
- I23. (R8) A class over 300 s (the plan warns) is usually badly designed: first remove sleeps,
  locks, oversized data and fixtures each test rebuilds (I3, I7, I11, I22). Only if it stays slow,
  split it by topic, never by time, each new class named after its topic.
