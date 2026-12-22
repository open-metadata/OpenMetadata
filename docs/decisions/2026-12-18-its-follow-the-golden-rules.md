# Backend tests follow the RFC rules, each stated once

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial) · v2 2026-12-22 (R2c: an IT may count its own requests'
  statements; R2 is enforced on a frozen baseline) · v3 2026-12-22 (U1 replaces our own I/O
  adapters, not third-party types)
- **Deciders:** Adrià Manero
- **Guard:** `scripts/harness/check_rule_alignment.py` (check 12 of `make harness-check`), reviewer
- **Related:** #39679, ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane,
  ADR:2026-12-18-agent-instructions-have-one-layer-per-job

## Context

The backend test suite doubled in three months, and about 600 IT classes share one server, so a
test that changes shared state or asserts on global totals breaks others. The RFC "Rebuilding the
backend test suite from the roots" (#39679) defines golden rules for ITs (R1 to R9), unit and
suite rules (U1 to U5), the rules a test must meet to earn its place (E1 to E11), a test kit and a
triage playbook (patterns P0 to P17). Agents do not read the RFC while they work, so the rules
have to live in the repository. A rule stated in two places drifts, so each is stated once.

## Decision

- `.claude/rules/java-tests.md` states the rules for every test (E1 to E13), for unit tests and the whole suite
  (U1 to U5), and how they apply here (I13 to I20). It loads on every Java test file, ITs included.
- `.claude/rules/java-it.md` states the IT rules: R1 to R9, the exceptions R2a to R2c, and how to meet them on
  today's shared server (I1 to I12, I21, I22). It loads in the IT module, next to `java-tests.md`.
- R1 to R9, U1 to U5 and E1 to E11 copy RFC section 4 word for word (for E, the "What you do"
  column). A number in parentheses such as (3.4) is an RFC section.
- `openmetadata-integration-tests/IT_PLAYBOOK.md` holds how to work on ITs: the kit, where an IT
  runs and the triage playbook (P0 to P17). It states no rule.
- This record holds why: each rule's source, the check that will enforce it, and where the
  repository differs from the RFC. Skills, `REVIEW.md`, `AGENTS.md` and `java.md` cite rule ids.
- Where the repository and the RFC disagree, the repository wins and the RFC page is corrected.
  Changing a rule needs a new revision of this record, in the same PR as the rule file.
- `make harness-check` warns when a rule id is defined twice, an agent doc cites an id no rule
  file defines, a doc other than a rule file states a rule instead of citing it, or a retired
  phrase appears ("90% line coverage", "prefer integration tests", "integration if possible").

## Where the repository differs from the RFC

- I1 to I22 are repository rules. None changes an RFC rule; each says how to meet one until its
  kit, check or report exists, or how one applies here.
- E12 and E13 are added rules.
- U1 is reworded (v3): the RFC's version reversed its own sources.
- R2 has three exceptions: R2a (a row no API can produce), R2b (store tests) and R2c (what a
  request costs).
- I17: a seam not on the RFC 3.6 list needs a decision record here, where U5 asks for a change to
  the RFC.
- RFC 4.4 and 4.6 make the playbook the one source that rule files copy. Here the rule files are
  the one source, and the playbook cites them.
- E9 has a check the RFC does not list yet: the local coverage list (see Checks).
- Not built yet: the kit, the conformance check (3.4), the seams (3.6), the ledger (5.6), the
  census, `java-quarantine.json`, the test cost report and every check below except E9's.

## Sources

Most of our code is written by agents, and an agent writes a test in seconds. A test then costs everyone, on every run, for as long as it exists. Since 2026-09-01 the IT test methods on `main` went from 4,470 to 8,530 and the service unit test methods from 7,808 to 16,095; Java test code went from 17 to 35 MB while the service's production code went from 19 to 26 MB.

There is no formal standard for when a test is worth having. Google, Microsoft and Meta publish the rules they apply, and so do the authors most cited on testing. Each rule below has a short name to cite in plans and reviews, then what you do: **that column is the rule**. The last two columns give the source's own words and who else says the same; they explain the rule's intent and keep its meaning tied to the standard we adopted. Section 12.1 holds the same rules as the file agents load.

