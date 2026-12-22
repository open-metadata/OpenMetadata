# Java test performance and non-flakiness guardrails freeze legacy debt and block new violations

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial); v2 2026-12-21 (a lock on a `SharedResourceLocks` constant is allowed; an `/v1/rdf/sparql/agent` IT runs alone through its lane tags, not `@Isolated`); v3 2026-12-21 (the `SharedResourceLocks` constants are a closed list; the Python scan sees what the bytecode sees); v4 2026-12-22 (`no_service_internals` freezes ITs that reach into the server)
- **Deciders:** Platform & Backend maintainers
- **Guard:** `ServiceTestArchitectureTest`, `IntegrationTestArchitectureTest`, `TestGuardrailSupportTest`, `.github/scripts/check_java_test_guardrails.py`, `.github/scripts/tests/test_java_test_guardrails.py`
- **Related:** ADR:2026-12-10-java-integration-lanes-are-out-of-the-merge-queue-until-they-fit-their-limit, PR #41113, PR #41142, PR #41143, PR #41144

## Context

Shared-server integration test flakes and slow CI lanes repeatedly came back through the same few
patterns: `Thread.sleep` / `TimeUnit.sleep`, new `@Isolated` / `@ResourceLock` /
`@Execution(SAME_THREAD)` locks that serialize lanes, `@TestMethodOrder` / `@Order`, mutable static
fields, `SharedEntities` mutations, new `BaseEntityIT` subclasses inheriting 200+ generic HTTP
checks, integration tests placed inside `org.openmetadata.service..`, unit tests mutating
`Metrics.globalRegistry` or calling `Mockito.mockStatic`, and `/v1/rdf/sparql/agent` ITs missing
`@Isolated`.

Written guidelines in prose did not prevent regressions because no blocking PR check verified Java
test code.

## Decision

1. **Frozen baselines, strictly non-growing.** Existing violations are recorded by top-level class
   FQCN in two committed JSON baselines:
   - `openmetadata-service/src/test/resources/test-guardrails/service-test-baseline.json`
   - `openmetadata-integration-tests/src/test/resources/test-guardrails/it-test-baseline.json`

   Class-level tracking (no line numbers) prevents unrelated edits to legacy files from failing PRs.
   Both baseline files are protected in `.github/CODEOWNERS` so new exemptions require maintainer
   review.

2. **Two aligned enforcement layers reading the same baselines:**
   - **Fast PR gate (`.github/scripts/check_java_test_guardrails.py`)** runs inside
     `.github/actions/java-checkstyle`, which is part of the required `backend-checks-status` gate
     on every PR touching any `**/*.java` file (including IT-only PRs that do not run service unit
     tests).
   - **Bytecode ArchUnit suites** (`ServiceTestArchitectureTest` in `openmetadata-service` and
     `IntegrationTestArchitectureTest` in `openmetadata-integration-tests`, runnable without Docker
     via `mvn -pl openmetadata-integration-tests -P test-guardrails verify`) verify the same rules
     against compiled bytecode.

3. **Zero-exemption invariant for `/v1/rdf/sparql/agent` ITs.** Any `*IT` class querying
   `/v1/rdf/sparql/agent` reads global `RdfProjectionStateResolver` readiness and must run alone:
   its top-level class carries `@Tag(TestLane.RDF)` and `@Tag(TestLane.SERIAL)`, which run it one
   class at a time before the other classes of its `rdf` shard
   (ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane);
   this rule accepts no baseline entries.

4. **A named shared lock is not a new violation.** `@ResourceLock` on a constant of
   `org.openmetadata.it.util.SharedResourceLocks` passes `no_isolated_lock`: it serializes only the
   few classes that touch that one resource, as JUnit's READ and READ_WRITE modes intend. Any other
   lock key, `Resources.GLOBAL`, `@Isolated` and `@Execution(SAME_THREAD)` still fail; a class that
   must run alone carries its `TestLane` tag instead. The constants are a closed list: the IT
   baseline's `shared_resource_locks` entry names each one, and both checks fail on a constant it
   does not name. A new lock therefore needs a baseline entry, which `.github/CODEOWNERS` routes to
   the same owners as `SharedResourceLocks.java` itself.

5. **Both checks see the same violations.** CI gates every PR on the Python scan alone, so it must
   not miss what the bytecode check catches. It reads a superclass past nested generic bounds
   (`BaseServiceIT<T extends EntityInterface<?>, K>` still extends `BaseEntityIT`), and it counts a
   call to a method returning `SharedEntities`, such as the inherited `shared()`, as a dependency
   on it. On 21 Dec 2026 the two agreed on every baseline entry.

6. **An IT does not reach into the server** (R2 of `.claude/rules/java-it.md`,
   ADR:2026-12-18-its-follow-the-golden-rules). `no_service_internals` flags an `*IT` class that
   names anything in `org.openmetadata.service..`, by import or by full name, calls or references
   a method on `Entity` (`Entity.getJdbi()`, `Entity::getJdbi`), or sits in that package.
   `Entity`'s constants (`Entity.TABLE`) are allowed until the kit has its own: they are type and
   field names, not internals. Both checks read this rule from the source, with comments and
   strings removed and the same three patterns, because javac copies a constant into the class
   that uses it, so the bytecode no longer names `Entity`. The interim calls that R2a and R2c allow
   live in `org.openmetadata.it.util` (`SqlQueryCounter.forRequests(fragment)`,
   `ServerCaches.evict`), so a new test that needs them adds no entry. On 22 Dec 2026 the baseline
   held 504 classes.

## Consequences

- No PR can silently introduce a new sleep, concurrency lock, test ordering constraint, mutable
  static field, `Metrics.globalRegistry` dependency, `Mockito.mockStatic` call, `SharedEntities`
  dependency, `BaseEntityIT` subclass, `org.openmetadata.service..` IT, or IT that reaches into
  the server without explicit `CODEOWNERS` approval on the baseline file.
- Existing tests remain green without forcing a big-bang rewrite, and debt shrinks over time by
  deleting fixed classes from the baseline files.
- A legitimate new exemption requires adding the class FQCN to the baseline JSON and getting
  `CODEOWNERS` approval.
