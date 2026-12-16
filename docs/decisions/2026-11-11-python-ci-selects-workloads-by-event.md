# Python CI selects workloads by event and shares preparation across runners

- **Status:** Accepted
- **Revisions:** v1 2026-11-11 (initial); v2 2026-11-20 (entrypoint ownership); v3 2026-11-23 (runner consolidation); v4 2026-11-25 (single PR Python job); v5 2026-11-26 (nightly selection and reporting); v6 2026-11-26 (native PR Python check); v7 2026-11-27 (nightly alerts go to the failing job's owner); v8 2026-11-27 (shared status gate); v9 2026-11-30 (nightly v2 connector E2E); v10 2026-12-02 (Java Sonar removed); v11 2026-12-07 (v2 is the nightly connector suite); v12 2026-12-16 (Airflow API lock check)
- **Deciders:** Pablo Takara
- **Guard:** reviewer; `actionlint`; `ingestion/tests/cli_e2e_v2/meta/test_ci_workflow.py`
- **Related:** ADR:2026-11-09-python-classification-models-use-explicit-profiles-and-caches; https://github.com/open-metadata/OpenMetadata/issues/35889; https://github.com/open-metadata/OpenMetadata/pull/37562; https://github.com/open-metadata/OpenMetadata/pull/38105

## Context

Repeating the full Python compatibility matrix on every PR increases feedback time. Separate
integration and connector workflows also repeat backend builds, model preparation and Python
unit/integration suites. Connector E2E has its own environment, credentials and concurrency
requirements, so it remains a separate reusable runner.

## Decision

This record supersedes the earlier classification-model record's requirement that Python test
matrices remain unchanged. Its locked-profile, generation, model-selection, archive-integrity,
cache-identity, setup-ordering and warming decisions, including its amendments, remain in force.
Only CI workload selection and shared preparation ownership change here.

`tool.openmetadata.python-environments.supported-python` in `ingestion/pyproject.toml` remains
the source of supported interpreters. Selection reads it without importing ingestion or Nox and
uses numeric minimum/maximum versions rather than list order or separate version declarations.

For relevant changes, select these workloads:

| Event | Unit tests | MySQL/PostgreSQL integration tests | Legacy connector E2E | Operator image smoke test |
| --- | --- | --- | --- | --- |
| Pull request | Highest supported Python | Skipped | Skipped | Skipped |
| Merge queue | Highest supported Python | Highest supported Python | Skipped | Skipped |
| Nightly | Full supported matrix | Full supported matrix | Highest supported Python | Highest supported Python |

Formatting, lint and type checks share one job on the lowest supported Python, with separate
steps and isolated tool environments. Both modes share Python and pinned uv setup. Formatting/lint
uses the style profile; native libraries, ANTLR, generated models and application dependencies are
prepared only for type checks. Airflow API changes alone select formatting/lint without ingestion
type checks. Ruff runs before type prerequisites are installed, so formatting/lint failures stop
the job before application preparation. Nox prepares each selected tool profile when its check
runs; CI does not preinstall it. Static-check logs are uploaded only for a failed type-check step
with an available log, and upload failures do not alter the check result. Ruff targets Python 3.10
independently of its host interpreter.

PR and merge-queue Airflow API tests are selected only by changes to the API module or its composite
action. Shared SDK, schema, backend and tooling changes are covered by the full nightly API run.
Backend-only paths select Python workloads in the merge queue. PRs select ingestion workloads
from Python paths, including model-generation inputs and shared Python build tools.

`ci-pr.yml`, `ci-merge-queue.yml` and `ci-nightly.yml` own their respective triggers, workload
selection, Python matrices, dependencies, permissions and required `py-tests-status` check.
Unit and Airflow API suites are composite actions (`python-unit`, `python-airflow-apis`) that
run on the caller's checkout; each entrypoint owns the job, checkout and source revision. In
`ci-pr.yml`, static checks, unit tests and Airflow API tests run as conditional steps of one
`python` job, and later suites still run after an earlier step fails. That job runs for every
non-draft PR, verifies the selected step results in a final step and publishes `py-checkstyle`
and, only when the Airflow API step ran, `airflow-apis` through the Checks API. Fork PRs receive
a read-only token, so they skip that publishing. The required `py-tests-status` stays a small job
that checks the `python` job and its verification result on every non-draft PR, including forks.
It is never skipped by `if`, because a skipped job reports success and would override a failing
check of the same name. Merge-queue and nightly
keep separate jobs. The nightly entrypoint enables tooling checks on its highest Python version
through the unit action's `run-tooling-tests` input. Shared
backend construction uses a complete reusable job. Merge-queue and nightly aggregate jobs run on `ubuntu-slim`, verify
the selected results without checking out the repository, and retain the required
`py-tests-status` aggregate check. Other Python CI jobs run on `ubuntu-latest`. Playwright
workflows and their cache warmer also use `ubuntu-latest`, with Chromium apt caches keyed by Ubuntu release.

Nightly connector and operator image tests share one ingestion image built at the tested revision, in parallel with
backend and classification preparation. Consumers verify its revision and dependency selection
before using the existing image preload path. The v2 connector workflow shares both backend
and ingestion builds within its run. Reusable connector callers can retain per-runner builds.

Stack startup does not prepare or modify host Python environments. Python integration, connector,
and operator jobs explicitly prepare their locked profile after startup; browser jobs use container
ingestion without host Python dependencies. Classification models are verified during Python
preparation. Nox still prepares the selected profile before tests.
The diagnostics action collects evidence before workflow-owned teardown and does not stop services
or delete local data. Test results retain JUnit and outcome metadata;
raw test logs are uploaded for
unsuccessful tests, and coverage text is rendered once centrally in CI.

The nightly runs at 01:00 UTC; the v2 connector workflow runs at 02:00 UTC (see the nightly v2 connector E2E amendment). Manual dispatch runs the selected entrypoint's workloads,
bypassing path filtering without simulating a merge-group commit. CI helper, Python tooling and
offline E2E framework meta-tests run only in scheduled and manual nightly workloads,
once on the highest supported interpreter. They are distinct from connector E2E execution;
their failures still fail the nightly status and trigger its Slack notification.

Prepare classification models inside the PR unit runner, restoring immutable default-branch
cache entries and preparing misses without an artifact round trip. Queue and nightly retain
one shared producer and an uncompressed, one-day `classification-models` artifact for their
multiple consumers. Its name and cache identities are unchanged. Only the default-branch warmer
saves persistent model caches. Consumer jobs retain read-only cache access and import archives
before the final classification profile synchronization and verification. Local preparation
reuses the runner's installed uv.

Build one backend image per selected integration/nightly run. Integration, API and connector
runners load the same `ci-backend-image` artifact, verify its source revision, and reuse
it for both migration and server containers. Server startup skips Maven and backend image builds.
Unit tests run once per selected interpreter, independently of the integration database matrix.
Static checks run once on the minimum interpreter.

`reusable-py-cli-e2e-tests.yml` contains only connector E2E jobs. Preserve the 17 legacy connector lanes,
their test environment, cloud authentication, diagnostics and Snowflake concurrency with
V2. The default connector list lives in `ci-nightly.yml`; manual nightly runs may override it with
a JSON array. The V2 entrypoint validates its connector selection before building images
and calls the same reusable runner with `test-suite: v2`, without collecting coverage during
stabilization. Both suites use the highest supported interpreter and Nox's `cli-e2e` session,
with shared reporting, failure diagnostics, a 90-minute job limit and stack teardown. V2 retains
its contract checks and connector worker counts. Connector migration remains a separate change.

The operator image build and sample-data smoke test runs only through `ci-nightly`, including
manual nightly dispatches, on the highest supported Python with a 90-minute job limit. It reuses the shared backend and
ingestion images for stack startup, then builds its own `ingestion-base` image and runs ingestion
twice to validate sample data and stable entity IDs. Its result participates in the nightly gate
and failure notification. Image packaging failures may therefore merge before the next nightly.

Selected jobs must succeed; unexpected failures and skips fail the required status. Scheduled
and manual nightly failures notify ingestion Slack and mention `onduty-integrations`; successful
or cancelled runs and PR/merge-queue modes stay silent. Preserve unit, integration and connector
coverage and JUnit results, combining them after the test workflows finish before publishing to Sonar
on main. Use distinct connector coverage and result names to avoid overwriting other lanes.
PR, queue and manual nightly runs outside main disable coverage instrumentation. On main, nightly collects coverage from the lowest
Python unit runner, the lowest Python MySQL integration shards, and the legacy connector runners;
the remaining compatibility jobs still publish JUnit results without collecting coverage.

## Consequences

PRs avoid integration infrastructure and the full compatibility matrix. Merge queue still gates
on both integration databases at the highest supported version; failures specific to lower
supported versions surface in nightly runs. E2E meta-suite runtime stays out of PR and merge-queue
checks; framework regressions may therefore remain undetected until nightly. Connector E2E runs
once per connector, rather than across the Python/database matrix, and still requires isolated
server environments.

Shared preparation removes repeated model preparation and backend builds. A preparation failure
blocks its consumers and fails the required status. Manual dispatch validates the workloads;
hosted merge-group events are still needed to validate merge commits and base-SHA path filtering.

## Amendment: nightly selection and reporting (2026-11-26)

The scheduled run selects all Java and Python workloads. Manual runs can select `all`, `java`,
`python`, or `connectors`. The Python selection includes connector E2E. The connector selection
runs connector E2E and its image and model preparation with coverage disabled. Java and Python
Sonar publication is restricted to `main`.

One final nightly job verifies the selected results and writes a workflow summary. On a failure it
posts the failed and incomplete jobs to Slack with a link to the run. The nightly alerts amendment
below says where each alert goes.

## Amendment: native PR Python check (2026-11-26)

The PR job runs the selected suites and verifies their outcomes under the required
`py-tests-status` name. Static checks and Airflow APIs report as steps within the job. GitHub
publishes the native job result for both same-repository and fork PRs.

The job uses a fixed `ubuntu-latest` runner. Checkout and suites run only after successful
planning selects them. The final verification step also runs on planner failures and empty
selections.

## Amendment: nightly alerts go to the failing job's owner (2026-11-27)

This replaces the rule in the Decision above that scheduled and manual nightly failures notify
ingestion Slack and mention `onduty-integrations`. Each nightly alert now goes to the team that
owns the job that failed, and `.github/scripts/nightly_summary.py` lists those owners. Python and
ingestion jobs post to the ingestion channel and mention `onduty-integrations`. The backend image,
the Java integration runtime and tests, and Java Sonar post to `#ci-cleanup` and mention
`onduty-platform`. A job skipped because an upstream job failed is listed in the upstream owner's
alert, so a backend failure never mentions the ingestion team. A Java Sonar failure on its own is
reported without a mention. Successful or cancelled runs and PR and merge-queue runs stay silent,
as before.

## Amendment: shared status gate (2026-11-27)

Both `py-tests-status` jobs verify their results through `ci-status-gate`, under
ADR:2026-11-27-ci-components-share-one-status-gate-that-always-runs. The merge-queue job checks out
only that action. The PR job's checkout now always runs: it fetches the repository when a suite is
selected, and only the gate action otherwise, including after a planner failure. Suites still run
only after successful planning selects them.

## Amendment: nightly v2 connector E2E (2026-11-30)

`py-cli-e2e-tests-v2.yml` runs on a 02:00 UTC schedule on `main`, an hour after
`ci-nightly`, as well as on manual dispatch. Scheduled runs use its default connector list. A
connector migrated to v2 stays in both suites until its scheduled v2 runs pass for the agreed
stability window; only then is it removed from `ci-nightly.yml`'s default list. Graduation needs
that run history, which manual dispatch did not produce. The offset spreads load on sources the
suites share; Snowflake jobs stay serialized by the shared concurrency group. The v2 run reports
through its own workflow status and does not join the nightly gate or its Slack notification
during stabilization. Release-branch scheduling is a separate change.

## Amendment: Java Sonar removed (2026-12-02)

The nightly no longer runs Java Sonar analysis (ADR:2026-12-02-java-sonar-analysis-no-longer-runs-in-ci),
so the rule above that a Java Sonar failure on its own is reported without a mention no longer
applies. Every nightly alert mentions the owning team's on-duty group.

## Amendment: v2 is the nightly connector suite (2026-12-07)

`ci-nightly.yml`'s connector job now runs the v2 suite on v2's 13 connectors, so v2 joins the
nightly gate, its Slack alert and connector coverage, replacing the per-connector stability rule
above. The legacy suite moves to `py-cli-e2e-tests-v1.yml` at 02:00 UTC on all 17 v1 connectors,
reporting through its own workflow status without coverage. Athena, QuickSight, Datalake S3 and
BigQuery multiple-project have no v2 suite yet, so v1 is the only nightly coverage they have; v1
is removed once they move to v2. Snowflake and Tableau jobs stay serialized across the two
workflows by the shared concurrency groups.

## Amendment: Airflow API lock validation (2026-12-16)

PR and merge-queue CI select `airflow-api-lock` when ingestion or Airflow API dependency
metadata, the Airflow API lock, or its uv tooling changes. The path filter in
`.github/ci/paths.yml` selects this check independently of `airflow-apis`, which retains
its API-module and composite-action paths. The lock-check runners check out the workflow's
`github.sha` and use the repository's pinned uv. Manual Python runs select both workloads.

A failed lock check fails `py-tests-status` and skips the selected Airflow API suite.
This is an exception to the suite independence described above. The API test command
requires the same fresh lock, so the early check avoids starting a backend and generating
models before hitting the same failure. Static checks and ingestion unit tests remain
independent of the lock check.

PR CI publishes the result as `airflow-api-lock-<run_id>-<run_attempt>` containing
`airflow-api-lock.json`. Its fields are `status` (`current`, `stale`, or `error`),
`changes` (up to 30 printable ASCII lines of 300 characters each), and `omitted`
(the count of additional changes). The publisher accepts reports up to 16 KiB.

The `workflow_run` publisher runs default-branch code and reads the report as data.
It updates one comment per matching open PR, including forks, after checking the current
head and the run ID and attempt on any existing comment. A stale report creates or
updates the comment, a current report clears the stale result in place, and resolver
errors stay in the CI diagnostics. The producer and publisher can run from different
revisions, so changes to the report contract need to keep those revisions compatible.
