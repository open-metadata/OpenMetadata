# IT playbook

How to work on integration tests: the kit, where an IT runs and how a legacy IT is triaged and
rebuilt. It copies RFC "Rebuilding the backend test suite from the roots" sections 3.7, 3.3 and
5.6; a number in parentheses such as (3.6) is an RFC section.

This file states no rule; it cites them by id. The rules are stated once, in two files:

- `.claude/rules/java-tests.md`: every test (E1 to E13), unit tests and the whole suite (U1 to U5),
  and how they apply here (I13 to I20).
- `.claude/rules/java-it.md`: ITs (R1 to R9, R2a to R2c) and how to meet them on today's shared
  server (I1 to I12, I21 to I23).

Why each rule exists, its source, the check that will enforce it and where this repository differs
from the RFC: ADR:2026-12-18-its-follow-the-golden-rules. The `test-plan` skill holds the steps.

## 1. The kit

Not built yet. Until it is, the I rules in `.claude/rules/java-it.md` say how to meet each golden
rule on the shared server.

The kit is one module, `openmetadata-test-kit`, package `org.openmetadata.it.kit`. Every IT uses it, and Collate consumes it as a jar. A test declares what it needs; the kit owns the lifecycle and the cleanup. An agent uses only what the kit exports; the names below may change while Foundation builds it, and the repository playbook (4.4) carries the final ones.

| Piece | What it does | Serves |
| --- | --- | --- |
| `@OmIT` | The JUnit extension on every IT class: creates the class's world, injects the pieces below, gives each method a `TestNamespace`, and closes the world when the class ends | R3, R6 |
| `@World(MyWorld.class)` | Declares the class's world (3.3): settings, seeded defaults, providers, flags, `startingSchema`, `nodes`, `ownInfrastructure`, `sequential`. Without it, the class gets the default world | R5 |
| `TestNamespace` | Unique names per method; registers what the test creates for cleanup | R3 |
| `ApiClient` | The only door, one per persona. Sends `X-OM-Test-Id`; refuses writes to persona ids, to ids outside the namespace, and world-wide writes in a world that is not sequential | R2, R3, R5 |
| `Seed` | Builders that create entities from the product's `Create*` requests through the API, with missing parents created in the namespace | R3 |
| Personas | Admin, data steward, data consumer, bot. Read-only | R3 |
| `SqlReader`, `SearchReader` | Read-only queries, scoped to the test's own ids | R2 |
| `SqlWriter`, `migrate()` | Seed rows and run migrations; only in a world with a starting schema | P4, P8 |
| Drivers: `alerts()`, `workflows()`, `apps()`, `search()` | Run async work on demand through T1 and return when it is done | R7 |
| `Waits.until` | The only wait: a condition about the test's own data; on failure it reports what it last saw | R7 |
| `queryBudget()`, `capturingSql()`, `failingStatements()` | Read or fault the SQL of the test's own requests through T2 | P2, P6, P7 |
| Fakes | Secrets, AI and embeddings, email, object storage, identity providers, a webhook receiver, a fixed clock (3.5) | U1 |
| `RuntimeFactory`, `EntityFixtureProvider` | Extension points for Collate (section 11) | D8 |

## 2. Where an IT runs

The target is one world per class. Today about 600 classes share one server, and a class-level
`TestLane` constant picks its lane: ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane.

Every IT class gets its own **world**: its own OpenMetadata runtime, its own database cloned from a migrated template, and its own search index prefix. The kit creates the world in the test process, in seconds, when the class starts, and closes it when the class ends (the north star, 5.2). Classes never share state, so every class runs at the same time as every other and no class ever waits for a lock.

A class declares the world it needs. Everything else in it is the same.

