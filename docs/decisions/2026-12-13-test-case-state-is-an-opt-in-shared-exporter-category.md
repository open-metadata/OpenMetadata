# Test case state is an opt-in shared exporter category

- **Status:** Accepted
- **Revisions:** v1 2026-12-13 (initial)
- **Deciders:** COL-8794 implementation discussion
- **Guard:** schema-generated model consistency and reviewer
- **Related:** https://github.com/open-metadata/OpenMetadata/pull/40454, https://github.com/open-metadata/openmetadata-collate/pull/9605, ADR:openmetadata-collate/2026-12-11-test-case-state-uses-the-existing-exporter-category-flow

## Context

Collate's Metadata Exporter needs a selectable category for test case configuration,
including cases with no execution and retained soft-deleted cases. The application
configuration is shared with OpenMetadata, so its schema and generated consumers
must accept the same value as the Collate runner.

## Decision

OpenMetadata owns the shared configuration schema and its generated Java, Python,
and TypeScript models. Add `TEST_CASE_STATE` to the allowed event types. Keep the
default selection as `PROFILE`, `TEST_CASE_RESULTS`, and `ENTITY_HISTORY`.

Collate owns the category's fetching, warehouse output, and row semantics, recorded
in ADR:openmetadata-collate/2026-12-11-test-case-state-uses-the-existing-exporter-category-flow.
The category is enabled through explicit configuration.

Merge the OpenMetadata schema companion before the Collate implementation. Generate
and deliver matching models to the Collate server, runner, and UI before enabling
`TEST_CASE_STATE`.

## Consequences

Existing default exports retain their selections. Users can opt in once the shared
configuration consumers and Collate implementation have been delivered together.
Future changes to this category must keep the shared schema, generated models, and
Collate warehouse contract aligned.
