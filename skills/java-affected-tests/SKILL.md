---
name: java-affected-tests
description: Use before opening or updating an OpenMetadata PR that changes Java, a JSON schema, an index mapping, a SQL migration, seed data or a pom — PR CI no longer runs the Java integration tests (they run only in the merge queue) and the JavaUIIT/search-it suites run only nightly, so this selects the unit tests and integration tests the diff can break, runs them in the lane and engine CI uses, and records the results in the PR body. Also use when asked which Java tests to run for a change, or how to run one integration test.
user-invocable: true
argument-hint: "[--base <ref>] [--add-it A,B] [--add-unit C] [--add-area D] [--reason \"...\"] [--ci-run <id>] [--keep-going] [--update-pr]"
---

# Java tests to run before a PR

| Suite | PR checks | Merge queue | Nightly | You, for merge readiness |
| --- | --- | --- | --- | --- |
| Unit tests | full | full | — | impacted classes |
| Integration tests (`openmetadata-integration-tests`) | skipped | full, every lane and engine | — | impacted classes |
| search-it (`@Tag(TestLane.SEARCH_CLUSTER)`, `tests/search/*IT`) | — | — | openmetadata-nightly | impacted classes |
| JavaUIIT (`*UIIT`), scale-it | — | — | openmetadata-nightly | reported, not run |

The merge queue is the first CI run of the ITs. An IT failure there ejects the PR and
re-tests every PR queued behind it. Search-indexing changes have no pre-merge CI at all, so
full verification must happen before merge. Match execution to the requested outcome:

- Implementation, commit/push and PR creation: `--scope focused`. Run changed test classes,
  convention-named unit tests, and explicit relevant `--add-it`/`--add-unit` choices with a reason.
  When you edit an IT, it adds the ITs named most like it (about 5 minutes at most).
  No runnable focused check when broader coverage exists is an error: select a regression.
- Merge readiness: `--scope full` (the backward-compatible CLI default). Run every selected check.
- Reuse valid results across skills. Broader checks deferred by a focused run are not passed.
- Finish after confirming the requested push/PR and recording results. Pending CI is reported;
  monitoring and dispatching workflows require that scope in the user's task.
- Redirect verbose runs to a log and inspect completion/failure summaries. Avoid repeated model
  calls to tail unchanged output. Retry infrastructure failures only after addressing their cause.

## 1. Preconditions

- `git fetch origin main`, so the diff base is current. The planner diffs `origin/main...HEAD`
  plus uncommitted and untracked files.
- Docker running, with no other Testcontainers stack up:
  `docker ps --filter label=org.testcontainers=true`. Another checkout's ITs plus yours rarely
  fit in Docker's memory. Report the blocker; do not stop other stacks or repeatedly retry.
- JDK 21. No `mvn install` needed: every command builds the modules under test with `-am`.

## 2. Plan

```bash
make java_affected ARGS="--scope focused"  # implementation/push/PR creation
make java_affected                        # full impacted coverage for merge readiness
```

| Planner output | What to do |
| --- | --- |
| `No Java tests are impacted` or `No impacted Java test runs locally` | Put the NOT NEEDED block in the PR (`make java_affected_run` writes it and names any nightly-only tests) |
| `[unit] … FULL suite` | Expected for poms and widely used classes |
| `[integration] FULL suite` | Run it locally, or in CI on your branch and record the run with `--ci-run` (section 3) |
| `[integration] Class lane engine <- reason` | Full scope: run them all; focused scope reports broader commands as deferred |
| `Impacted, but not run locally` | List them in the PR with where they run (nightly, external cluster); don't run |
| `Changed classes no unit test references` | Add a unit test (see `test-enforcement`), or say in the PR why none applies |
| `Impact-map gaps` | Add the file's directory to the area that owns that code in `.github/java-tests/impact-map.json`, in this PR, then re-plan. Until then the full suite runs |
| `Fix .github/java-tests/impact-map.json in this branch before you raise the PR` | Do what each line says: add the named glob to an area's `sources`, a pattern for the new IT to its `tests`, or remove a pattern your deletions emptied. `git push` and `gh pr create` stay blocked until it's clean (rule `java-impact-map.md`) |

### Ground rules for adding tests

The full plan describes impacted coverage; focused execution is explicitly partial. Neither
scope permits silently deleting selected tests. Add relevant regression checks with a concrete
reason. Before you run, look at what the change does,
and add tests when it:

- makes you edit an existing IT because the behaviour changed: search the IT tree for other tests
  that rely on the old behaviour (the same endpoint, message, field or fixture) and add them;
- changes what other entities see on delete, restore, rename or move (cascades, cleanup, orphans);
- changes a field or response that search documents, lineage, change events or alerts read;
- changes a permission, policy or validation check other endpoints also call;
- changes what an endpoint accepts or returns: ITs reach it over HTTP, so no IT names your class.
  Grep the SDK and the IT tree for the endpoint's path or SDK method, and add the ITs that call it.

For merge readiness, add a whole area when a concrete risk requires it. For focused work, select
the regression that exercises that risk. Add with a reason, on the run as well as the plan;
the details show both:

```bash
make java_affected_run ARGS='--add-area lineage --add-it TableResourceIT --reason "moves the edge payload lineage reads" --update-pr'
```

