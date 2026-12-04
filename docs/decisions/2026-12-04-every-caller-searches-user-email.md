# Every caller searches user email; only admins and bots read it back

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `ValueReadsTest`, `SearchGatewayTest`, `FieldVisibilityTest`, `SearchAccessRulesIT`,
  `McpSearchEmailIT`
- **Related:** open-metadata/OpenMetadata#39489;
  ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads (whose email-matching rule this
  replaces)

## Context
ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads refused any search by a caller
who is neither an admin nor a bot that named an email field, searched every field, ran a script or
carried a filter that was not plain JSON. Recognising those references meant parsing query DSL,
Lucene query strings and aggregation trees on every read, and it still stopped people from finding
a colleague by address, which is how most users look one up. Ingestion also resolves owners
through an exact match on `email.keyword`.

## Decision
- `email` stays indexed as `text` with a `keyword` sub-field, and free-text user search matches it
  (`UserIndex.getFields`) for every caller. A query, filter or field lookup may name it.
- A caller who is neither an admin nor a bot never gets the value back: `FieldVisibility` leaves
  `email` out of returned `_source` and `top_hits`, and `SearchGateway` refuses, with 403, a read
  that sorts on, aggregates on or runs an aggregation script against a hidden field
  (`ReadOperation.valueReads`, `ValueReads.reveals`), because sort values and buckets carry the
  value.
- Hidden fields are declared once, in `FieldVisibility.DEFAULT_RULES`; the same check covers
  `boundAssets` on ontology concepts.

## Consequences
- Anyone who can search users can confirm that an address belongs to a user. That is accepted: the
  address is what they typed.
- Query text is no longer scanned for field references, so a new query shape cannot open a gap; a
  new way to return values outside `_source` (highlights on users, a new aggregation parameter
  naming a field) must be added to `ValueReads`.
- Revisit if user email becomes sensitive enough that confirming it is itself a disclosure.