| World | Declared by | Gets | Use for |
| --- | --- | --- | --- |
| **Default world** | nothing | the default settings and providers, on the current schema | every IT that needs no special state |
| **Configured world** | `@World(MyWorld.class)` on the class | the settings, seeded defaults, providers and feature flags that `MyWorld` declares, set when the world is created | settings, seeded defaults, providers, security config, feature flags |
| **Starting schema** | `MyWorld` declares `startingSchema = "2.1.1"` | a database migrated only to that version; the test seeds rows with the kit's `SqlWriter`, then calls `migrate()` | migration tests |
| **Several nodes** | `MyWorld` declares `nodes = 2` | two runtimes on the same database | multi-node tests |
| **Own infrastructure** | `MyWorld` declares `ownInfrastructure = true` | its own database and Redis containers, which the test may pause or stop | outage and recovery tests |
| **Sequential** | `MyWorld` declares `sequential = true` | the class's methods run one after another, inside its world; no other class is affected | a test method that changes world-wide state at run time (R5) |

Methods inside one world run concurrently, so each method still creates its own data (R3) and scopes its assertions (R4).

Two examples, written with the kit (3.7):

```java
package org.openmetadata.it.lineage;

@OmIT
class LineageEdgeIT {
  @Inject ApiClient api;
  @Inject Seed seed;

  @Test
  void anEdgeIsVisibleFromBothEnds(TestNamespace ns) {
    Table from = seed.table(ns).create();
    Table to = seed.table(ns).create();

    api.lineage().addEdge(from, to);

    assertThat(api.lineage().downstreamOf(from)).containsExactly(ref(to));
    assertThat(api.lineage().upstreamOf(to)).containsExactly(ref(from));
  }
}
```

```java
package org.openmetadata.it.search;

@OmIT
@World(TitleBoostedRanking.class)
class SearchSettingsRankingIT {
  // its world starts with the boosted search settings; no other class sees them
}
```

**Async work.** An IT that needs an async step calls a kit driver (`alerts().runOnce(...)`, `workflows().runPending(...)`, `apps().runOnce(...)`), backed by the test-support endpoints in 3.6, and the call returns when the step is done. Search documents for single-entity writes are already written synchronously with `refresh=true` (`SearchIndexHandler.isAsync()` returns false), so most of today's search polling waits for nothing.

## 3. The triage playbook

The deep analysis we skip at the start happens here, and it is the same for a person and for an agent. The triage covers the vertical's legacy ITs and its unit tests. It produces one ledger row per legacy IT class and one document with the same headings every time:

1. **Scope.** Areas, the production paths the catalog lists, and the legacy classes the vertical owns (5.1).
2. **Ledger rows.** One per legacy class, from the steps below.
3. **Kit and seam needs.** Builders, fakes, drivers and seams (3.6) the vertical needs that do not exist yet.
4. **Baselines.** Legacy IT time, failed and flaky runs, coverage of the vertical's production paths by the legacy suite (lines and branches), and the vertical's test shape: unit and IT test methods and minutes, measured again at the retro.
5. **Plan.** Slices, list of PRs, risks.

### When a legacy IT is rebuilt

Every class under `org.openmetadata.it.tests..`, and every `*IT` under `org.openmetadata.service..` in a test module, is legacy. It is rebuilt when its vertical is migrated, or earlier if it blocks the gate. A class that already follows the golden rules (pattern P0) is moved, not rewritten.

### Triage, step by step

1. List the class's methods, including inherited ones.
2. For each method, write one sentence: the behaviour it asserts. Entities created only as setup do not count.
3. Match the signals in the pattern table against the class and its helpers, then read the method to confirm. A method can match several patterns; apply all of them.
4. Judge each behaviour against the rules in 4.5 before choosing a target. A behaviour that another test already proves, a test of trivial or generated code, a copy of another test with new input, or a test whose only assertion is a mock call is dropped or merged. The ledger records the rule it fails (for example "E3") as the reason. Dropping is a normal outcome of triage, not a loss.
5. Choose the target with the table below. The first row that fits wins.
6. Write the new tests in `org.openmetadata.it.<domain>`, or the unit test next to its class, following 4.1, 4.2 and 4.5.
7. Run the new tests and the vertical's other tests locally until they pass and parity (5.7) holds. Then, in the same PR, delete the legacy class and update its ledger row and the frozen counts.

| Order | When | Target |
| --- | --- | --- |
| 1 | A duplicate of another test, or it only checks a mock | drop, with the reason |
| 2 | Needs neither a database nor a server | unit test |
| 3 | The behaviour is observable through the API | IT in the default world |
| 4 | Needs different settings, seeded defaults, another provider, several nodes or an infrastructure fault | IT whose `@World` declares it (3.3) |
| 5 | Checks a migration | IT with a starting schema |
| 6 | Needs a seam that does not exist yet | blocked: record the seam in the ledger, leave the legacy class frozen and running, go on with the rest |

