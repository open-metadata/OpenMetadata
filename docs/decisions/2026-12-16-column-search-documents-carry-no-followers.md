# Column search documents carry no followers, and followed-asset searches leave columns out

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Vansh0310, sonika-shah (review)
- **Guard:** `ColumnSearchIndexTest`, `SearchRepositoryBehaviorTest#tableFollowOnlyChangeLeavesColumnDocsAlone`,
  `SearchRepositoryBehaviorTest#tableColumnsInheritedFieldUpdateCarriesNoFollowers`,
  `McpUserContextIT#followedSummaryLeavesOutAColumnStillCarryingItsTablesFollower`, and the UI's
  `UserAssets.utils`, `peopleHoverCard.configs`, `UserPage` and `useOwnedAndFollowed` tests
- **Related:** #29427, #40683

## Context

A `tableColumn` search document copied its table's `followers`: `ColumnSearchIndex` wrote them, and
`SearchRepository.updateTableColumnsInheritedFields` rewrote them on every table change. A column
cannot be followed and its schema has no `followers` field, but the column index is in the `all`
and `dataAsset` aliases. So a user's followed-asset searches listed every column of each table they
followed, and each follow or unfollow rewrote all of the table's column documents.

## Decision

- A `tableColumn` search document does not carry `followers`. Neither `ColumnSearchIndex` nor the
  columns' inherited-field update writes it.
- A table change whose only changed field is `followers` sends no update to its column documents.
- Searches for a user's followed assets exclude `entityType: tableColumn`: `getFollowedAssetsQuery`
  and `useOwnedAndFollowed` in the UI, `UserContextSearch.followedSummary` in MCP. Column documents
  indexed before this change keep their copied followers until the column index is rebuilt, so the
  exclusion is still needed once the copy stops.
- The `followers` keyword stays in `column_index_mapping.json`; nothing writes it.

## Consequences

A follow no longer updates the table's column documents, and a new column document never matches a
followers query. A new search for a user's followed assets adds the same exclusion. The exclusion
can go only when no column document indexed before this change can remain, for instance after a
release that forces a column reindex. Column documents still copy their table's owners; owned-asset
searches are not covered here.
