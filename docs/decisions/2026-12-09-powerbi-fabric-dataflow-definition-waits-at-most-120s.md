# Power BI waits at most 120 s for a Fabric dataflow definition, then ingests the dataflow without table lineage

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** ulixius9
- **Guard:** `test_fetch_dataflow_definition_gives_up_after_timeout` in `ingestion/tests/unit/ingestion/source/dashboard/powerbi/test_powerbi_client.py`
- **Related:** open-metadata/OpenMetadata#40056, `FABRIC_OPERATION_TIMEOUT_SECONDS` in `ingestion/src/metadata/ingestion/source/dashboard/powerbi/client.py`

## Context

A Dataflow Gen2 (CI/CD) definition is read through the Fabric `getDefinition` API, which may answer
202 and hand out a long-running operation to poll. Fabric sets the poll interval through `Retry-After`
(typically 20–30 s) and gives no upper bound. Definitions are read one dataflow after another, so a
poll budget counted in attempts lets a slow or stuck operation stall a scan for minutes per dataflow.
Without the definition the dataflow is still ingested; only its table-to-dataflow lineage is missing.

## Decision

Polling one operation stops after 120 s of wall-clock time. Each sleep is `Retry-After` (2 s when absent)
capped at the time left. The Fabric REST client retries 429 at most 3 times with a 10 s base wait
(10 + 20 + 30 s), instead of the Power BI client's 100 retries, so a throttled call stays near the
same budget. On timeout the connector logs a warning naming the required Fabric access and ingests
the dataflow without table lineage.

## Consequences

A dataflow whose definition takes longer than 120 s to export loses its table lineage for that run;
the next run tries again. The worst-case stall per Gen2 dataflow is bounded at roughly two minutes
plus the 429 retries of the calls made within it.
