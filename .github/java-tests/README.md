# Java test selection

## Task scope and publishing existing evidence

For implementation, push and PR-creation tasks use `make java_affected ARGS="--scope focused"`
and `make java_affected_run ARGS="--scope focused"`. Focused scope runs changed test classes,
convention-named unit tests and explicit `--add-it`/`--add-unit` choices with `--reason`.
It reports broader commands as deferred, and refuses an empty focused selection when the full
plan has runnable checks. Use `--add-area` only when that area is the intended verification scope.
A focused pass does not establish merge readiness. The default `--scope full` preserves existing
selection and execution for merge-readiness tasks and other CLI callers.

After a run, `make java_affected ARGS="--publish-results"` publishes the saved summary and details
without planning or executing tests. It validates relevant source/build/config contents, configured
Java/Maven paths and options, and report hashes. Documentation-only changes do not invalidate
these inputs. Missing, changed or edited evidence is rejected; a saved failed run stays failed.
The single evidence record is overwritten on each run, so storage is bounded. Changes to external
services are not detectable from these files; rerun when the environment or observed behavior
changes. Stop at the requested outcome and report pending broader checks. Monitoring CI or
launching extra workflows requires that task scope.


Where each Java suite runs:

| Suite | PR checks | Merge queue | Nightly | For merge readiness |
| --- | --- | --- | --- | --- |
| Unit tests (`openmetadata-service`, `openmetadata-k8s-operator`) | full | full | — | impacted classes |
| Integration tests (`openmetadata-integration-tests`, every lane, MySQL+ES / PostgreSQL+OS / +Redis) | reports skipped | full | — | impacted classes |
| search-it (`@Tag(TestLane.SEARCH_CLUSTER)`, `tests/search/*IT`) | — | — | openmetadata-nightly | impacted classes |
| JavaUIIT (`*UIIT`) and scale-it (`tests/search/scale/**`) | — | — | openmetadata-nightly | not run; reported |
| Collate build + unit tests against the OSS change (`Collate CI`) | yes | — | — | — |
| Collate integration tests against the OSS change (`Collate CI`) | — | yes | — | — |

The integration tests are gone from PR checks, so the merge queue is the first place CI sees an
IT failure, and an ejection there costs every PR queued behind it. Full local or CI coverage is
the merge-readiness gate; PR creation records focused results and pending broader coverage:

```bash
make java_affected                              # list the impacted tests + the exact commands
make java_affected_run                          # run them, write the summary and details to target/java-tests/
make java_affected_run ARGS="--update-pr"       # also put them on the PR (needs gh)
```

The PR description gets a summary: the verdict, a row per step, and what failed. The details
(every class each step ran, why the plan chose it, the commands) go in one PR comment that the
summary links to, and a re-run edits that comment
(ADR:2026-10-12-local-java-test-details-go-in-a-pr-comment). Without `--update-pr`, paste
`target/java-tests/local-pr-results.md` into the description and post the details with
`gh pr comment --body-file target/java-tests/local-pr-results-details.md`.

`--run` also lists the changed lines and branches no test ran (E9 in
`.claude/rules/java-tests.md`). Every step runs with JaCoCo's agent appending to one data file,
`target/java-tests/coverage/jacoco.exec`, so unit tests and ITs merge; the ITs count because the
server runs inside the failsafe JVM. After the steps, JaCoCo reports the modules whose
`src/main/java` changed, and the runner keeps the lines the branch added or changed. The summary
gives the counts and the details list each file's lines and branches; the author answers each in
the test plan. It runs only here, on the author's machine: CI runs no coverage job. A focused run
lists lines that tests outside its scope may cover, and a step taken from a CI run (`--ci-run`)
adds no coverage. `--no-coverage` skips it.

## How tests are selected

`.github/scripts/plan_local_java_tests.py` diffs the branch against `origin/main` (`--base` to
change it; uncommitted and untracked files count). Each changed file adds tests, and nothing
removes them:

1. **Changed tests** run as they are.
2. **Areas.** `areas` in `impact-map.json` own code by directory (`sources`) and tests by name or
   path pattern (`tests`). A change runs the tests of every area that owns the file. An area never
   lists a single test: ownership is a rule, so a new test that follows the naming is covered.
3. **Entity names.** `XRepository`, `XResource`, `XMapper`, `XIndex`, the entity schema `x.json`,
   `createX.json` and `x_index_mapping.json` select every IT named `X…` at a CamelCase boundary:
   `Table` selects `TableResourceIT` and `TableCertificationPropagationIT`, not `TablesFooIT`.
4. **ITs that name the change.** ITs that mention the changed class, directly or through IT
   helpers and the SDK (`AuthBackend` → `TokenRefresher` → `SdkClients`). A changed method counts
   where its class is named too: `TestCaseDeleteResilienceIT` names
   `TableRepository.entitySpecificCleanup`. A class that imports a different class of the same
   simple name doesn't count. A helper most ITs go through (`SdkClients`, the IT bootstrap) is
   followed only through its methods that use the change: if a change breaks it outright, every
   IT fails, so any selection catches that.
