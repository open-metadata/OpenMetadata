# MCP discovers relationship types through keyword search

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** @Vishnuujain in [#33459](https://github.com/open-metadata/OpenMetadata/issues/33459#issuecomment-7803744194)
- **Guard:** `RelationshipTypeToolDiscoveryTest`, `RelationshipTypeReadContractTest`,
  `McpIntegrationIT#discoverRelationshipTypeAndReadItsDefinition`
- **Related:** ADR:2026-11-17-mcp-discovers-memories-through-the-existing-keyword-search

## Context

An agent needs to check which relationships a glossary allows before suggesting one.
The catalog already has a search index and a named entity lookup. The tool descriptions
did not tell agents how to use either for this purpose.

## Decision

Advertise `relationshipType` through `search_metadata` and use the returned fully qualified
name with `get_entity_details`. The description tells agents to list the whole catalog
(`query='*'`, `size=50`) and pick from it, not to search by keyword. The catalog is a small
vocabulary, 12 types by default, and a keyword an agent guesses can match none of them:
`owns` returns nothing on a default install. This works without the RDF graph store and keeps
both reads subject to the caller's existing permissions. The active persona's search scope does not
apply to `relationshipType`: it narrows data assets, and would leave this catalog empty.

## Consequences

A catalog of more than 50 types takes a second page through `nextCursor`. Search results can lag
an edit, so agents should read the named definition before relying on its constraints. A dedicated
catalog tool would duplicate the read path and add another tool to every discovery response.
