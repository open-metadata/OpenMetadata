# MCP test case creation accepts REST tag labels

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** @pmbrull
- **Guard:** `McpToolsValidationIT.testCreateTestCaseWithDisplayNameAndTags`, `McpToolsValidationIT.testCreateTestCaseRejectsUnknownArgument`, `McpToolsValidationIT.testCreateTestCaseRejectsMutuallyExclusiveTags`
- **Related:** [openmetadata-collate#9697](https://github.com/open-metadata/openmetadata-collate/issues/9697), ADR:2026-11-06-mcp-tool-arguments-are-coerced-by-tools-not-validated-by-the-sdk

## Context

MCP callers creating test cases in bulk had to update each case afterward to set its display name
and tags. The create tool accepted requests containing those fields and silently discarded them.

## Decision

`create_test_case` takes optional `displayName` and `tags` arguments. It defaults the display name to
the test case name when the argument is absent. Tags are REST `TagLabel` objects and go through the
same bean validation, `CreateTestCase` mapper, and repository preparation as REST requests. The tool
rejects unsupported top-level arguments before writing anything.

## Consequences

Clients can set the display name and tags in the create call. A misspelled or unsupported argument
produces an MCP validation error that names the argument so the client can correct it and retry.
