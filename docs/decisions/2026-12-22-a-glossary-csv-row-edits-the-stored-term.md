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
  cell. The other rows of its batch follow with the bulk write. That clears the relations of its
  terms in both directions, so the relations of the moved terms are stored again after it.
- A row may name a term by the path it had before the file moved it or any level above it: as its
  parent, a related term, or a reference in a property. Ids by old path are read once, when the file
  first moves a term.
- A row that would put its term below itself fails, also when only an earlier row of the file makes
  it so. The preview reports it too.
- When rows repeat a term at the same path, the last one wins. A file gives a term one path: a row
  at the stored path is kept, or else the first one, and the rows at another path fail.
- A row whose resulting domains, own or inherited, do not cover the term's data products fails. The
  data products are not dropped.

## Consequences
- Each row that moves a term costs more than a bulk-written row.
- A new term field without a column is kept, and `GlossaryCsvPreservationIT` fails until its fixture
  sets the field.
- If a batch fails, the import writes its rows again one by one. It finds stored terms by id, since
  the batch may have moved some of them, and writes them as PATCHes, so a row means the same as it
  does in a batch and only the rows that cannot be written fail.