### The patterns

Each pattern says what a legacy IT is today, how to recognise it, what it really is, and how it is rebuilt. Counts are classes on `main` found by the signal, so they are approximate, and a class can match several patterns.

| ID | What it is today | Signal | What it really is | Target | How it is rebuilt |
| --- | --- | --- | --- | --- | --- |
| P0 | A clean API IT (about 357) | none of the signals below | an IT | IT, default world | Move to `it.<domain>`; replace `SharedEntities` with `Seed`; scope assertions (R4); replace waits with drivers (R7). |
| P1 | No server and no database, for example `OAuth2TokenManagerIT`, `K8sEnvVarSerializationIT` | no `TestNamespace`, client, `Entity`, `Jdbi` or container; confirm by reading | a unit test | unit test | Move next to the class it tests; replace local HTTP servers with the shared fakes. |
| P2 | Swaps the server's static objects to point at a scratch database, for example `PipelineStatusPaginationSqlIT` (60) | `Entity.set...` calls, `ScratchDatabase` | a SQL test through the back door | IT, default world, on both database profiles | Express the behaviour through the API (paging, filtering and cleanup are visible there). If the SQL itself is the subject (access path, statement shape), assert on the statements of your own request (T2). |
| P3 | Swaps a process-wide provider (secrets manager, AI provider, search repository), for example `SecretsManagerNullSecretIT` | `SecretsManagerFactory`, `setInstance(`, `setSearchRepository` | an IT that needs a different provider | IT whose world declares the provider | Declare the provider in the class's `@World`; drive and assert through the API. Pure mapping checks become unit tests. |
| P4 | Writes through repositories to fake "data an older server left", for example `DomainLineageRebuildIT` | `Entity.getEntityRepository`, `Entity.getCollectionDAO` or `Entity.getJdbi` used to write in setup | a migration or repair test | IT in a world with a starting schema | Seed the old rows with `SqlWriter` in that world, run the repair (migration, or an ops command through a driver), assert through the API. |
| P5 | Reads repositories to assert stored state | the same calls, in assertions | an IT that peeks | IT, default world | Assert through the API. When the stored form is the subject, read it with `SqlReader`, scoped to your ids. |
| P6 | Counts SQL statements or commits through the server's global logger, for example `OntologyImpactIT` (24) | `SqlQueryCounter`, `TransactionCounter` | a query budget test | IT, default world | Read the count of your own request (T2), the way datasource-proxy counts per thread. |
| P7 | Injects database failures through the server's SQL logger, for example `EntityBulkCreateRecoveryIT` | `SqlFailureProbe`, `setSqlLogger` | a failure-handling test | IT, default world | Arm a failure for your own request only (T2). Produce duplicates and conflicts through the API. |
| P8 | Runs migration code over the shared database, for example `ConnectionSecretsMigrationIT` (52) | imports of `org.openmetadata.service.migration`, class names with Migration or Upgrade | a migration test | IT in a world with a starting schema | `@World` declaring `startingSchema = "version before"`; seed with `SqlWriter`; `migrate()`; assert through the API and `SqlReader`. |
| P9 | Drives schedulers or consumers directly, or waits for the global change stream to settle, for example `DispatchScenariosIT` (39) | `DirectTick`, `QuietAlert`, `AbstractEventConsumer`, Quartz, `EventSubscriptionScheduler` | an async behaviour test | IT, default world | Create your own alert or workflow, filtered to your namespace; trigger it with a driver (T1); assert on your own webhook receiver or your own entities. |
| P10 | Changes server-wide settings or seeded defaults through the API, for example `LiveSearchSettingsChangeIT`, `WorkflowRedeploySignalIT` (44 locking classes use only the API) | `@Isolated` with none of P2 to P9; writes to system settings, seeded workflow definitions, shared roles or policies, security config | an IT that needs a different config, or that edits a shared default instead of creating its own | IT, default world if the product lets the test create its own object; otherwise a world that declares the change | Prefer your own object (a workflow filtered to your namespace, your own role); otherwise declare the change in the class's `@World`. |
| P11 | Asserts on global totals or on every event ("an alert counts every change event it reads, including another test's") | `getTotal()`, `/system/cache/stats`, comments about every or all | an unscoped assertion | IT, default world | Filter to your namespace and assert on your ids. If the total itself is the subject, compute the expected value from a namespace-filtered query, or declare a `sequential` world. |
| P12 | Pauses or stops the shared database or Redis, for example `CredentialDatabaseOutageIT` | container pause calls, class names with Outage or Down | an outage test | IT in a world with own infrastructure | `@World` declaring `ownInfrastructure = true`; pause your own containers. |
| P13 | Several servers in one JVM (8) | `@Tag("multi-node")` | a multi-node test | IT in a world with `nodes = 2` | Two runtimes on the world's database. |
| P14 | One method holds the global lock, so JUnit runs the whole class alone at the end, for example `TestCaseResourceIT` (412 tests) | `Resources.GLOBAL` | one global test inside a normal class | split | Move that method out and triage it alone; the rest of the class is usually P0. |
| P15 | Inherits the generic entity tests (51) | `extends BaseEntityIT` | generic behaviour run once per entity type | per-type conformance check (3.4), plus the class's own tests | Add the type's fixture to the conformance check; keep only the type-specific tests, as P0. |
| P16 | Scale and benchmark tests (13 tagged scale), and tests that create hundreds of entities | `@Tag("scale")`, Benchmark or Scale in the name, large loops | performance measurement | nightly benchmark module | Move; it gates nothing. A correctness test that used large data shrinks to the smallest data that shows the behaviour. |
| P17 | Sleeps or polls privately (21 files sleep) | `Thread.sleep`, `TimeUnit` sleeps, Awaitility outside `Waits` | a missing driver | the same target as the rest of the method | Use a driver (T1); otherwise `Waits.until` on your own data. |

