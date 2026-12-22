# Power BI semantic model lifecycle uses completed refresh history

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial); v2 2026-12-18 (a read the identity has no access to stays out of the run summary)
- **Deciders:** PR author, following the requested lifecycle mapping
- **Guard:** `test_powerbi_refresh_history.py`
- **Related:** open-metadata/openmetadata-collate#8140, open-metadata/openmetadata-collate#9523, ADR:2026-11-03-source-lifecycle-merges-earliest-creation-and-latest-activity

## Context

Power BI refresh history includes successful, failed and in-progress attempts. A successful
completion records when a semantic model's data was refreshed. Its configured schedule describes
future intent, and downstream dashboards and charts have their own refresh behavior.

Not every model has history the connector can read. Power BI answers HTTP 415 for a model that
queries its source directly (DirectQuery), which is never refreshed. Admin APIs also list
workspaces the ingestion identity is not a member of, and there the history endpoint answers
HTTP 404 for every model.

## Decision

When ingesting a Power BI Service semantic model, read one refresh history window of up to 60
entries, matching the endpoint's documented default. Use the latest valid, timezone-aware
`Completed.endTime` as `lifeCycle.updated.timestamp` in UTC epoch milliseconds.

Do not request history for a model that the workspace listing marks `isRefreshable: false`, or
whose `contentProviderType` ends in `DirectQueryMode`; the admin scan carries only the latter.
Power BI answers the history call for composite and push models, so they are read.

Power BI throttles requests per identity. Give the optional history call zero application retries
and skip remaining history reads when the API returns HTTP 429. This keeps enrichment from adding
retry waits per dataset on a throttled run. A subsequent ingestion run can collect history again.
[Power BI throttling](https://learn.microsoft.com/en-us/rest/api/power-bi/#throttling)

With admin APIs, an HTTP 404 in a workspace with no successful history read in the run skips the
history reads for the rest of that workspace's models. Once a read in the workspace succeeds, a
404 concerns only its own model. The client remembers this for at most 1,000 workspaces, which
bounds memory on large tenants without changing the outcome: workspaces are read one at a time, so
the workspace being read is never the one dropped.

If history is unavailable or has no valid successful completion, emit no update observation.
The shared lifecycle merge preserves a newer stored observation across repeated ingestion.
Each kind of read failure (throttling, missing permission, unreachable workspace, unavailable
API) adds one warning to the run summary per run, and the log names every affected model. An
HTTP 415 is logged at debug level and is not reported as a failure.

## Consequences

The source update time reflects a verified refresh in the history available to the connector.
Dataset Write permission is required to read history, and Power BI excludes OneDrive refreshes
from this endpoint. Enabled data model ingestion adds one bounded history lookup per ingested
semantic model that keeps refresh history; in admin mode, a workspace the identity cannot reach
costs one lookup. [Power BI refresh history API](https://learn.microsoft.com/en-us/rest/api/power-bi/datasets/get-refresh-history-in-group)

A DirectQuery model that carries neither field is still read once, and its HTTP 415 stays at
debug level.

## Amendment (v2, 2026-12-18)

Every warning logged during a run is counted in its summary, so the log line for each failed read
already put one summary warning per affected model there; the per-kind entry is removed. A read the
identity has no access to, HTTP 401 or 403 or, with admin APIs, the HTTP 404 of a workspace it is
not a member of, is logged at info level and adds no summary warning. It repeats on every run for an
identity given no access to history while the rest of the metadata ingests, and it failed the CLI
E2E suite, which requires a run without warnings. Throttling, server and transport failures and
unexpected responses are still logged as warnings and counted. HTTP 415 stays at debug level.