- **E1.** Google: "Test behaviors, not methods." Also: Fowler's site: "Test for observable
  behaviour instead." Google: "Name tests after the behavior being tested."
- **E2.** Microsoft: "Write tests at the lowest possible level." Also: Fowler's site: "Push your
  tests as far down the test pyramid as you can"; "The more high-level you get the fewer tests you
  should have". Google: "Larger tests cover things unit tests cannot."
- **E3.** Google: "Test via public APIs." Also: Microsoft: "Validate private methods with public
  methods". Fowler's site: "you don't test trivial code"; "Private methods should generally be
  considered an implementation detail."
- **E4.** Google: "Test state, not interactions." "A real implementation should be preferred over a
  test double." Also: Google: "A fake is often the ideal solution if a real implementation can't be
  used in a test."; "Strive for unchanging tests." Beck: "tests should not change their result if
  the structure of the code changes." Fowler's site: "Don't reflect your internal code structure
  within your unit tests."
- **E5.** Fowler's site: "Every single test in your test suite is additional baggage and doesn't
  come for free." Also: Meta: "Any test that does not improve coverage is also discarded." Meta:
  "The new tests catch faults that no existing test can catch". Fowler's site: "I delete high-level
  tests that are already covered on a lower level (given they don't provide extra value)."
- **E6.** Fowler's site: "If a higher-level test spots an error and there's no lower-level test
  failing, you need to write a lower-level test"
- **E7.** Microsoft: "Aim for test reliability." "An unreliable test is organizationally expensive
  to maintain." Also: Beck: "if nothing changes, the test result shouldn't change." Google: "as you
  approach 1% flakiness, the tests begin to lose value". Meta: "a test that does not pass on every
  one of five executions is deemed flaky."
- **E8.** Google: "Don't put logic in tests." "Write clear failure messages." "Make your tests
  complete and concise." Also: Microsoft: "Avoid coding logic in unit tests". Beck: "if a test
  fails, the cause of the failure should be obvious."
- **E9.** Microsoft: "A high code coverage percentage isn't an indicator of success, and it doesn't
  imply high code quality." Also: Microsoft: "Setting an overly ambitious code coverage percentage
  goal can be counterproductive." Google: "instead of treating 80% like a floor, engineers treat it
  like a ceiling."
- **E10.** Google: "The slower a test suite, the less frequently it will be run, and the less
  benefit it provides." Also: Microsoft: "When test suites grow to take hours or days to complete,
  they can push farther out until they run at the last moment." Beck: "tests should run quickly."
- **E11.** Google: "If you liked it, you should have put a test on it." Also: Microsoft: "We
  consider code to be incomplete if it is not accompanied by tests". Beck: "if the tests all pass,
  then the code under test should be suitable for production."
- **E12.** repo: #36561, where two cases of one IT drew the same name prefix and the second create
  got a 409; the every-pack ontology install IT, whose 15 cases would start 15 installs at once, so
  it ran serial
- **E13.** repo: the data contract legacy-suite tests, which kept an in-process seed alive with no
  owner of when it could go
- **R2a.** the data contract legacy-suite tests, which kept an in-process seed alive with no owner
  of when it could go
- **R2b.** Fowler, "IntegrationTest" (narrow integration tests) and "ContractTest"
- **R2c.** repo: the SQL query budget ITs (#41138, #41141), such as `OntologyShapeCheckReadsIT`,
  which can only see a request's statements from inside the server
- **I1.** a deployed alert or workflow is a scheduled consumer that reads every event of its entity
  types, whoever wrote them; a name filter stops it sending, not reading
- **I7.** CI failures of `RdfResourceIT` and `DomainIsolationIT` that said only "lambda expression
  ... null within 10 seconds", naming neither the entity nor the condition
- **I11.** `QuartzTablePurgeMigrationIT` and `OrganizationPolicyClaimSqlMigrationIT` ran their
  methods one at a time because each changed the scratch database the class shared;
  `SampleDataStorageMigrationIT` left the serial lane once each test copied its tables in
  `@BeforeEach`

| E11 | **Every changed behaviour has a test** | Every behaviour the PR adds or changes has a test, unless the plan states why it needs none. A changed behaviour with no test is a blocking review finding. | Google: "If you liked it, you should have put a test on it." | Microsoft: "We consider code to be incomplete if it is not accompanied by tests". Beck: "if the tests all pass, then the code under test should be suitable for production." |

**Where they agree.** The rules most of them state:

| Rule | Google | Microsoft | Meta | Fowler's site | Beck |
| --- | --- | --- | --- | --- | --- |
| Reliable, deterministic tests (E7) | ✓ | ✓ | ✓ |  | ✓ |
| Behaviour, not implementation (E1, E3, E4) | ✓ | ✓ |  | ✓ | ✓ |
| Test at the lowest level; fewer tests as they get larger (E2) | ✓ | ✓ |  | ✓ |  |
| Clear tests without logic (E8) | ✓ | ✓ |  |  | ✓ |
| Slow suites lose value (E10) | ✓ | ✓ |  |  | ✓ |
| Test what must not break (E11) | ✓ | ✓ |  |  | ✓ |
| A test must add something; duplicates are deleted (E5) |  |  | ✓ | ✓ |  |
| Coverage is not a target (E9) | ✓ | ✓ |  |  |  |
| Design products for testability (our R9) | ✓ "Seams" | ✓ "Design products for testability." |  |  |  |
| Owners test their code (our R8) | ✓ "Owning Large Tests" | ✓ "Make code owners responsible for testing." |  |  |  |

**The pyramid** is a shape we track, not a quota. Google aims for "around 80% of our tests being narrow-scoped unit tests", about 15% integration and 5% end-to-end, and adds that "every team's mix will be a little different". In Microsoft's test taxonomy our unit tests are its L0 and L1 ("tests that depend on code in the assembly under test and nothing else") and our ITs are its L3 ("L3 functional tests run against testable service deployments"). Our backend today, by test method: 16,095 unit to 8,530 IT, about 65 to 35.

Sources: Google, *Software Engineering at Google*, chapters [11](https://abseil.io/resources/swe-book/html/ch11.html), [12](https://abseil.io/resources/swe-book/html/ch12.html), [13](https://abseil.io/resources/swe-book/html/ch13.html) and [14](https://abseil.io/resources/swe-book/html/ch14.html); Microsoft, [Shift testing left with unit tests](https://learn.microsoft.com/en-us/devops/develop/shift-left-make-testing-fast-reliable), [Best practices for writing unit tests](https://learn.microsoft.com/en-us/dotnet/core/testing/unit-testing-best-practices) and the [Code With Engineering Playbook](https://microsoft.github.io/code-with-engineering-playbook/automated-testing/); Meta, [TestGen-LLM](https://arxiv.org/abs/2402.09171) and [ACH](https://arxiv.org/abs/2501.12862); [The Practical Test Pyramid](https://martinfowler.com/articles/practical-test-pyramid.html) on Fowler's site; Kent Beck, [Test Desiderata](https://testdesiderata.com/).

## Checks (target)

- **R1.** triage (5.6) and review
- **R2.** ArchUnit: no class in `org.openmetadata.it..`, outside `org.openmetadata.it.tests..`
  (legacy) and `org.openmetadata.it.kit..`, depends on `org.openmetadata.service..`. Built for
  today: the guardrail's `no_service_internals` rule freezes every `*IT` class that reaches into
  the server beyond `Entity`'s constants (ADR:2026-12-20-java-test-guardrails-freeze-legacy-debt)
- **R2c.** the R2 check, since `QueryCounter` lives in the kit; review for an assertion on a count
  that grows with the data
- **R3.** a guard in the client refuses writes to persona ids and to ids outside the namespace
- **R4.** review; ArchUnit flags unfiltered totals in new ITs (best effort)
- **R5.** the client refuses world-wide writes in a world that is not sequential
- **R6.** ArchUnit
- **R7.** ArchUnit bans `Thread.sleep`, `TimeUnit.*.sleep` and direct Awaitility in new ITs
- **R8.** layout check against the catalog; ArchUnit bans `extends BaseEntityIT` in new ITs
- **R9.** quarantine census and daily expiry job
- **U1.** forbidden-apis and ArchUnit
- **U2.** ArchUnit; `junit-platform.properties` per module
- **U3.** layout check and `FreezingArchRule`
- **U4.** census in the final gate; ledger check
- **U5.** ArchUnit, blocking: `@VisibleForTesting` only on package-private members (16 of 81 are on
  public, protected or private members today), and no production class outside the member's own
  class calls a `@VisibleForTesting` member. Frozen rule on production code: the counts of
  `*ForTest` members, singletons and static setters on `Entity` only go down. Review (🔴) for
  test-only members
- **E9.** `make java_affected_run` lists the changed lines and branches no test ran (JaCoCo, unit
  tests and ITs merged), on the author's machine. It sets no percentage and does not block the PR;
  the author answers each line or branch in the test plan, and the reviewer reads the list against
  the plan. Built.

All rules block the PR. Frozen baselines today: 346 files with `MockedStatic`, 137 with `setAccessible(true)`, 37 with `Thread.sleep`, 181 with `@Isolated`, 176 classes that lock the shared server, 504 IT classes reaching into the server beyond `Entity`'s constants, 22 test files in production package names, 63 `BaseEntityIT` subclasses, 102 files using `SharedEntities`, 16 `*ForTest` setters, 48 `getInstance()` singletons, 16 `@VisibleForTesting` uses on public, protected or private members (the other 65 sit on package-private members, as U5 allows).

## Consequences

A rule changes in one place, and the check flags a second copy. The I rules carry the change that
ends them (the kit, the conformance check, the cost report), so the rule files shrink as the RFC's
pieces land. The checks only warn, like every harness check; review holds the line until the
RFC's ArchUnit checks exist.

## Amendment

v2 (2026-12-22): R2 gains a third exception, R2c (what a request costs).

- Why: some behaviour is the cost of a request, such as "one check and forty run the same SQL
  statements". No API returns that, so the test can only see it from inside the server. Without
  R2c every such test breaks R2, and 19 ITs already count statements this way.
- What R2c allows: counting the statements of the test's own requests, and evicting the test's
  own entities from the server's caches before counting, so an earlier request cannot change the
  count. Nothing else in the server may be read or changed.
- What it asks: the assertion is that the count does not grow with the data. A count pinned to an
  exact number also breaks whenever a legitimate change adds a read, as #40913 did to
  `OntologyShapeCheckReadsIT` by reading the reviewers a test suite passes down.
- Not a measurement under I10: the count is deterministic, so the test gates like any other IT.
- Interim, until the kit has `QueryCounter`: `SqlQueryCounter.forRequests(fragment)` and
  `ServerCaches.evict`, for the test's own ids. Both live in `org.openmetadata.it.util`, so a test
  that uses them imports nothing from the server.
- R2 is now enforced: the guardrail's `no_service_internals` rule freezes the 504 IT classes that
  reach into the server today, and fails any new one. `Entity`'s constants stay allowed until the
  kit has its own, because they are type and field names, not internals. The record said 564
  files were frozen before any check froze them; the count is now the guardrail's.

v3 (2026-12-22): U1 replaces our own I/O adapters, not third-party types.

- Why: U1 read "Mockito only at boundaries we do not own", copied from the RFC. Its sources say
  the reverse: Freeman and Pryce, "Only mock types that you own"; Google Testing on the Toilet,
  "Don't Mock Types You Don't Own". A mock of a third-party type encodes guesses about code we do
  not control.
- What U1 asks now: a third-party system sits behind an adapter we own; unit tests replace that
  adapter (a fake, else a mock), and the adapter is tested once against the real system (R2b). Our
  own in-memory logic still runs real, and a fake still beats a mock.
- Found on #41023, whose tests replace `SearchRepository` and `SearchGateway`, our adapter to the
  search engine. The RFC page is corrected to match.
