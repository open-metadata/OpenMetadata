# Euros is a built-in metric unit of measurement, next to Dollars

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** ksaiharshavinay
- **Guard:** `utils/MetricEntityUtils/MetricDisplayUtils.test.ts` (every
  `UnitOfMeasurement` value has an en-us label) and
  `utils/MetricEntityUtils/MetricUtils.test.ts` (the unit options list)
- **Related:** #41557, #20586,
  `openmetadata-spec/src/main/resources/json/schema/entity/data/metric.json`

## Context

`DOLLARS` was the only currency in the metric `unitOfMeasurement` enum. A euro-denominated
metric could only be recorded as `OTHER` with `EUR` typed into `customUnitOfMeasurement`
per metric, so the same unit ended up spelled several ways and never appeared in the
Measurement Unit dropdown in the create and edit forms.

## Decision

`EUROS` is a member of the `unitOfMeasurement` enum in the metric schema, alongside
`DOLLARS`. The generated TypeScript types carry it, so the create and edit forms offer
Euros in the dropdown with no form code change, and the value persists and returns from
the API like any other unit. `OTHER` plus a custom unit stays the route for currencies
with no enum member, and existing `DOLLARS` and `OTHER` values are unchanged.

Ingestion connectors that meet a euro amount still map it to `OTHER` plus `EUR` (Looker,
Unity Catalog) or leave the unit unset (Tableau, Power BI). Moving those mappings onto
`EUROS` is a separate change; this record does not claim it.

## Consequences

Euro metrics get one reusable, consistently labelled unit instead of free text. Adding a
currency is now a schema enum change plus generated types and locale labels, which is
the path the next currency should follow rather than a UI-only option. Revisit if the
currency list grows enough that a code-based unit (ISO 4217) beats one enum member per
currency.