5. **Callers' entities.** Production code that calls the changed class adds its entity's ITs:
   `TestCaseRepository` calls `TableRepository`, so the `TestCase…` ITs run. When the diff names
   the changed methods, only callers of those methods (or of the class's methods that call them)
   count.
6. **Unit tests by reference.** `XTest`, plus every unit test that mentions `X`. Past
   `unitTestReferenceCap` users in one module, that module's full suite runs.
7. **Smoke.** Any change to code other than a test class adds the `smoke` set.

When the planner can't place a change, it runs more, never less. The **full suite** — every
merge-queue lane IT on the default engine — runs when:

- a production file no area owns changes (an impact-map gap);
- `sharedInfrastructure` changes: poms, the shaded search clients, the IT bootstrap and
  resources, `BaseEntityIT` / `BaseServiceIT`;
- an area marked `fullSuite` changes: `core`, the entity framework and server wiring every IT
  goes through;
- a helper most ITs use changes and the diff names no changed method;
- the selection already holds more than 60% of the merge-queue ITs.

A full-suite plan can run locally, or in CI on your branch:

```bash
gh workflow run "Integration Tests - MySQL + Elasticsearch" --ref <branch>
make java_affected_run ARGS="--ci-run <run-id> --update-pr"   # records the passed run; runs the rest locally
```

`--ci-run` accepts only a passed run of an integration-test workflow (`maven.ciWorkflows`) on
`HEAD`, and stands in only for the lanes whose jobs (`laneJobs`) ran and passed in that run. A run
whose change detection skipped its lanes still concludes "success", and the Redis workflow has no
rdf lane, so those steps, unit steps and suites such as search-it still run locally.

Each selected IT runs in the failsafe execution CI uses for it, read from
`openmetadata-integration-tests/pom.xml`. Classes tagged `@Tag(TestLane.SERIAL)`, read from
their sources (`sourceTags`), and the classes in `multiNodeTests` and `retryQueueTests` run in the
isolated fork. Classes tagged `@Tag(TestLane.RDF)` run in the rdf lane, which starts Fuseki. A suite names its
classes by path (`tests`) or by tag (`sourceTags`): classes tagged `@Tag(TestLane.SEARCH_CLUSTER)`
run under `-Psearch-it`. Everything else runs in the
parallel lane. Every command names its engine profile (`-Pmysql-elasticsearch` by default),
because a lane run without one executes zero tests and still prints `BUILD SUCCESS`.

What never runs is read from the code too: abstract classes, class-level `@Disabled`, classes a
suite profile's `<excludes>` drops, and classes enabled only by a system property no lane sets
(reported as not run locally). `notRunLocally` names the suites that run elsewhere (JavaUIIT and
scale-it, nightly).

For a `fullSuite` area, the full plan applies the area's engines to every merge-queue IT.
Core changes select both `mysql-elasticsearch` and `postgres-os-redis`. Backend-specific
classes still follow `testEngines`. A focused report shows **INCOMPLETE** when it defers
steps required by a `fullSuite` area. The focused command still exits successfully if its
selected tests pass.

An area's `engines` and the `engineRules` add engines. Postgres SQL runs on
`postgres-opensearch`, DAO changes run on both databases, OpenSearch client code runs on
`postgres-opensearch`, and cache code also runs with Redis (`cache-tests`). `testEngines` routes
a class whose tests all assume one backend: by path pattern, or by an `assumes` regex over the
test source (a class that skips unless `searchType=opensearch` runs on `postgres-opensearch`).
A suite profile picks its backend from `-DdatabaseType`/`-DsearchType` through its `engines`
table.

Every command uses `-am`, so the reactor builds the modules under test from this checkout instead
of resolving them from `~/.m2`. Another checkout can overwrite those jars mid-run, and a stale jar
silently tests old code. Unit steps run `package` because the relocated `es.*`/`os.*` search
clients only exist once `openmetadata-shaded-deps` is packaged. IT steps pass a `-Dtest` filter
that matches nothing, so `-am` doesn't also run every upstream unit suite.

`-am` doesn't refresh generated code. jsonschema2pojo reuses any `javaType` class it finds
already compiled in `openmetadata-spec/target/classes`, so after a pull, merge or branch switch
that changes a schema, an incremental build compiles the old class. The run then tests old
models, or a test that uses the new ones fails to compile. `--run` first cleans each module in
`maven.generatedSources` whose inputs (schemas, the annotator, the poms) are newer than its oldest
generated file. When you run the steps by hand, `make java_affected` prints the clean command.

`--run` clears the report directories before each step and fails a step that ran zero tests or
left a selected class without a report. It refuses to start the ITs while another Testcontainers
stack is running (`--allow-concurrent` overrides), because two stacks rarely fit in Docker's
memory. The summary's step totals are Maven's own counts. The per-class counts in the details
come from the test reports, which can credit a test to the wrong class when classes run
concurrently, and keep only the last run of a nested class that several ITs inherit
(`BaseEntityIT$…`).

## Kinds and packages

A unit test (`*Test`) lives next to the code it tests; an IT (`*IT`) lives in
`openmetadata-integration-tests`. Every IT runs in the lane its class-level `TestLane` constant
picks, never a method tag; `search-it` stays in its nightly
workflow as a temporary exception. Benchmark, scale and load tests never gate a merge and run on
demand (ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane).

Each area names where its ITs live:

- `context`: the bounded context the area belongs to, one of `catalog`, `ingestion`, `lineage`,
  `search`, `governance`, `observability`, `ontology`, `ai`, `feeds`, `alerts`, `identity` and
  `platform`.
- `itPackage`: the area's package below `org.openmetadata.it`, inside its context
  (`catalog.databases`), or a list when the area spans several entity families
  (`messaging-pipelines-storage`: `catalog.topics`, `catalog.pipelines`, `catalog.storage`,
  `catalog.searchindexes`). An area named like its context uses the context's root package
  (`lineage`, `governance`).

To place a new IT, find the area whose `sources` own the code it tests and use that area's
`itPackage`. Migration ITs go in `platform.migration` for now, whatever data they migrate.
`it-harness` has no context and no `itPackage`: its self-tests live next to the harness code.
Classes under `org.openmetadata.it.tests` are legacy and move one context at a time. Selection
still comes from each area's `tests` patterns, not from the package, so a pattern must match a
class in its new package. `--check-map` reports an `itPackage` that is not a Java package inside
its area's `context`.

## What the author adds

The plan is a floor. The author, or the agent writing the change, adds what the plan can't know
about and says why; nothing takes tests out:

```bash
make java_affected_run ARGS='--add-area lineage --add-it TableResourceIT --reason "changes the edge payload lineage reads" --update-pr'
```

`--reason` is required with any `--add-*`, and the details list the additions under it. Pass
them to the run, not only the plan: nothing is saved between the two.
`skills/java-affected-tests` has the ground rules for when to add.

## Changing the map

Whoever adds code or tests owns them in the map, in the same change, before the PR. No CI job
checks it; the author's tools do:

- **`--check-owner <files>`** reports which files no area owns, the glob to add and the area
  that likely owns them (that of the other ITs in an IT's package, or of the code a file
  imports). A Claude Code hook (`.claude/settings.json`) runs it on every Java or schema file an
  agent writes, so the agent fixes the map in the same turn.
- **`--check-branch`** reports what the branch leaves wrong, against `--base`:
  - code or ITs it adds or edits that no area owns;
  - patterns its deletions emptied, or that it adds matching nothing;
  - map rules its edits break.

  Problems already on the base branch aren't the branch's. With `--head <ref>` it checks that
  commit (its files, its map, its diff), which is what a push sends; without it, the working
  tree. It runs on the pushed commit before `git push` and `gh pr create` in two places: a
  Claude Code hook for agents, and the `java-impact-map` pre-push hook for anyone. Uncommitted
  and untracked files don't count either way. `pre-commit install` installs the pre-push hook
  next to the commit hooks; re-run it once if you installed before. `make java_affected` prints
  the same list for the working tree.

The hooks live in `.github/scripts/java_impact_map_hook.sh`. They only run a planner that has
these checks, and step aside when `python3` is missing.

- New code in an owned directory, and a new IT whose name matches an area's pattern, need no edit.
- `make java_affected ARGS=--check-map` and the `java-impact-map` harness check report an IT or a
  production file (under `ownedRoots`) no area owns, an area that names a single test, an
  `itPackage` outside its area's `context`, patterns that match nothing, engines the IT pom lacks, and `generatedSources` paths that no longer
  exist. Until someone assigns an unowned file, a change to it runs the full suite.
- Test patterns without a `/` match the class's simple name (`Search*IT`). Patterns with a `/`
  match its path under `openmetadata-integration-tests/src/test/java`. Source and test globs use
  `fnmatch`, where `*` crosses directories: `…/java/org/openmetadata/*.java` matches every Java
  file below `org/openmetadata/`, not only the ones directly in it.
- To trade recall for time, move code out of `core` or narrow an area's patterns; to trade time
  for recall, add patterns. Check the effect with the planner on real diffs.
- Validate with `python3 -m pytest .github/scripts/test_plan_local_java_tests.py`.

The script holds no repo-specific knowledge beyond these defaults. `maven.lanes` (membership read
from `pomProperties` or a failsafe execution's `pomExecutionIncludes`), `maven.suites` (membership by path, `tests`, or by tag, `sourceTags`),
`maven.unitPhase`, `maven.testSideSources`, `maven.generatedSources`, `maven.ciWorkflows`,
`ownedRoots` and `prHeading` let openmetadata-collate run the same file with its own map. Keep
the two copies identical.
