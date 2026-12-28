# openmetadata-service unit tests are mock-only and run in parallel forks

- **Status:** Accepted
- **Revisions:** v1 2026-11-24 (initial) · v2 2026-12-09 (per-fork heap, ArchUnit import scope) · v3 2026-12-16 (openmetadata-mcp unit tests join the job) · v4 2026-12-17 (container-free and fake-first, not mock-only) · v5 2026-12-22 (mocks replace our own adapters, not third-party types)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `openmetadata-service/pom.xml` and `openmetadata-mcp/pom.xml` have no Testcontainers
  dependency, so a container test there does not compile
- **Related:** #38614

## Context

The `openmetadata-service-unit-tests` job ran 32 to 47 minutes per PR on 2026-11-24. Surefire ran
all 1,589 classes serially in one JVM. 56 of those classes started Testcontainers databases,
search engines, Redis or LocalStack, and they took 33.0 of the 44.5 minutes of test time. Most of
it came from `OntologyTestDatabase`, which started a new database container for each test
invocation.

`openmetadata-integration-tests` already starts one database, one search engine and, in the cache
lane, one Redis per forked JVM, and runs each engine pair in its own CI lane.

## Decision

- Unit tests in `openmetadata-service` mock their boundaries. A test that needs a real database,
  search engine, Redis or AWS service is an `*IT` in `openmetadata-integration-tests` and uses the
  infrastructure `TestSuiteBootstrap` starts. It does not start its own container.
- SQL and migration tests that build their own schema use `ScratchDatabase`: an empty database on
  the lane's server, dropped afterwards. They run in the lane's dialect, so the MySQL and
  PostgreSQL lanes each cover one.
- A topology the shared services cannot provide (a Redis cluster, a container the test pauses,
  LocalStack) comes from an on-demand `TestSuiteBootstrap` helper, started once per JVM.
- Surefire in `openmetadata-service` runs `unitTests.forkCount` JVMs (default `1C`, one per CPU)
  with `reuseForks`. A test that fails only under forks has an ordering or shared-state bug. Fix
  it rather than running the suite serially again.
- Each fork runs with `-Xmx${unitTests.maxHeap}` (default 1536m). On a 16 GB, 4-vCPU runner,
  the `1C` forks plus Maven and the TLC child JVM must fit in memory; changing the fork count or
  the heap re-checks that budget. Without a cap each fork may take a quarter of the machine, and
  from 2026-12-06 the runner ran out of memory until GitHub lost it.
- ArchUnit runs with `resolveMissingDependenciesFromClassPath=false`
  (`src/test/resources/archunit.properties`). Rules assert only on types under
  `org.openmetadata.service`, which every import already includes; a rule that needs a
  third-party type's hierarchy or annotations imports that type explicitly, or it checks a stub.

## Consequences

The unit job no longer needs Docker. The moved tests run in the merge-queue IT lanes instead of on
every PR, so a PR that touches their code runs them with the `java-affected-tests` skill before it
merges. A parameterized MySQL/PostgreSQL test runs one dialect per lane, so the per-lane test count
of those classes halves while the total coverage is unchanged.

## Amendment 2026-12-16. openmetadata-mcp unit tests join the job

The PR and merge-queue unit job builds `-pl openmetadata-service,openmetadata-mcp -am`, so the
`openmetadata-mcp` unit tests run there too and follow the same rule: mock-only, no containers. Its
pom no longer declares Testcontainers, so a container test there does not compile either.

## Amendment v4: container-free and fake-first, not mock-only

"Mock their boundaries" is replaced. A unit test in `openmetadata-service` or `openmetadata-mcp` is container-free and
fake-first: it uses the real class for our own collaborators, or a fake of a narrow interface we
own. A third-party type is wrapped behind an interface we own and faked there; the wrapper gets a
store or adapter test. A mock is the last resort, for a third-party interface too costly to wrap
(for example Flowable's `DelegateExecution`), and it asserts on results, not calls. Mocking types we
do not own copies assumptions about behaviour we do not control (Freeman and Pryce, "Growing
Object-Oriented Software", "Only mock types that you own"; Google Testing on the Toilet, "Don't
Mock Types You Don't Own"). The no-container rule and the forked runs are unchanged. The rule text
is U1 in `.claude/rules/java-tests.md`. New SQL in an adapter runs on both databases through a
store test (R2b in `.claude/rules/java-it.md`), not through a mocked DAO.

## Amendment v5: our own adapters, not third-party types

v4 kept mocks for third-party interfaces only, which reversed the sources it quotes. A fake, or else
a mock, replaces an I/O adapter we own; a third-party type is wrapped first. The rule text is U1 in
`.claude/rules/java-tests.md` (ADR:2026-12-18-its-follow-the-golden-rules, v3).
