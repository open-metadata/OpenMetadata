---
description: Rules every Java test follows: the kinds of test and where each runs, the unit test rules (U1 to U5), and when a test earns its place (E1 to E12)
paths: "**/src/test/java/**/*.java"
---

# Java tests

Cite rules by id (U1, E1, R1, I1) in test plans and reviews. The IT rules are in `java-it.md`.
Before writing any test, run the `test-plan` skill, and write only the tests the plan lists.

## Two kinds of test, and where each runs

| Kind | What it is | Where | Name |
|---|---|---|---|
| Unit | one class or a few, in memory, with fakes | `src/test` of the module that owns the code, same package | `*Test` |
| IT | the product through its public API, from the resource to the database and search | `openmetadata-integration-tests`, `org.openmetadata.it.<context>[.<area>]` (`java-it.md` I9) | `*IT` |

There is no third kind; choose with E2. "Migration", "contract" and "store" are purposes, not
kinds. A store test is an IT whose subject is one adapter (a JDBI store or DAO): `java-it.md`, "Store
tests". A fitness function (an architecture rule or a ratchet) is a unit test that checks code
structure; E1 and E3 do not apply to it, and it names the decision it guards.

- Unit tests run on every PR. The merge queue runs every IT; no test leaves it for what it costs
  (E10). One temporary exception: `search-it` (classes tagged `TestTags.SEARCH_CLUSTER`) runs in its
  nightly workflow.
- A lane is not a kind: a class-level `TestTags` constant (`SERIAL`, `RDF`, `MULTI_NODE`) picks an
  IT's lane, never a method tag (ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane).
- A benchmark, scale or load test is a measurement in its own module (`openmetadata-benchmarks`).
  It never gates; it runs on demand or on a schedule. Until that module exists it carries
  `TestTags.BENCHMARK`, `SCALE` or `LOAD` on the class, and no merge-queue lane runs it.

## Unit test rules

