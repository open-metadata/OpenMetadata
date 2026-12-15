# Superset dashboard descriptions come from the export bundle, and a refused export stops exporting for the run

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Sai Harsha Vinay Kudikala
- **Guard:** `test_export_permission_failure_disables_further_calls`,
  `test_export_unauthorized_disables_further_calls`,
  `test_export_other_failures_do_not_disable_further_calls`,
  `test_export_bundle_multiline_description`,
  `test_export_bundle_corrupt_zip_degrades_to_none`
- **Related:** #40658, #40691

## Context

Superset dashboards were ingested without descriptions in both sources, while charts and
data models kept theirs. The DB source can read `d.description` directly. The REST API
does not return a dashboard description at all; only the dashboard export bundle
(`dashboards/*.yaml` under the timestamped export root) carries it. Export needs the
`can_export` permission, which an ingestion user may not have.

## Decision

- The API source reads a dashboard's description from its export bundle, with at most one
  export request per dashboard and no retries: a description is optional, and the client's
  default retry budget would stall ingestion for minutes per dashboard on a 503/504.
- After the first refused export (401 or 403), the client stops exporting for the rest of
  the run, warns once, and ingests dashboards without descriptions rather than failing or
  repeating a refused call and warning per dashboard.
- Other export failures (a 404, 429 or 5xx response, a transport error, an unexpected bundle, a
  corrupt zip) degrade that dashboard to no description and do not stop later dashboards
  from trying; access can differ per dashboard, so a 404 must not disable the rest.
- Dashboard YAML over 1,000,000 bytes (uncompressed) is ignored, so a pathological bundle
  cannot make ingestion parse an unbounded document for one description field. The cap
  covers parsing only; the bundle download itself is not size-capped.

## Consequences

- API ingestion makes at most one extra Superset request per dashboard, so a large Superset
  instance pays that load and latency for descriptions; the DB source does not. A hanging
  export can still cost the client-wide read timeout per dashboard; bounding that needs a
  per-call timeout the client does not expose yet.
- A user without export permission still ingests every dashboard, just without
  descriptions, and the single warning names the cause.
- If Superset's REST API starts returning dashboard descriptions, prefer that field and
  retire the export call; revisit this record then.
