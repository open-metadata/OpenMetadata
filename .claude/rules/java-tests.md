---
description: Rules every Java test follows (E1 to E13), the unit test and whole-suite rules (U1 to U5), and how they apply here (I13 to I20). The one place these rules are stated
paths: "**/src/test/java/**/*.java"
---

# Java tests

The one place these rules are stated. ITs also follow `java-it.md`. Why:
ADR:2026-12-18-its-follow-the-golden-rules. Before writing any test, run the `test-plan` skill and
write only the tests it lists. A unit test (`*Test`) is one class or a few, in memory, with fakes;
an IT (`*IT`) drives the product through its public API. There is no third kind; choose with E2.

## Every test: a test earns its place

- E1. **One behaviour per test.** Each test method proves exactly one behaviour. The test plan names
  that behaviour in one sentence, and the test's name states it. A test with no line in the plan is
  not added.
- E2. **Lowest kind that can see it.** Write a unit test unless the behaviour needs the database,
  the search engine or HTTP (R1). For every IT, the plan says which of the three it needs. An IT
  does not repeat cases that a unit test already covers.
- E3. **Public behaviour only.** Do not test getters and setters, generated code, third-party
  libraries, constants or private methods. Test them through the public behaviour that uses them.
  Behaviour every entity shares (create, get, patch, delete, list, paging, fields, 403) is tested
  once, by the conformance check (3.4), never per entity.
- E4. **Check results, not calls.** Assert on returned values, stored state or HTTP responses. A
  test whose only assertion is that a mock was called is not allowed (U1).
- E5. **Add something new; delete what it replaces.** Before adding a test, search the existing
  tests for the same behaviour. Add a test only if it runs a changed line or branch that no existing
  test runs, or fails on a fault that no existing test catches; the plan names which. A new input
  for a behaviour that already has a test is a new row of that test's parameterized cases, not a new
  method. Delete, in the same PR, every test that the new one makes redundant.
- E6. **One regression test per bug, at the lowest kind.** A bug fix adds exactly one regression
  test, at the lowest kind that fails on `main` without the fix. The PR says that the test failed on
  `main`.
- E7. **Deterministic, or quarantined.** No `Thread.sleep` and no polling loops of your own (R7). A
  test whose result can change without a code change is flaky: quarantine it (U4, R9). Never retry
  it and never add waits around it.
- E8. **No logic in tests; clear failures.** No `if`, `switch` or loop in a test body, and no
  `try`/`catch` around the code under test (use `assertThrows`). Write expected values as literals,
  never computed by logic that mirrors the code under test. Every failing assertion says what was
  expected and what was found.
- E9. **Coverage finds gaps; it is not a target.** Do not add tests to raise a coverage number. For
  each changed line or branch that no test runs, add a test that meets E1 to E8, or state in the
  plan why it needs none.
- E10. **Know the test cost.** Read your PR's test cost report (test methods and minutes added and
  removed) before adding more tests. The report does not block the PR.
- E11. **Every changed behaviour has a test.** Every behaviour the PR adds or changes has a test,
  unless the plan states why it needs none. A changed behaviour with no test is a blocking review
  finding.
- E12. **Each parameterized case stands alone.** Every case is a test of its own, and in an IT the
  cases run at the same time: each creates its own data and shares none with another case. The
  display name states the case, and the expected values sit in the case as literals (E8). A test
  with one case is a `@Test`. In an IT every case costs a full test (E10).
- E13. **A seeded row has a reason and an end.** An IT seeds a row with plain SQL (R2a) only when
  what the API does with that row is the behaviour under test; when the behaviour is the SQL itself
  (paging, locking, a race), it is a store test (R2b). The plan names the row's shape, why no API
  produces it, and its end: the migration that rewrites every such row, or the removal of the code
  that reads it. The PR that ships that end deletes the test and its seed. A row with no end, such
  as a corrupt payload any release can meet, names the guard it proves; a second row for a guard
  that already has one is a new case of that test (E5).

## Unit tests and the whole suite

- U1. Real, then fake, then mock: no `mockStatic`, `mockConstruction`, `setAccessible` or
  `lenient()`; replace only our own I/O adapters (a fake, else a mock), and wrap third-party types
- U2. Unit tests use no containers, write no static state, never sleep, and finish in under 100 ms
- U3. Legacy is frozen: no new file under `org.openmetadata.it.tests` or under
  `org.openmetadata.service..` in a test module, no legacy file grows by 100 lines or more in one
  PR, and every frozen count only goes down
- U4. Every test runs and every skip has a reason: classes discovered = classes executed; every
  legacy IT is listed in the ledger (5.6) under exactly one vertical
- U5. **Production code is never changed only for a test**, with one exception: a private member may
  become package-private and carry `@VisibleForTesting`, so that a unit test in the same package can
  reach it. Prefer moving that logic into its own class with a public method. Never widen a member
  to protected or public for a test. Never add a constructor, setter, method, parameter, field, flag
  or branch that only tests use: no `*ForTest` members (16 today), no new singletons (48), no static
  setters on `Entity`, no check for a test environment. Test through the public behaviour instead
  (E3). The only other production changes made for testability are the seams in 3.6, added in the
  vertical's PR; a seam that is not on that list needs a change to this RFC first.

## How they apply here

- I13. (U1, interim) Until the interface for the static `Entity` lookups exists (3.6),
  `mockStatic(Entity)` may stay in a legacy class that does not grow, with a comment linking its
  issue.
- I14. (U2, interim) A static the production design forces is reset in `@AfterEach`; the class runs
  on one thread (`@Execution(SAME_THREAD)`) and links the issue that removes the static.
- I15. (U3) A renamed legacy file moves to its context's package. Interim: a class split out of a
  legacy class to take isolation off it stays in that package until its context moves.
- I16. (U4, interim) Until the census and the ledger exist, a skipped or disabled test states its
  reason and an issue.
- I17. (U5) The seams in RFC 3.6 are the `/v1/test-support/` endpoints, per-request SQL
  instrumentation and an interface for the static `Entity` lookups; any other seam needs a decision
  record first. A collaborator production wires itself (a `Clock`, a `MeterRegistry`) is not a seam.
- I18. (E7, R9, interim) Until `java-quarantine.json` exists: no `@RetryingTest`; fix the flaky
  test, or disable it with its reason and an issue (I16).
- I19. (E5) A fake that stands in for an adapter runs the adapter's contract suite; that is
  required, not redundant. Self-tests of test-only example code are redundant.
- I20. (E8) A contract suite asserts properties of the outcome (ordered, idempotent, nothing past
  the lease); the literal rule applies to tests of one concrete class.
