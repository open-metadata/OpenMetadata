# Explore and MCP search the same data asset alias by default

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** AI Registry maintainers
- **Guard:** `SearchMetadataToolTest#testDefaultScopeUsesTheExploreAliasAndPreservesCallerFilter` and `IndexMappingVersionTrackerTest#allRegistryTypesBelongToTheExploreAlias`
- **Related:** #40365, ADR:2026-11-05-search-metadata-default-scope-includes-ai-governance-assets

## Context

The AI Registry makes applications, models, MCP servers, prompt templates and skills discoverable in Explore alongside other data assets. Previously MCP had to add AI types to its default search separately.

## Decision

All five registry types belong to the `dataAsset` alias. Explore and the MCP `search_metadata` tool use that alias for default asset search, including totals and aggregations. An explicitly requested registered entity type still uses its own index.

## Consequences

Index mappings determine which types join asset search. MCP uses the data asset ranking and applies caller filters, persona scope and exclusions to the same population as Explore.
