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
  source as the fully qualified name of a classification tag (`Certification.Gold`), and looks the
  tag up exactly as written. The connector does not check the classification: the server accepts
  only the one configured in `AssetCertificationSettings.allowedClassification`, so
  `Quality.Gold` works where `Quality` is configured. A name that finds no tag, including a bare
  `Gold`, leaves the stored certification as it is, with one status warning that names the tag and
  the table.
- **Write:** the connector PATCHes the table's `certification` when no certification is stored or
  the stored tag differs. When the tag is unchanged it sends nothing, so the stored dates stay.
- **Dates:** the server stamps `appliedDate` and `expiryDate` from the configured validity period.
  The connector sends placeholder dates only because the schema requires them.
- **No removal:** removing the key from dbt, or the model, never clears a stored certification.
  A certification set in the UI is replaced only when dbt declares a different one.
- **Ordinary tags:** when a model declares a certification, applied or not, every classification
  tag of the configured certification classification is dropped from the tags the data model write
  sends. The declared value is then the only badge, a repeated one does not reset its expiry, and a
  declaration that was skipped does not let an ordinary tag become the badge. Glossary terms and
  tags of other classifications pass through unchanged. The connector reads the configured
  classification once per run and assumes `Certification` when it cannot. Without a declared
  certification, every tag is sent as before.
- **Ambiguity:** the certification is applied only when the dbt reference names exactly one table.
  A reference with its database and schema that resolved in the configured service is unique by
  its FQN. Otherwise, when the reference lacks its database or schema or resolved in another
  service (`catalogMapping`), the connector searches for the reference with a wildcard for the
  missing parts, and for any service when it resolved outside the configured one. It skips the
  certification with one status warning when that search finds more than one table or fails. The
  rest of the dbt metadata still attaches to the first match.

## Consequences

dbt becomes a source of truth for a certification only while it declares one: dropping the key
hands the badge back to the UI instead of revoking it, so revoking takes a UI or API action. A
connector that needs a hard sync (clear on removal) needs a new option, not a change to this
default. A deployment with a custom certification classification uses this key as is, since the
connector reads the setting and the server validates the tag. A certification tag that reaches the
data model write by another path is still applied by the server as it stands; guarding that write
is a server change. Revisit the ambiguity rule if `_search_table` stops using `FIRST_MATCH` and
reports ambiguity for all dbt metadata.
