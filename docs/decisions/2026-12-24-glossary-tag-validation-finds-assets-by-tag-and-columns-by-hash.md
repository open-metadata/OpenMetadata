# Glossary tag validation finds a term's assets by tag, and its columns by hash

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `TaggedAssetLookupTest`, `GlossaryTagValidationIT`
- **Related:** #41415, #41416, ADR:2026-10-23-paged-search-indexes-sort-last-on-id-keyword

## Context

`PUT /v1/glossaryTerms/{id}/tags/validate` reads the FQN hashes of a term's assets from `tag_usage`
and needs each asset's id, type and FQN, which it takes from search. It used to read one page of the
documents that carry the term, ranked by score. Columns inherit their table's terms in search, so
they could fill that page and hide the tables.

The stored `fqnHash` cannot be the lookup key for every type:

- Entities of different types can share an FQN (a domain and a data product called `Finance`), so a
  hash alone can return an entity that does not carry the term.
- Renaming a domain or moving a page rewrites `fullyQualifiedName` in the documents below it, but
  not `fqnHash`.
- Most indexes under `all` map `fqnHash` dynamically, which does not index values over 256
  characters, about 8 FQN levels.

## Decision

`TaggedAssetLookup` matches every document to `tag_usage` by the hash of its current
`fullyQualifiedName`, never by its stored `fqnHash`. It stops once every hash is found:

1. It reads all documents that carry the term, except columns, in pages of 500 sorted by
   `id.keyword`.
2. It looks up the hashes still missing by `fqnHash`, 500 at a time, among columns only. A tag
   search also returns columns that only inherit the term. The column index maps `fqnHash`
   explicitly, up to 512 characters, and no rename rewrites the FQN of a column document in place.
3. It reads the test cases that carry the term from their own index, paged as in step 1. Their
   `tags` are nested, so the query of step 1 does not match them.

500 keeps a response small and the number of requests low; it is not tied to an engine limit.

The tag and the hashes go in a filter, never in the query text, which the search builders also
expand over every search field.

## Consequences

- The result does not depend on relevance scores or on how many columns inherit the term.
- A term on many assets costs one search per 500 of them.
- A type whose documents inherit terms must be found by hash like columns, which means an explicit
  `fqnHash` mapping that every rename keeps correct. A type whose `tags` are nested must be read
  like test cases.
