# A test case entityLink carries its column path verbatim, never URL-encoded

- **Status:** Accepted
- **Revisions:** v1 2026-11-29 (initial)
- **Deciders:** Data Quality (OpenMetadata)
- **Guard:** `ingestion/tests/unit/metadata/utils/test_entity_link.py` (`test_get_decoded_column`,
  `test_reserved_keywords_get_decoded_column`),
  `ingestion/tests/unit/data_quality/validations/test_special_char_column_names.py`
- **Related:** #38351, ADR:2026-10-27-nested-column-dq-tests-address-nested-paths

## Context
`get_decoded_column` ran `unquote_plus` over the column segment of a test case entityLink, but no
writer ever URL-encodes that segment: ingestion's `get_entity_link`, the UI link writer and the Java
backend all store the column name as it is, and `EntityLink.g4` and `ColumnUtil.validateColumnPath`
read it the same way. The extra decode turned a literal `+` into a space and `%XX` sequences into
other characters, so a test on `total+sales` was dropped as incompatible or ran against a sibling
`total sales` column.

## Decision
1. The column segment of a test case entityLink holds the column path verbatim. Only the
   entity-link separators are escaped, as the `__reserved__*__` tokens that `CustomColumnName`
   reverts.
2. Backend and UI entity-link readers preserve the stored column segment. Ingestion's
   `get_decoded_column` reverses reserved tokens when resolving against decoded column names.
   No reader URL-decodes the segment, and no writer URL-encodes it.
3. `get_decoded_column` strips the `::` prefix and trailing `>` only from a real `<#E::...>` link;
   a bare column name, as the SQA and Pandas validator mixins pass for `dimensionColumns`, is
   decoded as given.

## Consequences
Column names containing `+`, `%`, spaces or non-ASCII characters resolve to exactly the column the
test case was created on, and existing stored entityLinks need no migration. Introducing URL
encoding in any writer would need every reader changed in the same release plus a migration of the
stored links, which is why it is ruled out here.