- U1. Real, then fake, then mock. For our own collaborators, use the real class, or a fake of a
  narrow interface we own. Wrap a third-party type behind an interface we own and fake that; the
  wrapper gets a store or adapter test. A mock is the last resort, for a third-party interface too
  costly to wrap (for example Flowable's `DelegateExecution`), and its assertions are on results,
  not calls. No `mockStatic`, `mockConstruction`, `setAccessible` or `lenient()`. Interim, until
  the interface for the static `Entity` lookups exists: `mockStatic(Entity)` may stay in a legacy
  class that does not grow, with a comment linking the issue for that interface; never in a new
  class.
- U2. No containers, no static writes, no sleeps; under 100 ms per test method on a warm JVM
  (class setup a JVM pays once is exempt). Interim: a static written through a public API, because
  the production design requires it, is reset in `@AfterEach`; the class runs its methods on one
  thread (`@Execution(SAME_THREAD)`) unless the static is per thread, and it names the production
  static and links the issue that removes it.
- U3. No new file under `org.openmetadata.it.tests`, and no test file under
  `org.openmetadata.service..` in a test module. Do not grow a legacy test file by 100 lines or
  more in one PR. Interim exception: a class or helper split out of an existing legacy class, to
  take isolation off it, stays in that class's package; it moves with its context or is rebuilt.
  A file renamed under `org.openmetadata.it.tests` moves to its context's package in the same
  change.
- U4. Every test runs. A skipped or disabled test states its reason and an issue.
- U5. Production code is never changed only for a test, with one exception: a private member may
  become package-private and carry @VisibleForTesting, so that a unit test in the same package can
  reach it. Prefer moving that logic into its own class with a public method. Never widen a member
  to protected or public for a test. Never add a constructor, setter, method, parameter, field,
  flag or branch that only tests use: no *ForTest members, no new singletons, no static setters on
  Entity, no check for a test environment. Test through the public behaviour instead (E3). The only
  other production changes made for testability are the additive test-support seams (test-profile
  endpoints under `/v1/test-support/`, SQL instrumentation per request, an interface for the static
  `Entity` lookups; for example a test-profile endpoint that wakes a consumer); any other seam
  needs a decision record first. A collaborator that production passes through a constructor or
  factory is not a test seam (a `MeterRegistry`, a `Clock`, a sleeper, a queue), as long as
  production passes it from its own wiring. Banned: overloads, default values, setters, members or
  branches only tests reach.

## A test earns its place

Each rule has a name and an instruction: the instruction is the rule. The source after it gives the
intent; use it only to decide a case the instruction does not cover.

- E1. One behaviour per test. Each test method proves exactly one behaviour. The test plan names
  that behaviour in one sentence, and the test's name states it. A test with no line in the plan is
  not added. (Source: Google, "Test behaviors, not methods.")
- E2. Lowest kind that can see it. Write a unit test unless the behaviour needs the database, the
  search engine or HTTP. For every IT, the plan says which of the three it needs. An IT does not
  repeat cases that a unit test already covers. (Source: Microsoft, "Write tests at the lowest
  possible level.")
- E3. Public behaviour only. Do not test getters and setters, generated code, third-party
  libraries, constants or private methods. Test them through the public behaviour that uses them.
  Behaviour every entity shares (create, get, patch, delete, list, paging, fields, 403) is tested
  once, by the conformance check, never per entity. (Source: Google, "Test via public APIs.")
  Interim addition, until the conformance check exists: that shared behaviour lives in
  `BaseEntityIT`, and no class copies it.
- E4. Check results, not calls. Assert on returned values, stored state or HTTP responses. A test
  whose only assertion is that a mock was called is not allowed. (Source: Google, "Test state, not
  interactions." "A real implementation should be preferred over a test double.")
- E5. Add something new; delete what it replaces. Before adding a test, search the existing tests
  for the same behaviour. Add a test only if it runs a changed line or branch that no existing test
  runs, or fails on a fault that no existing test catches; the plan names which. A new input for a
  behaviour that already has a test is a new row of that test's parameterized cases, not a new
  method. Delete, in the same PR, every test that the new one makes redundant. (Source: Fowler's
  site, "Every single test in your test suite is additional baggage and doesn't come for free.")
  A fake that stands in for an adapter runs the adapter's contract suite; that is required, not
  redundant. Self-tests of test-only example code are redundant.
- E6. One regression test per bug, at the lowest kind. A bug fix adds exactly one regression test,
  at the lowest kind that fails on main without the fix. The PR says that the test failed on main.
  (Source: Fowler's site, "If a higher-level test spots an error and there's no lower-level test
  failing, you need to write a lower-level test")
- E7. Deterministic, or quarantined. No Thread.sleep and no polling loops of your own. A test whose
  result can change without a code change is flaky: quarantine it (U4). Never retry it and never add
  waits around it. (Source: Microsoft, "Aim for test reliability.") Interim addition, until a
  quarantine list exists: no `@RetryingTest`; fix the flaky test, or disable it with its reason and
  an issue (U4).
- E8. No logic in tests; clear failures. No if, switch or loop in a test body, and no try/catch
  around the code under test (use assertThrows). Write expected values as literals, never computed
  by logic that mirrors the code under test. Every failing assertion says what was expected and
  what was found. (Source: Google, "Don't put logic in tests." "Write clear failure messages.")
  A contract suite asserts properties of the outcome (ordered, idempotent, nothing past the lease);
  the literal rule applies to tests of one concrete class.
- E9. Coverage finds gaps; it is not a target. Do not add tests to raise a coverage number. For each
  changed line or branch that no test runs, add a test that meets E1 to E8, or state in the plan why
  it needs none. (Source: Microsoft, "A high code coverage percentage isn't an indicator of success,
  and it doesn't imply high code quality.")
- E10. Know the test cost. Read your PR's test cost report (test methods and minutes added and
  removed) before adding more tests. The report does not block the PR. (Source: Google, "The slower
  a test suite, the less frequently it will be run, and the less benefit it provides.") Interim
  addition, until the PR cost report exists: the test plan states for each IT how much data it
  creates and roughly how long it runs; an IT that creates more than about 50 entities, or runs
  longer than 30 s, says why smaller data cannot show the behaviour.
- E11. Every changed behaviour has a test. Every behaviour the PR adds or changes has a test, unless
  the plan states why it needs none. (Source: Google, "If you liked it, you should have put a test
  on it.")
- E12. Each parameterized case stands alone. Every case is a test of its own, and in an IT the
  cases run at the same time: each creates its own data and shares none with another case. The
  display name states the case (`name = "{0}"`, or a record's `toString`), and the expected values
  sit in the case as literals (E8). A test with one case is a `@Test`. In an IT every case costs a
  full test, and cases that each start heavy server work start it all at once (E10). (Source:
  #36561, two cases of one IT drew the same name prefix and the second create got a 409;
  BundledPacksRoundTripIT, whose 15 pack installs would start together, so the class runs serial.)
