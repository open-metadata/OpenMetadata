# Power BI semantic model lifecycle uses completed refresh history

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** PR author, following the requested lifecycle mapping
- **Guard:** `test_powerbi_refresh_history.py`
- **Related:** open-metadata/openmetadata-collate#8140, open-metadata/openmetadata-collate#9523, ADR:2026-11-03-source-lifecycle-merges-earliest-creation-and-latest-activity

## Context

Power BI refresh history includes successful, failed and in-progress attempts. A successful
completion records when a semantic model's data was refreshed. Its configured schedule describes
future intent, and downstream dashboards and charts have their own refresh behavior.

## Decision

When ingesting a Power BI Service semantic model, read one refresh history window of up to 60
entries, matching the endpoint's documented default. Allow at most two application retries with
six seconds of total backoff so optional enrichment cannot inherit the connector's much larger
retry budget. Use the latest valid, timezone-aware `Completed.endTime` as
`lifeCycle.updated.timestamp` in UTC epoch milliseconds.

If history is unavailable or has no valid successful completion, emit no update observation.
The shared lifecycle merge preserves a newer stored observation across repeated ingestion.

## Consequences

The source update time reflects a verified refresh in the history available to the connector.
Dataset Write permission is required to read history, and Power BI excludes OneDrive refreshes
from this endpoint. Enabled data model ingestion adds one bounded history lookup per ingested
semantic model. [Power BI refresh history API](https://learn.microsoft.com/en-us/rest/api/power-bi/datasets/get-refresh-history-in-group)
