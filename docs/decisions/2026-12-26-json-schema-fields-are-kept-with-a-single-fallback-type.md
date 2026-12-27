# JSON Schema fields are kept with a single fallback type

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** @ksaiharshavinay
- **Guard:** `ingestion/tests/unit/test_json_schema_parser.py`
- **Related:** #41772, #41773

## Context

`parse_json_schema` turns a JSON Schema into `FieldModel`/`Column` entries, each with a single
`dataType`. Valid schemas whose optional keys are absent (an object without `properties`, an
array without `items`), whose `type` is a list such as `["string", "null"]`, or whose schema is a
boolean used to raise inside the parser and the field silently disappeared from the ingested
schema, with only a warning in the log. A field kept with an approximate type is visible and can
be corrected; a dropped field looks like it never existed.

## Decision

- When a JSON Schema `type` is a list, the parser picks the first non-null entry; the remaining
  union members are discarded because the model carries one `dataType`. A list of only `null`
  stays NULL, and an empty list resolves to UNKNOWN.
- `properties` without a `type` is a RECORD, and its children are still parsed.
- Unrecognized types, boolean schemas, tuple `items`, and a non-object top-level schema map to
  UNKNOWN rather than being dropped.
- Missing `properties` or `items` default to empty instead of dropping the field; an array with
  no usable `items` displays as `ARRAY<UNKNOWN>`.

## Consequences

- Ingested schemas can gain fields that were previously omitted, and multi-type unions lose every
  member after the first non-null one.
- Revisit if the field model ever carries a union type, at which point the collapse can go away
  and this record should be superseded rather than edited.
