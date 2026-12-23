# A `Tier.<name>` DAG tag sets the Airflow pipeline's Tier, patched after the pipeline exists

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Airflow connector maintainers
- **Guard:** `ingestion/tests/unit/ingestion/source/pipeline/airflow/test_airflow.py` (the `*tier*` tests) and
  `test_airflowapi.py` (`TestDagTierFromApi`)
- **Related:** ADR:2026-11-02-run-changing-dashboard-custom-properties-are-patched-after-the-dashboard

## Context

Teams that keep metadata in code want a pipeline's Tier to come from the DAG, as dbt's
`meta.openmetadata.tier` does for tables. Airflow gives a DAG nothing but its tags, and the connector
ingested every tag under the `AirflowTags` classification, so a Tier could only be set by hand.

Sending the Tier in the pipeline's create request does not work: a PUT merges its tags into the
stored ones, and Tier is mutually exclusive, so once the DAG's Tier differs from the stored one the
server rejects the whole request and the pipeline stops updating.

## Decision

- A DAG tag `Tier.<name>` whose Tier exists sets the pipeline's Tier, on both the database and
  the REST API (including MWAA) connections (`DagTierMixin`). The classification is matched
  case-insensitively; the Tier name is looked up as written, since the server may match names
  case-sensitively, and the label carries the server's FQN. It is not also ingested as an Airflow
  tag. A tag naming a Tier that does not exist stays an Airflow tag. A DAG declaring more than one
  Tier sets none and logs a warning.
- The Tier is applied by the pipeline topology's `yield_pipeline_tier` stage, after the pipeline
  exists, as a `PatchRequest` whose tags are the stored ones with the Tier swapped. Only
  classification labels count as a Tier: a glossary term under a glossary named `Tier` is kept.
  The pipeline is read with its tasks, because the patch sorts them and would otherwise empty them.
- The DAG's Tier replaces any Tier already stored, including one set in the UI, whatever the
  workflow's `overrideMetadata` setting. The patch itself is sent with `override_metadata=True`,
  without which the patch layer keeps only `add` ops on tags and drops the swap. This matches dbt, whose tier replaces a table's stored one (the server merges
  a dbt data model's tags with incoming precedence), so code stays the source of truth for Tier.
- It follows `includeTags`.

## Consequences

- Removing the tag from the DAG leaves the Tier in place; it is removed in the UI or API.
- A Tier set in the UI on a pipeline whose DAG declares one is reverted on the next run, with no
  opt-out. For existing users whose DAGs already carry a `Tier.<name>` tag this is a behaviour
  change.
- A pipeline ingested before this change keeps its `AirflowTags."Tier.<name>"` label next to the
  real Tier, because a PUT merges tags and never removes one. It is removed in the UI or API.
- The pipeline is written before this stage runs, so a new DAG gets its Tier on its first run.
- Each DAG that declares a Tier costs one extra read per run, and a patch only when the Tier
  changes. Tier lookups are cached per run, in an LRU of 256 names; a failed lookup is not cached,
  so the next DAG retries it, and its tag stays an Airflow tag meanwhile.
- Another pipeline connector can declare a Tier by overriding `yield_pipeline_tier`.
