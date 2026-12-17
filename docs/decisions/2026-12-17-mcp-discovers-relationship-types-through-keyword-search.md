# MCP discovers relationship types through keyword search

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** @Vishnuujain in [#33459](https://github.com/open-metadata/OpenMetadata/issues/33459#issuecomment-7803744194)
- **Guard:** `RelationshipTypeToolDiscoveryTest`, `RelationshipTypeReadContractTest`, `SearchMetadataToolTest`
- **Related:** ADR:2026-11-05-search-metadata-counts-exactly-and-pages-within-the-result-window

## Context

An agent needs to check which relationships a glossary allows before suggesting one.
The catalog already has a search index and a named entity lookup. The tool descriptions
did not tell agents how to use either for this purpose.

## Decision

Advertise `relationshipType` through `search_metadata` and use the returned fully qualified
name with `get_entity_details`. This works without the RDF graph store and keeps both
reads subject to the caller's existing permissions. Reject negative page sizes and effective
offsets before search, including offsets decoded from cursors. Reject integers outside the
32-bit range before conversion so they cannot wrap to zero. A valid offset cursor takes
precedence over an explicit offset. Zero remains a valid count request.

## Consequences

Clients reuse the existing paging protocol. Search results can lag an edit, so agents should
read the named definition before relying on its constraints. A dedicated catalog tool would
duplicate the read path and add another tool to every discovery response.
