# The Data Quality "Followed" filter reads at most 10,000 followed tables

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Vansh0310, sonika-shah (review)
- **Guard:** reviewer
- **Related:** #29427, #40683

## Context

`GET /v1/dataQuality/testCases/search/list?followedBy=<user>` resolves the tables the user follows
from the `FOLLOWS` relationship and sends their ids to search in one `terms` query on `table.id`.
Elasticsearch and OpenSearch refuse a `terms` query with more values than
`index.max_terms_count`, 65,536 by default, so an unbounded read fails the whole search for a user
with a long follow list.

## Decision

- `TestCaseResource.MAX_FOLLOWED_TABLES`, 10,000, caps the read:
  `EntityRelationshipDAO.findToIdsWithLimit` returns at most that many followed table ids, ordered
  by id. `followedBy`'s API description states the cap.
- 10,000 stays well under the default limit, as `SearchRepository.MAX_PARENT_IDS_PER_TERMS_QUERY`
  does for parent ids. That one batches its ids into several queries; this filter feeds one paged
  search, so it caps instead.

## Consequences

The filter never fails on the default `terms` limit. A user who follows more than 10,000 tables sees
the tests on the first 10,000 by id, not on all of them. A cluster that lowers
`index.max_terms_count` below 10,000 can still fail for such a user. Lifting the cap needs the
filter resolved on the search side (or split across queries whose results merge before paging);
revisit if users reach it.
