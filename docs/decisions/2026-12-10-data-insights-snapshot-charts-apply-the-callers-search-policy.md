# Data Insights snapshot charts apply the caller's search policy

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Search and access control maintainers
- **Guard:** `DataInsightSnapshotFieldsTest`, `DataInsightSnapshotPolicyTest`,
  `DataInsightCopyIndexesTest`, `SearchPolicyPushdownSnapshotTest`, `ReadPolicyFactorySnapshotTest`,
  `SearchGatewayTest`, `ElasticSearchDataInsightChartPolicyTest`,
  `OpenSearchDataInsightChartPolicyTest`, `DataInsightSnapshotAccessIT`,
  `DataInsightCopySearchAccessIT`
- **Related:** open-metadata/openmetadata-collate#9310;
  ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads (v5 withdraws its "empty when
  scoped" rule); ADR:2026-11-03-tag-conditions-see-the-tags-of-inline-children

## Context
Data Insights charts that are not live read the nightly snapshot copy (`di-data-assets-*`), and
the search endpoints accept its names as an index too. Live charts already aggregate under the
caller's search policy; snapshot charts did not, so a caller under "Enable Roles & Policies in
Search" got either the whole catalog or, when the chart carried their own filter, an empty answer,
and a search of the copy was filtered with the live rendering, which does not fit it. The live
rendering of a policy cannot be reused on the copy: the copy has one wildcard over many entity
types, no per-type index to match a resource rule on, no user or domain documents, the Tier tag in
`tags` rather than `tier.tagFQN`, and fewer fields than the live indexes.

## Decision
- Every read of the copy is filtered by the caller's policy, rendered for the copy: Data Insights
  charts and every search endpoint that takes an index (query, export, field query, aggregate,
  count by type, paging). A system read (KPI evaluation, the weekly report, other
  `AccessScope.System` callers) stays catalog-wide. An admin, or any caller while the Search switch is off, is not filtered. A bot is
  judged by its own policies unless it impersonates, and then as the impersonated user.
- The policy is evaluated once per snapshot entity type (`DataInsightSnapshotPolicy`). A resource
  rule becomes a constant for that type; user, bot and domain-entity branches drop out; a leaf on
  an attribute the type does not have decides the same for every row ("absent"); a leaf on an
  attribute the type has but the copy does not hold is unknown. Types with the same result share a
  partition guarded by `entityType.keyword`. The data-quality documents that the wildcard reaches
  through live aliases keep the live rendering, guarded by their live index names.
- `DataInsightSnapshotFields` is the one table of which attribute each snapshot type holds. Unknown
  cells: tag rules on types whose inline children carry tags (`table`, `dashboardDataModel`,
  `pipeline`, `topic`, `container`, `searchIndex`, `mlmodel`, `apiEndpoint`), every attribute of
  `testCase` (it is authorized as the entity it tests), reviewers on `dataProduct`, `tag`,
  `metric`, `llmModel`, `mcpServer`, `aiApplication`, and the service of `mcpServer`.
- An unknown leaf excludes the rows it reaches and marks the policy inexact. A Data Insights chart
  needs exact rows, live or snapshot, so a policy that reaches an unknown leaf, or that was
  approximated when compiled, gets 403 instead of a count. A filtered chart read whose response
  reports failed shards gets 403 too.
- The rendering is chosen from the indexes a read can reach (`DataInsightCopyIndexes`), not from
  the kind of read. A pattern that can match a copy name without starting with the copy's prefix
  (`*`, `_all`, `d*`) reaches live indexes too. A filtered read that reaches both the copy and live
  indexes is refused with 403; admins, system reads and callers with the Search switch off are not
  filtered and are served as before. Reading a single document by index and id stays limited to
  admins and bots.
- The Data Insights page, Service Insights and the home-page widgets read through the same path,
  so their snapshot charts are per caller as well.

### Defaults to confirm
Each is one place in the code, so it can be changed on its own:
1. A restricted caller sees their view as of the last snapshot: asset attributes as stored that
   day, the caller's roles, teams and policies as of now (`ReadPolicyFactory.forSnapshot`).
2. OpenMetadata pages are per caller too and the "empty when scoped" rule is removed
   (`DataInsightSystemChartRepository.listChartData`, `getPreviewData`).
3. Refusal is strict: any reachable unknown leaf refuses, even when the chart's own filter would
   exclude that type (`ReadOperation.DataInsightChart.needsExactRows`).
4. `policyTags` and `reviewers` are not added to the copy yet, so those rules refuse
   (`DataInsightSnapshotFields`).
5. Saved charts whose rows are stored and shown to other viewers are out of scope.

## Consequences
- Two callers can see different totals on the same chart, and a KPI (catalog-wide) can differ from
  a caller's own chart for the same metric.
- Past days are judged with today's policy against each asset's attributes as stored that day, so
  a change of roles redraws the whole history.
- A caller whose policy reaches an unknown leaf now gets 403 on snapshot charts where they used to
  get a number. Adding `policyTags` and `reviewers` to the copy (and a marker for documents written
  before) turns most of those into counts; that changes `DataInsightSnapshotFields` and this record.
- The filter is user-specific, so dashboards hit the engine's request cache less.
- A new `DataAssetType`, a new field in `dataInsights/config.json` or a new attribute read by a
  policy leaf needs a row or a column here; `DataInsightSnapshotFieldsTest` fails until it has one.
- `/v1/search/query` on the copy fails for every caller while its default aggregations are on (they
  name fields the copy does not map); callers pass `include_aggregations=false`. Not changed here.
- Known gaps left as they are: the live mappings of `llmModel`, `mcpServer` and `aiApplication`
  lack `reviewers`, and the live `mcpServer` mapping lacks `service`.
