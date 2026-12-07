# get_entity_details batches fit the configured response limit

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata MCP maintainers
- **Guard:** `GetEntityToolTest` (`batchWithinBudgetKeepsTheOriginalSerializedShape`, `batchFitsExactlyAtTheCapAndTruncatesOneCharacterOver`, `sixModelsKeepTheFirstFourAndMarkTheOriginalPositions`,
  `batchSkipsAForcedWideColumnAndKeepsLaterEntries`, `batchMeasuresTheAddedContentSectionBeforeKeepingAnEntity`, `batchMeasuresEnrichedMetricVariantsBeforeKeepingAnEntity`, `overflowingBatchKeepsErrorsAndCapsLongRequestedReferences`, `batchPreservesEveryOmittedSlotAndReportsTheReferenceLimit`,
  `schemaAndModelSqlShareOneBudgetSoTheirCombinedSizeStaysBounded`, `dashboardModelSqlRetainsTheLargestAllowedPrefix`, `dashboardModelSqlBudgetCountsJsonEscapes`, `entityTextAllowancesScaleDownToTheConfiguredCap`,
  `storedProcedureCapsNestedAndLegacyCodeInTheirOwnObjects`, `governanceControlCodeIsKeptInFull`, `querySqlIsCappedAndFlagged`, `pipelineTasksDrawFromOneAllowanceAndFlagOnlyTruncatedTasks`),
  `McpIntegrationIT#testGetEntityDetailsFitsLookMlBatchAndCapsLargeModelSql`
- **Related:** #39713, #39814, #29713

## Context

Looker stores whole LookML files in `dashboardDataModel.sql`. When a batch exceeded
`maxResponseChars()`, MCP dispatch replaced it with a `truncated: true` envelope with no entity data.
Only table DDL and dbt SQL had text caps. The 30,000-character limit per field and the shared
60,000-character limit from #29713 were chosen to leave realistic SQL and DDL intact while
protecting the response from runaway generated text.

## Decision

- A `get_entity_details` batch that fits the configured response limit is returned unchanged.
- For an oversized batch, keep entries in request order against the hard limit. Skip an entry that
  does not fit and continue trying later entries. Each skipped entry becomes
  `{index, requested, omitted: true}` in its original position, with a zero-based `index` and
  `requested` capped at 200 characters. The result carries `truncated: true`, an `omitted` count,
  and a `message`. `returned` counts every processed slot, including errors and omissions.
  In a truncated batch, references echoed in error entries also have a 200-character cap.
- Unpageable text uses the smaller of 30,000 characters and 30% of the limit per field, and the
  smaller of 60,000 characters and 60% of the limit per entity. Measure JSON-escaped characters.
  A dashboard data model's `sql` can use its entire entity allowance because it has no other
  capped fields. Place the flag next to the text when a field is cut.

| Text | Flag |
|---|---|
| Table DDL | `schemaDefinitionTruncated` |
| dbt SQL and raw SQL in a table's `dataModel`, or dashboard data model `sql` | `sqlTruncated` |
| Stored procedure code, nested or legacy top-level | `codeTruncated` |
| Query text | `queryTruncated` |
| Pipeline task SQL, with one entity allowance shared by all tasks | `taskSQLTruncated` |

## Alternatives considered

- Cap text alone. Six models with 20,000 characters of SQL each still exceed the default 100,000-character limit.
- Fit batches against 80% of the limit. This drops entries from an existing four-model batch that fits the hard limit.
- Use `ResponseBudget.fitWithin`. It stops at the first entry that does not fit and can force-keep an oversized first entry.
- Give each entity an equal share. This could be fairer for wide tables, but changing how entities are sized is left for a follow-up.

## Consequences

- Capped text cannot be paged over MCP. REST returns it in full.
- A single read whose non-text content alone exceeds the limit still gets the dispatch envelope.
- Every batch has one extra serialization to check its size before dispatch. Oversized batches also measure entries and the fitted response.