`--add-it`, `--add-unit` and `--add-area` take comma-separated names; `--reason` is required with
any of them. If the link is durable, change the map instead (an area pattern, or a directory in
an area's `sources`), so the next change gets it without anyone remembering.

## 3. Run and record

```bash
make java_affected_run ARGS="--scope focused"  # run the agreed checks once
make java_affected ARGS="--publish-results"   # publish saved evidence; does not run tests
# --scope full for merge readiness; --run --update-pr remains supported.
```

Measured on 2026-10-07: one unit class took 0.9 min. One small IT took 2.0 min, almost all of
it the `-am` reactor build plus the MySQL + Elasticsearch Testcontainers bootstrap, which every
IT step pays. Big classes add their own time; CI's parallel lane runs 334 classes in
46 min on four workers.

- The run stops at the first failing step. `--keep-going` runs the rest.
- A step passes only with exit 0, no failures, more than zero tests, and a report for every
  selected class. A green `BUILD SUCCESS` with zero tests is a failure.
- Results: the summary `target/java-tests/local-pr-results.md` and the details
  `target/java-tests/local-pr-results-details.md`. Before the PR exists, paste the summary between
  the `local-java-test-results` markers under "Backend integration tests". Once it exists,
  `gh pr comment --body-file target/java-tests/local-pr-results-details.md` posts the details, and
  `--publish-results` edits that comment without rerunning. Never edit either by hand.
- The summary stays short: the verdict, a row per step, and up to ten failed or missing names.
  The details' "Tests run locally" list names every class each step ran, with its counts. A module
  run in full is given as counts only: its class list alone can pass GitHub's 65,536-character
  limit for a comment. That list is the PR's record of what ran before review, so tests you ran
  by hand outside the planner go in the PR's Tests section too.

Publishing validates a bounded saved evidence record against relevant source/build/config files,
Java/Maven paths and configuration, and report hashes. Documentation-only changes can reuse it;
changed inputs or edited reports require new evidence. External services can change independently:
if the environment changes or a new failure creates doubt, rerun the affected checks.

A full-suite plan (`[integration] FULL suite`) is every merge-queue IT. For an explicitly requested
merge-readiness or CI-validation task, running it in CI is usually faster than locally:

```bash
git push                                                            # CI runs the commit you push
gh workflow run "Integration Tests - MySQL + Elasticsearch" --ref <branch>
gh run watch <run-id>   # only when continued CI monitoring is within the requested task
make java_affected_run ARGS="--ci-run <run-id> --update-pr"
```

`--ci-run` takes only a passed run of an integration-test workflow on `HEAD`, and covers only the
lanes whose jobs ran and passed in it. Everything else still runs locally: unit steps, search-it,
other engines, and lanes the workflow doesn't run (the Redis workflow has no rdf lane). Repeat
`--ci-run` for a second engine's workflow.

## 4. When something fails

1. Re-run the failing class alone (section 5), then the failing method: `-Dit.test='Class#method'`.
2. Fails on your branch only → it's your change. Fix it.
3. Also fails on a clean `origin/main` worktree with the same command → pre-existing. Link or
   open an issue and say so in the PR. Don't call the run passed.
4. Passes on retry → a flake. Name the test in the PR, with how often it failed.

## 5. Running one IT by hand

Copy the exact line from `make java_affected` when you can. The general shape:

```bash
mvn -B verify -pl :openmetadata-integration-tests -am -DskipBootJar=true \
  -Pmysql-elasticsearch -DintegrationTests.lane=parallel -Dit.test=TableResourceIT \
  -Dfailsafe.failIfNoSpecifiedTests=false -Dtest=NoUnitTestsInThisRun -Dsurefire.failIfNoSpecifiedTests=false
```

- Lane: `parallel` by default. Classes tagged `@Tag(TestLane.SERIAL)`, and those in the IT pom's
  `multiNodeTests` and `retryQueueTests`, use `global-state`; `@Tag(TestLane.RDF)` classes use `rdf`.
  `@Tag(TestLane.SEARCH_CLUSTER)` classes use `-Psearch-it -DdatabaseType=postgres
  -DsearchType=opensearch` instead of an engine profile.
- Engine: `-Pmysql-elasticsearch`, or `-Ppostgres-opensearch` for Postgres SQL and OpenSearch
  code. Without any `-P<engine>`, a lane run executes zero tests and still prints BUILD SUCCESS.
- Without a lane, `-Dit.test` runs the class twice, once in each failsafe execution.
- `mvn test -pl openmetadata-integration-tests -Dtest=…IT` tests the `openmetadata-service` jar
  in `~/.m2`, which another checkout may have overwritten. Use `-am` as above.
- After a pull, merge or branch switch that changes a JSON schema, run
  `mvn -B -q clean -pl openmetadata-spec` first. jsonschema2pojo keeps the `javaType` classes it
  already compiled, so an incremental build tests the old models. `make java_affected` warns
  when this applies, and `--run` cleans for you.
- `mvn test … -am` cannot compile the service. The relocated search clients only exist after
  `package`, which is why unit steps run `mvn -B package -pl <module> -am -Dtest=…`.
- Check the evidence: a `Tests run: N` line with N > 0, and
  `openmetadata-integration-tests/target/failsafe-reports/TEST-*.xml` for your class.

JavaUIIT runs with `-Pui-it` and needs the server image built from `openmetadata-dist`; scale-it
needs a 100k-entity cohort. Both are nightly suites. Run them by hand only when you are changing
them.

## 6. After you open the PR

- PR checks: Java unit tests. `Collate CI` builds Collate and runs its unit tests against
  your change.
- Merge queue: the full IT suite on MySQL+ES and PostgreSQL+OS (both required), PostgreSQL+ES+Redis
  (required once #35761 completes the rollout in
  ADR:2026-10-19-the-redis-cache-lane-gates-the-merge-queue, informational until then).
- Not run at all against your change: the Collate ITs. `openmetadata-collate` runs them in its own merge
  queue, only when its own backend changes, so a break there shows up after you merge.
- Full IT suite on a branch before queueing, for a large refactor:
  `gh workflow run "Integration Tests - MySQL + Elasticsearch" --ref <branch>`.

How selection works, and how to extend the map: `.github/java-tests/README.md`.
