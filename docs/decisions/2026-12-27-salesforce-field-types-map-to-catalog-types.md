# Salesforce field types map to catalog types, polymorphic types stay UNKNOWN

- **Status:** Accepted
- **Revisions:** v1 2026-12-27 (initial)
- **Deciders:** ksaiharshavinay
- **Guard:** `test_column_type_describe_types` and `test_unique_column_constraint` in `ingestion/tests/unit/topology/database/test_salesforce.py`
- **Related:** Salesforce connector `column_type`

## Context

The Salesforce describe API reports a `type` per field (`string`, `boolean`,
`currency`, `int`, `date`, `datetime`, `picklist`, and so on). The connector
mapped only nine string-like types to `VARCHAR` and everything else to
`UNKNOWN`, so a typical object landed in the catalog with nearly every column
typed `UNKNOWN`, including plain `string` fields. Only `dataTypeDisplay`
preserved the source type.

## Decision

Map each documented Salesforce field type to the closest catalog `DataType`:
string-like types (`string`, `picklist`, `multipicklist`, and the previously
mapped `id`, `phone`, `email`, `encryptedstring`, `combobox`, `url`,
`textarea`, `address`, `reference`) to `VARCHAR`; `boolean` to `BOOLEAN`;
`int` to `INT` and `long` to `BIGINT`; `double` and `percent` (defined by
Salesforce as a double) to `DOUBLE`; `currency` to `DECIMAL` (exact-money semantics; `percent` is a ratio, so it
stays `DOUBLE` like Salesforce's own double backing); `date`, `datetime`,
and `time` to `DATE`, `DATETIME`, and `TIME`; `base64` to `BYTES`.
Polymorphic or compound types with no single catalog type (`anyType`,
`location`, `complexValue`, `junctionIdList`, `datacategorygroupreference`)
stay `UNKNOWN`, with the source type still in `dataTypeDisplay`. A unique, non-nillable field
is `NOT_NULL_UNIQUE`, matching the SQL column handler, instead of losing the
not-null half as plain `UNIQUE`.

## Consequences

Salesforce columns become searchable and classifiable by type, and existing
catalogs see column types change from `UNKNOWN` to the mapped type on the next
ingestion. Precision and scale from the describe payload are not carried yet.
Revisit if Salesforce adds field types or if compound `location` fields get a
catalog representation.
