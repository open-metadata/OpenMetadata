# Store reusable metric units using the existing custom unit fields

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata contributors
- **Guard:** MetricCustomUnitFlow.browser.test.tsx and AddMetricForm.utils.test.ts
- **Related:** [Issue #41557](https://github.com/open-metadata/OpenMetadata/issues/41557)

## Context

Metric authors repeatedly type EUR under Other. Adding an enum member for every currency or
business unit would require coordinated schema and client releases.

## Decision

Offer Euros (EUR) in the UI and store it as `unitOfMeasurement: OTHER` with
`customUnitOfMeasurement: EUR`. Use the same pair for admin-defined units, preserving case.
Keep existing enum values such as DOLLARS unchanged. The optional `appConfiguration.metricSettings`
holds reusable unit names and creation defaults for unit, type and granularity.

## Consequences

Existing clients can read the saved values. Removing a choice leaves previously saved metrics
intact. Consumers grouping by unit must include the custom value for OTHER. Defaults apply only
to new metrics and authors can override them.
