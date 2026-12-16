# MCP create tools use REST write fields

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** @pmbrull
- **Guard:** `McpSdkUpgradeTest.createTestCaseAdvertisesEveryRestCreateFieldOrItsMcpEquivalent`, `McpSdkUpgradeTest.createLineageAdvertisesCallerOwnedRestLineageDetails`, `McpToolsValidationIT.testCreateLineageRequiresPipelineVisibility`, `TestCaseCreateOrUpdateAuthorizationIT`
- **Related:** [ADR:2026-12-16-mcp-test-case-creation-accepts-rest-tag-labels](2026-12-16-mcp-test-case-creation-accepts-rest-tag-labels.md), [ADR:2026-10-30-a-test-case-write-is-authorized-as-a-create-or-an-update](2026-10-30-a-test-case-write-is-authorized-as-a-create-or-an-update.md)

## Context

`create_lineage` accepted an edge while dropping its SQL, column mappings, and other details. The
test case tool supported a subset of its REST request. Generic entity creation could succeed after
ignoring unknown top-level arguments.

## Decision

- `create_test_case` binds the REST `CreateTestCase` request with MCP's existing table, column, and
  test definition parameters mapped to the corresponding REST fields. An MCP overwrite requires
  edit access and checks changes to owners and tags against the stored version it updates. MCP
  requires create access as well. The overwrite respects parent-deletion locks and passes the
  impersonator to the repository.
- `create_lineage` accepts the caller-owned REST `lineageDetails`. The repository supplies audit
  fields, rollup counts, and the synthetic `ChildAssets` source. The top-level `description` is an
  alias for the stored `lineageDetails.description`. On this release branch MCP checks visibility for each supplied pipeline before the write.
- `create_entity` keeps entity-specific fields in `attributes`. Owners, reviewers, and tags accept
  REST objects alongside their existing shorthand. Data products accept FQN strings and reference
  objects identified by ID or FQN. A spreadsheet's REST `parent` maps to `directory`. Database
  schemas, API endpoints, and worksheets can omit the service that their repositories derive from
  the parent.
- All three tools reject unknown top-level arguments before writing.

## Consequences

Callers can write these fields in one call. Schema tests catch new REST test case or lineage
fields that need to be exposed in MCP. Entity types with dedicated creation flows still use
their resource endpoints.