The 22 `*IT` files under `org.openmetadata.service..` in the test module are legacy too. Triage them like any other class; their target is never that package.

### The vertical's unit tests

The vertical's unit tests are triaged with the same steps. A unit test that mocks statics, sets private fields by reflection or whose only assertion is a mock call (U1, E4) is rebuilt on fakes or `EntityLookup` (S11), or dropped when another test already proves its behaviour. A unit test that needs a database or a server is not a unit test: it becomes an IT. In the vertical's PR, every production member of the vertical that was widened or added only for tests is brought back to what U5 allows: a test-only member (a `*ForTest` member, a test-only constructor or setter) is removed once its tests go through the public behaviour, and a member widened to protected or public for a test goes back to private, or to package-private with `@VisibleForTesting`. Unit tests have no ledger rows; the triage document lists each unit test rebuilt or dropped, with the rule as the reason.

### The legacy ledger

`openmetadata-integration-tests/legacy-ledger.json` has one row per legacy class. A script generates the first version from the signals above; the vertical's owner confirms it during triage.

```json
{
  "class": "org.openmetadata.it.tests.PipelineStatusPaginationSqlIT",
  "vertical": "services-ingestion",
  "patterns": ["P2"],
  "target": "it-shared",
  "status": "triaged",
  "blockedBy": "T2",
  "replacedBy": ["org.openmetadata.it.pipelines.PipelineStatusPagingIT"],
  "dropped": [{"method": "...", "reason": "duplicate of ..."}]
}
```

The status moves only forward: frozen, triaged, blocked, retired. A check fails when a legacy class has no row, when a retired class still exists, or when a status goes backwards.

### Done for one class

- A class is rebuilt and retired in its vertical's PR: the PR adds the new tests, they pass locally with the vertical's other tests, and the same PR deletes the legacy class and sets its ledger row to retired.
- Every method of the legacy class is replaced by a named test or dropped with a written reason.
- Every new test meets the rules in 4.5, and every dropped test names the rule it fails.
- The new tests follow the golden rules: the build checks pass with no new baseline entry.
- The new tests pass locally.
- Line and branch coverage of the production code the legacy class exercised does not fall (5.7).
- The legacy class is deleted, its ledger row is retired, and the frozen counts went down in the same PR.
