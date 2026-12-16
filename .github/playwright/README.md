# Playwright CI planning

`playwright-postgresql-e2e.yml` runs on merge-queue, scheduled, and manual events. `pull_request` events run no Playwright: the `playwright-plan` job (no build, no secrets, read-only token, fork PRs included) writes the plan for the PR to its job summary, and you run it locally (see [Local pre-merge runs](#local-pre-merge-runs)). PR-reachable jobs may not write, so the plan is not posted as a comment. Manual runs can opt out of the full suite and can select HTTP/1.1 or HTTP/2.

The manual HTTP/2 benchmark applies to browser/server lanes. Dedicated Airflow shards stay on HTTP/1.1 because the fixture's self-signed browser certificate is not part of generated ingestion workflow configuration.

SSO stays in its dedicated workflow, while knowledge graph and ontology share one RDF workflow and environment. HTTP/2-specific, data-insight application, and nightly specs are explicitly recorded as delegated rather than being silently misclassified as common Chromium coverage.

## Selection by product area

`select_playwright_tests.py` plans a diff (ADR:2026-12-04-playwright-specs-are-selected-by-product-area-and-the-queue-runs-the-plan). `impact-map.json` declares `areas`: each owns repo-relative `sources` globs (Java, ingestion, UI) and `specs` globs relative to the UI root, and names one `smoke` spec. Every runnable spec belongs to exactly one area (a spec in two areas must be listed in `allowMultiArea`); the tests in `test_playwright_ci_planning.py` fail on an orphan spec or a glob that matches nothing, so a new spec has to be placed in an area.

The plan is a ladder in which every rung only adds specs:

1. changed specs run;
2. a changed file an area's `sources` match selects that area's specs;
3. the hand-written `mappings` and the generated import/testId map;
4. a changed `src/**` file selects the areas of the `src/pages/**` files that import it within 4 hops (static and lazy `import()`), which keeps most `components/common/**` changes off the full suite;
5. one smoke spec per area, unless the diff is only runnable specs;
6. **full** when a `sharedInfrastructure` glob matches, a `core` file is not bounded by rung 4 to 1–5 areas whose pages are all owned, a code file under `UNMAPPED_CODE_ROOTS` matches no rung, or the selection exceeds 60% of runnable specs. Canaries are added for unmapped non-code files.

Three rules keep rung 6 for code a spec can see:

- **Ignored files.** A file matching `ignored` in `impact-map.json` — `*.test.ts(x)`, `*.browser.test.tsx`, `src/test/**`, `__mocks__/**`, `*Test.java`, `src/test/java/**`, `*.md`, `docs/**`, `openmetadata-docs/**` — skips every rung: it is never unmapped code, never `core`, and never triggers an area or a canary. A changed Playwright spec still runs itself, and `openmetadata-integration-tests/` is never ignored (its own `mappings` entry covers it). A diff of only ignored files plans smoke.
- **Generated types.** A file under `src/generated/**` whose path starts with a `generatedTypeAreas` key (`entity/services/`, `entity/data/`, `tests/`, `governance/`, …) selects that key's area instead of walking imports as `core`. A generated file no key matches stays `core`. Add a key to route a new schema folder.
- **Ingestion-only diffs.** When every non-ignored code file is under `ingestion/`, each selects `services-ingestion-agents` and the plan is that area plus smoke, never full; the hand mappings for ingestion paths still add their specs. Python reaches a spec outside that lane only through the nightly ingestion runs.

The plan JSON records `areas` (each with the files that selected it), `smoke`, `reason` (naming the rung), `ignoredFiles`, and the files behind a full plan (`sharedInfrastructureFiles`, `unboundedCoreFiles`, `unmappedCodeFiles`). A full plan keeps the set it would otherwise have run as `targetedSelectors`.

The generated map is not committed. `detect-changes` in `reusable-playwright-e2e.yml` runs `generate_playwright_impact_map.py` into `$RUNNER_TEMP`, passes it with `--generated-impact-map`, and uploads it with `selection.json` (what runs) and `plan.json` (the computed plan) as the `playwright-selection` artifact.

### Shadow record: main pushes and the merge queue

The repository does not use the merge queue (no `merge_group` run since 2026-11-03), so the shadow record comes from **pushes to main**. A push plans `github.event.before..HEAD` — `HEAD~1..HEAD` when `before` is the zero SHA or unreachable, full when neither range resolves — and always runs the full suite: `detect-changes` passes `--full-suite true` on push whatever `selection_mode` says. `playwright-summary` downloads `plan.json` from the `playwright-selection` artifact and writes `escapes: [...]` to its job summary — failed spec files outside the plan. Push runs of one branch supersede each other (the reusable's concurrency group cancels in progress), so only completed runs leave a record.

`merge_group`, if the queue is turned back on, plans from the candidate diff (`base_sha..head`). The repository variable `PLAYWRIGHT_SELECTION` sets the reusable's `selection_mode`:

- `shadow` (default, variable unset): the queue still runs the full suite and records the plan and escapes as push does.
- `enforce`: the queue runs the plan. It is not wired to push; that is a later decision, once the push record shows no escapes.

Flip it with `gh variable set PLAYWRIGHT_SELECTION --body enforce` once the shadow summaries show no escapes, and back with `--body shadow`. `schedule` and `workflow_dispatch` with `full_suite` always run the full suite without a plan.

`python3 .github/scripts/replay_playwright_selection.py -n 60` replays the last 60 merges to main and prints each one's tier, areas and selected count, and the reasons for full; run it weekly to see where the map needs work.

`python3 .github/scripts/report_playwright_selection.py --since <date>` reads what shadow mode actually recorded: for every completed `merge_group` run and main `push` run since the date, the plan's tier and size, the failed spec files and the escapes. It reads each failed run's shard results itself, so it does not depend on the in-run summary step. A run that failed before any test ran (an environment setup failure) shows 0 failed specs; a failed run whose results have expired (1 day on push, 3 in the queue) shows `results expired` and counts as unread, not clean, so run the report within three days of the runs it judges. Before flipping to `enforce`, check every escape it lists against the run's base: a spec already broken on main is not a selection miss.

## Local pre-merge runs

PR checks run unit tests only; Playwright runs in the merge queue. Before requesting review, run the specs the PR impacts on your machine against a local stack (`./docker/run_local_docker.sh -m ui -d mysql`):

```bash
make playwright_affected                                         # list impacted specs + the exact command
make playwright_affected_run                                     # run them, write playwright/output/local-pr-results.md
make playwright_affected_run ARGS="--update-pr --workers=2"      # also upsert the block in the PR body (needs gh)
```

`.github/scripts/plan_local_playwright.py` diffs the branch against `origin/main` (`--base` to change it; includes uncommitted and untracked files), generates the import/testId map into a temporary directory as CI does, and feeds both to `select_playwright_tests.py` as a `pull_request` event, so the local plan is the CI plan. Delegated specs stay with their dedicated workflows.

When CI would run the full suite, the local plan runs the targeted set plus one canary per project, prints why, and lists unmapped files as impact-map gaps. Close a gap by adding the path to an area rather than running the full suite locally.

The command passes spec files without `--project`, so Playwright routes each file to every project that claims it, as a normal local run does. Flags passed through `ARGS` that the script does not recognise (`--workers`, `--headed`, `--debug`) are forwarded to `npx playwright test`. Like every CI lane, the run sets `PLAYWRIGHT_IS_OSS=true` unless you export it yourself; without it `auth.setup.ts` calls the Collate-only ingestion-runner API and fails before any spec runs. The results block, delimited by `<!-- local-playwright-results:start/end -->` under "Playwright (UI) tests" in the PR template, records the tested commit, a warning for uncommitted changes, totals, and a per-spec table; selected specs that produced no results are listed as "not run" and mark the run as failed.

## Duration-balanced plans

`build_playwright_shards.py` discovers stable Playwright test IDs and assigns hook-inclusive p75 duration from the latest three successful full runs. It uses longest-processing-time-first balancing and computes the common shard count as:

```text
ceil(total weighted worker time / (3 workers * 21 minutes * 0.85))
```

The common matrix is bounded to 5–24 runners and uses a 21-minute allocation budget. Dedicated lanes use a 20-minute allocation budget. The common lane previously sat a minute below the dedicated lanes, but the chromium suite outgrew what 24 runners could hold at 19 minutes, so full-mode planning aborted outright; 21 minutes restores headroom while staying inside the `timeout` wrapper around `npx playwright test` (in `reusable-playwright-e2e.yml`) and the `playwright-ci` job clock. Note that the allocation budget bounds a whole *shard*, whereas the strict 20-minute ceiling below bounds a single *atomic unit*, so the two are independent. Planner weights use the hook-inclusive observed duration, including retries. Only an exact stable test ID explicitly reported as skipped may retain a zero weight; every other zero-duration observation and every unseen test uses the conservative fallback, and zero weights never transfer through the file/title identity fallback. The versioned bootstrap baseline uses stable expected and skipped observations from the coverage-complete but failed full run `29984209316`, while unexpected and flaky tests retain their prior duration weights from run `29980474263`. It is bootstrap data, not a fabricated successful history; normal planning still uses p75 from the latest three successful full runs when those artifacts exist. This keeps expensive internally parallel suites together instead of multiplying their shared setup across runners. Serial/global behavior stays in one-worker lanes. Large suites listed in `AUDITED_PARALLEL_SUITES` are split at test granularity only after confirming that they are not serial and do not depend on earlier tests. The planner fails when any remaining atomic unit or bounded lane exceeds the 20-minute ceiling.

The `Basic` and `chromium` projects share that common 24-runner cap and are balanced together; they are not separate pools of standard hosted runners. Isolated ingestion, reindex, search-RBAC, and global-state lanes are additional because they cannot safely share mutable server state with the common matrix. The global-state lane runs one worker and also carries the domain-isolation and search-nightly suites, which are too short to justify their own runner; search-RBAC stays separate because it enables RBAC from a setup project rather than inside its spec.

The `@ingestion` project is excluded from common Chromium only when the dynamic planner is active. Its source-matched Airflow image is restored only for ingestion shards, so other workflows that invoke the regular Chromium project keep their existing behavior.

## Visual and RDF lanes

Two lanes run a whole project on one shard and are switched on by their own path filters in `check-changes` (always on for manual and nightly runs), not by spec impact:

- `visual` is off on every event; `check-changes` sets it to `'false'` (ADR:2026-11-19-the-playwright-visual-lane-is-off-until-baselines-are-checked-before-merge). When on, it runs `visual-regression` against its own MySQL environment seeded from scratch — the environment its baselines were captured on — reusing the shared distribution and ingestion image, and renders inside `mcr.microsoft.com/playwright:v1.65.1-jammy` for the same reason. It always renders the regular UI bundle: `build-visual-ui` builds it, and the shard serves it with `.github/scripts/serve_playwright_ui.cjs` in front of the shared server (which proxies `/api`) and points `PLAYWRIGHT_TEST_BASE_URL` there. The shared distribution carries the coarse bundle by default, which folds lazy pages into the eager chunk, so their CSS loads before the global CSS and ties between equally specific rules resolve differently from production (the settings page header loses 4px; the explore page loses its fixed height).
- `rdf` runs `Knowledge Graph` against its own Postgres + Fuseki environment with RDF enabled and seeded from scratch, reusing the shared distribution and ingestion image.

Both are shards of the same run, so they count toward `playwright-summary`. Neither runs on `protocol=h2` (their Docker servers are plain HTTP), and `visual` renders the regular bundle whatever `coarse_bundle` is (ADR:2026-10-23-playwright-visual-and-rdf-are-blocking-lanes-on-the-regular-bundle).

## Entity matrix

Specs that repeat the same scenarios for every entity type (Entity, Lineage, Custom Properties, Explore right panel, service pages, …) wrap the generating collection in `pickEntityMatrix` from `playwright/utils/entityMatrix.ts`. Pull request and merge-queue runs (`entity_matrix=representative` from `select_playwright_tests.py`) generate those tests for one representative entity only — Table for data assets, Database Service for services. The nightly schedule and manual dispatches run the full matrix, as do local runs. A spec changed directly in the pull request keeps its full matrix so the edit is validated against every entity before it merges. Test titles do not depend on the selected set, so stable IDs and timing history are shared between both modes.

## Golden fixture

The preparation job runs migrations, sample ingestion, reindexing, authentication setup, and shared entity prerequisites once. The fixture manifest records the source commit, schema hash, seed hash/version, Playwright-state hash, the database it was seeded on with its database and search image digests, search cluster alias, and the ingestion image ID. The `database` input picks the stack: `postgresql` pairs PostgreSQL with OpenSearch, `mysql` pairs MySQL with Elasticsearch, both described in `.github/scripts/playwright_fixture_profile.sh`. The fixture cache key carries the database, and the validator and shard launcher reject a fixture seeded on a different one. Each shard validates the manifest, extracts database/search/auth state under `/dev/shm`, verifies the seeded search indexes, and starts the built OpenMetadata distribution directly on the host with the recorded alias. The pre-seeded response manifest keeps the randomly named shared entities stable across the fixture builder and shard processes.

The Airflow ingestion image is restored or built once by its own `prepare-ingestion-image` job, alongside `build`. A fixture rebuild loads that image (`OM_INGESTION_IMAGE_PRELOADED=true` makes `run_local_docker` skip building it) and still seeds from scratch whenever any fixture input changes; the Airflow shards load the same image.

Standard shards do not build Docker images, run migrations, start Airflow, ingest sample data, reindex, repeat authentication, or recreate shared entity prerequisites. Database durability is disabled for the disposable clone, the search engine uses a 2 GiB heap and zero replicas, and routine logs are bounded.

## Measurements and gates

Every shard publishes stable-ID timing, retries/outcome, request totals and bytes, application boot count, hot API endpoints, and phase timing. E2E builds give the single HTML entry bundle an `app-entry-*.js` name so manual runtime and schema chunks cannot be mistaken for entry requests. The CI-only application entry emits one same-origin diagnostic request on every application boot and marks the first request in each page session as a new UI scenario; session storage persists the scenario marker across reloads. The performance gate therefore measures at most one application boot per UI scenario while retaining entry requests and boots per test attempt as observations. A measurement-integrity gate requires boot diagnostics to cover every UI scenario and every server-visible entry request; boot counts may exceed entry requests because the browser or service worker can serve a cached entry. Full runs fail on missing/duplicate IDs and blocking setup, execution, upload, stability, static-request, or measurement-integrity targets. Common-shard skew, total requests per attempt, and application boots per UI scenario remain explicit convergence targets: their original booleans and aggregate `targetsMet` result stay strict, while unmet values are reported as non-blocking warnings during the optimization rollout. The merged report artifact includes the reusable timing history and performance/coverage summaries.

Use `workflow_dispatch` on the same commit for baseline comparisons:

- `coarse_bundle=false` versus `coarse_bundle=true`
- `protocol=http` versus `protocol=h2`

The local cold-shell bundle benchmark on the same source tree reduced static requests from 144 to 22 (84.7%) and median DOM-content-loaded time from 109 ms to 57 ms (47.7%). The first hosted fixture smoke exposed a circular chunk-initialization failure before React mounted; that is fixed and the CI-only coarse bundle is now the default. It renders some pages differently from production, so the visual lane serves the regular bundle instead (see Visual and RDF lanes). HTTP/2 is opt-in until hosted runs establish its result. Keep a variant enabled only after three consecutive full runs meet the thresholds in `evaluate_playwright_performance.py`.
