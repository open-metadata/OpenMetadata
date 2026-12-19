# The filtered Documents folder tree counts matches in up to 1000 folders, and shows every folder past that

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Karan Hotchandani
- **Guard:** `assetAPI.test.ts` ("folder tree reads under the Documents filters"),
  `DocumentFolderView.test.tsx` ("while filtering")
- **Related:** open-metadata/openmetadata-collate#7952

## Context

While a quick filter or search is active on the Documents page, the folder tree shows only the
folders that hold matching documents, each with its match count. The search server computes those
counts in one `terms` aggregation on `folder.id` against the `contextFile` index
(`getFolderMatchCounts` in `rest/assetAPI.ts`). A `terms` aggregation returns at most the bucket
count it is asked for, so a drive with more matching folders than that would silently lose the rest
from the tree, while the header's file total (from `hits.total`) still counted their documents.

## Decision

- One aggregation call asks for up to **1000** folder buckets (`FOLDER_MATCH_AGGREGATION_SIZE`).
  A drive's folders are created by hand, so 1000 matching folders is far beyond normal use, and one
  call keeps the filter round trip to a single request.
- When the call returns 1000 buckets, the counts are treated as incomplete (`isTruncated`): the tree
  shows **every** folder with its unfiltered count rather than hiding folders whose matches fell past
  the cap. Expanded folders still list only their matching documents, and the header's file total
  still counts every match.

## Consequences

- A filtered tree never hides a folder that holds a match; past the cap it is less precise, not wrong.
- Raising the cap or paging the aggregation (a composite aggregation with `after_key`) is the way to
  keep precise folder counts if real drives approach 1000 matching folders.
