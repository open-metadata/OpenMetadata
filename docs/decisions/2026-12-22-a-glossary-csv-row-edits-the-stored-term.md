# A glossary CSV row edits the stored term

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Sonika Shah
- **Guard:** `GlossaryCsvPreservationIT`, `GlossaryCsvMoveIT`
- **Related:** #41332, ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write

## Context
A glossary CSV has no column for some term fields (data products, IRI, concept mappings, mutually
exclusive). The import built each term from the row alone, so it cleared them. It also stored a
changed parent or name with the bulk write, which leaves descendants and tag usages on the old name.

## Decision
- A row starts from the stored term. A field without a column keeps its value; an empty cell clears
  its field.
- A row that moves or renames its term is written through the entity updater, as a PATCH: the
  updater renames descendants and tag usages, and a PUT would keep the stored value of an empty
  cell. The other rows of its batch follow with the bulk write.
- A row may name a parent by the path it had before the file moved it or any level above it. Ids by
  old path are read once, when the file first moves a term.
- When a file lists a term more than once, its last row wins.
- A row whose resulting domains, own or inherited, do not cover the term's data products fails. The
  data products are not dropped.

## Consequences
- Each row that moves a term costs more than a bulk-written row.
- A new term field without a column is kept, and `GlossaryCsvPreservationIT` fails until its fixture
  sets the field.
- If a batch fails, the import writes its rows one by one as PUTs, as it did before, so an empty
  style, extension or tags cell in such a batch keeps its stored value.
