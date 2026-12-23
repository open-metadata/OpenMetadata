# The dbt Cloud E2E suite builds a project kept on a branch of open-metadata/dbt-redshift

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Ingestion (OpenMetadata)
- **Guard:** `ingestion/tests/cli_e2e_v2/dbt_cloud` (fails when the branch and `dbt_redshift/project` disagree), `meta/test_dbt_cloud_cases.py`
- **Related:** open-metadata/openmetadata-collate#8873, ADR:2026-10-29-dbt-cloud-multi-job-artifacts-merge-per-environment

## Context
The dbt Cloud suite needs dbt Cloud to build a project it controls. dbt Cloud only clones a git
repository through its GitHub app or a deploy key. The app is not installed on
open-metadata/OpenMetadata (creating the repository link fails on its webhook), adding a deploy key
there is a security change to the main repository, and a plain HTTPS URL is refused.

## Decision
1. The test project lives in `cli-e2e-v2/e2e_shop` on the `cli-e2e-v2` branch of
   open-metadata/dbt-redshift, which the app already reaches. It is `dbt_redshift/project/` with the
   owned schema and owners read from `DBT_E2E_SCHEMA`, `DBT_E2E_MODEL_OWNER` and
   `DBT_E2E_FALLBACK_OWNER`. The branch is never merged into that repository's `main`.
2. Those are dbt Cloud environment variables set per job, not `--vars`, because dbt Cloud's docs
   generation takes no arguments and must render the same names.
3. The environment runs dbt Cloud's `latest` track, what its users run, so a manifest version the
   lock's artifact parser cannot read fails the suite.

## Consequences
A change to `dbt_redshift/project/` must be made on the branch too, or the dbt Cloud suite fails
its shared expectations. The suite cannot run where the app cannot reach that repository.
Revisit if the dbt Cloud app is installed on open-metadata/OpenMetadata: the project can then be
read from this repository and the copy removed.
