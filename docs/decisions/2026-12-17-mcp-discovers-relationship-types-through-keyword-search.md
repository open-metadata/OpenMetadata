# MCP discovers relationship types through keyword search

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** @Vishnuujain in [#33459](https://github.com/open-metadata/OpenMetadata/issues/33459#issuecomment-7803744194)
- **Guard:** `RelationshipTypeToolDiscoveryTest`, `RelationshipTypeReadContractTest`, `SearchMetadataToolTest`, `PageCursorTest`
- **Related:** ADR:2026-11-05-search-metadata-counts-exactly-and-pages-within-the-result-window

## Context

An agent needs to check which relationships a glossary allows before suggesting one.
The catalog already has a search index and a named entity lookup. The tool descriptions
did not tell agents how to use either for this purpose.

## Decision

Advertise `relationshipType` through `search_metadata` and use the returned fully qualified
name with `get_entity_details`. Use a short keyword such as `owns` for a targeted lookup
and reserve `*` for listing all types. This works without the RDF graph store and keeps both
reads subject to the caller's existing permissions.

### Paging contract

For `search_metadata`, a valid offset cursor overrides `from`. It leaves `size` unchanged.
A request with `size=0` returns only the total count. Reject negative, fractional or
out-of-range numeric values for the effective offset and page size before querying the
index. For string inputs to `from` and `size`, parse integer text and retain the existing
defaults for other text, including `"1.5"`.
`PageCursor.decodeExact` applies the same non-negative 32-bit integer rule to numeric
cursor offsets so they cannot wrap or round to another page. Other tools that use
`PageCursor.decode` treat an invalid offset as an absent cursor.

## Consequences

Clients reuse the existing paging protocol. Search results can lag an edit, so agents should
read the named definition before relying on its constraints. A dedicated catalog tool would
duplicate the read path and add another tool to every discovery response.
