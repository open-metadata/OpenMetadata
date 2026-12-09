# dbt meta.openmetadata.certification sets the table's certification and never clears it

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `ingestion/tests/unit/test_dbt_certification.py`;
  `ingestion/tests/integration/ometa/test_ometa_dbt_certification.py`
- **Related:** [#35322](https://github.com/open-metadata/OpenMetadata/issues/35322),
  ADR:2026-11-20-certification-reads-derive-a-missing-expiry-from-the-validity-period

## Context

dbt users want to certify a dataset where they define it, next to its owner, tier and tags in
`meta.openmetadata`. A table's certification is its own field (`certification`), but the server
stores it as a `tag_usage` row under the certification classification and reads any such row as the
badge. The dbt connector also writes the model's ordinary tags through the data model endpoint
(`PUT /tables/{id}/dataModel`), which re-applies them after the certification is patched, so a
`Certification.*` entry in those tags would add a second badge row. And a lookup that falls through
to any service (`catalogMapping`) keeps only its first match, so a badge could land on one of
several same-named tables.

## Decision

- **Input:** dbt ingestion reads `meta.openmetadata.certification` on a model, seed, snapshot or
  source as a tag of the `Certification` classification, given as `<name>` or
  `Certification.<name>` (`Gold`, `Certification.Gold`). A value with any other classification
  prefix (`Tier.Gold`) is not applied and logs a warning.
- **Write:** the connector PATCHes the table's `certification` when no certification is stored or
  the stored tag differs. When the tag is unchanged it sends nothing, so the stored dates stay.
- **Dates:** the server stamps `appliedDate` and `expiryDate` from the configured validity period.
  The connector sends placeholder dates only because the schema requires them.
- **No removal:** removing the key from dbt, or the model, never clears a stored certification.
  A certification set in the UI is replaced only when dbt declares a different one.
- **Ordinary tags:** when a model declares a certification, every label of the `Certification`
  classification is dropped from the tags the data model write sends, so the declared value is the
  only badge and a repeated one does not reset its expiry. Such labels come from
  `meta.openmetadata.tags`; a model's dbt `tags` land under the dbt tag classification and are
  never affected. Without a declared certification, those labels are sent as before.
- **Ambiguity:** a table resolved outside the configured service is certified only when exactly
  one table in any service has its database, schema and name. Otherwise the certification is
  skipped with a status warning. The rest of the dbt metadata still attaches to the first match.

## Consequences

dbt becomes a source of truth for a certification only while it declares one: dropping the key
hands the badge back to the UI instead of revoking it, so revoking takes a UI or API action. A
connector that needs a hard sync (clear on removal) needs a new option, not a change to this
default. The classification is fixed to `Certification`, the server's default; a deployment that
configured another classification in `AssetCertificationSettings` cannot use this key until the
connector reads that setting. Revisit the ambiguity rule if `_search_table` stops using
`FIRST_MATCH` and reports ambiguity for all dbt metadata.
