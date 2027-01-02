# Avro record re-expansion is capped at 5000 fields per schema

- **Status:** Accepted
- **Revisions:** v1 2026-12-25 (initial)
- **Deciders:** ksaiharshavinay
- **Guard:** `test_shared_record_expansion_stays_bounded` in `ingestion/tests/unit/test_avro_parser.py`
- **Related:** #41752, #41753

## Context

The Avro parser expands a reused record type at every field that references it, so sibling fields
keep their children. Faithful expansion of shared types grows with the number of paths through the
type graph: a record referenced twice by the next, level after level, doubles the field models per
level. A small schema can therefore expand without bound.

## Decision

Re-expanding a record type that was already expanded once in the same schema is capped at 5000
fields (`MAX_REEXPANDED_FIELDS` in `ingestion/src/metadata/parsers/avro_parser.py`): each repeat
expansion is charged the record's field count against a per-schema budget, and a repeat that would
exceed the budget stays unexpanded, and once a repeat is refused every later repeat in the schema
stays unexpanded too. First expansions are not charged, so large schemas with many
distinct record types are unaffected. The recursion guard is path-scoped and keyed by the record's
fullname, so sibling reuse of one type expands at each sibling, same-name records in different
namespaces stay distinct, and a self-referencing record still stops at the cycle.

## Consequences

Expansion work per schema stays bounded even for adversarial shared-type graphs, at the cost of
deeper repeats past the cap losing their children instead of expanding. Raising the cap trades
ingestion memory and time for completeness on heavily shared schemas; revisit it with a schema
that legitimately needs more than 5000 re-expanded fields.
