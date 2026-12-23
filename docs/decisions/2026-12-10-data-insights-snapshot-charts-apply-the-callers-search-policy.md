# Data Insights snapshot charts apply the caller's search policy

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial); v2 2026-12-11 (indexes whose owners are not nested;
  report charts; defaults 6 and 7 decided); v3 2026-12-11 (incomplete owners lookups fail;
  indexes added by an operator; report chart filters); v4 2026-12-14 (an incomplete filtered read
  answers 503)
- **Deciders:** Search and access control maintainers
- **Guard:** `DataInsightSnapshotFieldsTest`, `DataInsightSnapshotPolicyTest`,
  `DataInsightCopyIndexesTest`, `SearchPolicyPushdownSnapshotTest`, `ReadPolicyFactorySnapshotTest`,
  `SearchGatewayTest`, `ElasticSearchDataInsightChartPolicyTest`,
  `OpenSearchDataInsightChartPolicyTest`, `NonNestedOwnerIndexesTest`, `DataInsightReportAccessTest`,
  `DataInsightChartQueryTest`, `KpiRepositoryTest`, `DataInsightSnapshotAccessIT`,
  `DataInsightCopySearchAccessIT`, `SearchPolicyRendererIncompleteReadTest`
- **Related:** open-metadata/openmetadata-collate#9310;
  ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads (v5 withdraws its "empty when
  scoped" rule); ADR:2026-11-03-tag-conditions-see-the-tags-of-inline-children

## Context
Data Insights charts that are not live read the nightly snapshot copy (`di-data-assets-*`), and
the search endpoints accept its names as an index too. Under "Enable Roles & Policies in Search",
live charts aggregate under the caller's search policy, and this record extends that rule to every
read of the copy. The live rendering of a policy cannot be reused on the copy: the copy has one
wildcard over many entity types, no per-type index to match a resource rule on, no user or domain
documents, the Tier tag in `tags` rather than `tier.tagFQN`, and fewer fields than the live
indexes.

## Decision
- Every read of the copy is filtered by the caller's policy, rendered for the copy: Data Insights
  charts and every search endpoint that takes an index (query, export, field query, aggregate,
  count by type, paging). A system read (KPI evaluation, the weekly report, other
  `AccessScope.System` callers) stays catalog-wide. An admin, or any caller while the Search
  switch is off, is not filtered. A bot is judged by its own policies unless it impersonates, and
  then as the impersonated user.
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
  reports failed shards or a time-out gets 503 and no count (v4), and a chart request must go to
  the one index its policy was chosen for (`DataInsightChartQuery.requireRequestIndex`).
- Snapshot indexes written before 1.13 map `owners` as a plain object, where an owner condition
  cannot be rendered: Elasticsearch answers a nested query on such a path with no match and no
  error, and OpenSearch fails the shard. When a filtered caller's snapshot policy reads owners, the
  server asks the engine which indexes of the expression map `owners` as something other than
  `nested` (`SearchClient.nonNestedOwnerIndexes`, field capabilities, cached for 30 seconds,
  `SearchRepository.getNonNestedOwnerIndexes`), leaves them out of the read with a `must_not` on
  `_index`, and marks the policy inexact. A lookup whose answer lists failed indexes fails the read
  instead of keeping indexes of unknown type. An answer with no `owners` entry is complete: the
  engines leave out a field that no reached index maps, so the data-quality aliases read on their
  own (no `owners` field) are read as before. The snapshot template maps `owners` as nested, so
  another type appears only through an operator action on the cluster (a restore, or an index
  created with its own mapping); such an index is left out from the next lookup, at most 30 seconds
  after it appears. A read that needs exact rows (charts, aggregate, count by type) gets 403; a
  search lists rows from the other indexes only, and on OpenSearch also reports the left-out
  indexes' shards as failed, since they reject the owner condition. An export lists the same rows on
  Elasticsearch; on OpenSearch it is refused, because an export does not return an answer with
  failed shards. A read that reaches only such indexes sends no owner condition and reads no rows. A
  policy without owner conditions, an admin and a system read are unchanged. Rejected:
  `ignore_unmapped: false` on the nested owner query, since the data-quality indexes the wildcard
  reaches through live aliases have no `owners` field at all, so every owner-conditioned read would
  fail on them.
- The rendering is chosen from the index expression a read names (`DataInsightCopyIndexes`), not
  from the kind of read. A filtered read is accepted only when every part of its expression is a
  name the server manages: an entity index or alias (`SearchRepository.getKnownIndexNames`), or a
  name or pattern of the copy (one that starts with the copy's prefix). It is refused with 403 when
  the expression mixes the copy with live indexes, names no index (which reaches every index),
  holds any other part, or is longer than `DataInsightCopyIndexes.MAX_EXPRESSION_LENGTH`.
  Classification takes time linear in the expression. Admins, system reads and callers with the
  Search switch off are not filtered and are served as before. Reading a single document by index
  and id stays limited to admins and bots.
- The Data Insights page, Service Insights and the home-page widgets read through the same path,
  so their snapshot charts are per caller as well. The web-analytics report charts of the Data
  Insights page (`GET /v1/analytics/dataInsights/charts/aggregate`) read the report indexes, which
  the caller's policy cannot filter: the chart types that list entities or users
  (`MostViewedEntities`, `MostActiveUsers`, `UnusedAssets`) get 403 for a caller whose search is
  filtered, the others (page views and active-user counts) stay catalog-wide and keep the
  request's `queryFilter`, so a count can be narrowed to one asset or user by name, and
  `dataReportIndex` must be a `DataReportIndex` value or the request gets 400
  (`DataInsightReportAccess`).
- `GET /v1/search/get/{index}/doc/{id}` stays limited to admins and bots; a bot that is not an
  admin is not filtered on that endpoint, for copy indexes as for live ones.

### Defaults to confirm
Each is one place in the code, so it can be changed on its own:
1. A restricted caller sees their view as of the last snapshot: asset attributes as stored that
   day, the caller's roles, teams and policies as of now (`ReadPolicyFactory.forSnapshot`). Tag and
   domain conditions match the name stored that day, so after a tag or domain rename the rows of
   earlier days are judged as having no such tag or domain: a deny on the new tag name does not
   reach them.
2. OpenMetadata pages are per caller too and the "empty when scoped" rule is removed
   (`DataInsightSystemChartRepository.listChartData`, `getPreviewData`).
3. Refusal is strict: any reachable unknown leaf refuses, even when the chart's own filter would
   exclude that type (`ReadOperation.DataInsightChart.needsExactRows`).
4. `policyTags` and `reviewers` are not added to the copy yet, so those rules refuse
   (`DataInsightSnapshotFields`).
5. Saved charts whose rows are stored and shown to other viewers are out of scope.
6. **Decided: test case rows a policy cannot judge are left out.** Every attribute of `testCase`
   is unknown on the copy (see above), so a rule conditioned on owner, domain, tag or team whose
   resources are `All` cannot be judged for `testCase` rows. Those rows are excluded and the policy
   stays exact for every other type, so the chart counts the rest
   (`DataInsightSnapshotFields.LEFT_OUT_WHEN_UNJUDGED`, `DataInsightSnapshotPolicy`). Search reads of
   the copy leave out the same rows. This covers the shipped `DomainOnlyAccessPolicy`,
   `TeamOnlyPolicy` attached to a team, and custom policies of that shape. Consequence: such a caller
   sees no test case rows on the snapshot, an undercount of test cases the caller may in fact view.
   An admin, a caller the Search switch does not filter, and a policy without such a rule still see
   them.
7. **Decided: KPI results stay catalog-wide and drop group labels for filtered callers.**
   `GET /v1/kpi/{name}/kpiResult` is computed over the whole copy under
   `AccessScope.system(KPI_EVALUATION)`, as the scheduled evaluation does, so the value matches the
   KPI target for every viewer. For a caller whose search is filtered each row keeps its day, metric
   and count and loses `group` and `term`, the labels a grouped chart writes from document values
   (`KpiRepository.getKpiResults`). `GET /v1/kpi/{name}/latestKpiResult` carries no labels and is
   unchanged. The shipped KPI charts are not grouped; a KPI whose chart is edited to group by a
   field is the case this covers.

## Consequences
- Two callers can see different totals on the same chart, and a KPI (catalog-wide) can differ from
  a caller's own chart for the same metric.
- Past days are judged with today's policy against each asset's attributes as stored that day, so
  a change of roles redraws the whole history.
- A caller whose policy reaches an unknown leaf gets 403 on snapshot charts, except for the test
  case rows of default 6, which are left out. Adding `policyTags` and `reviewers` to the copy (and
  a marker for documents written before) turns the tag and reviewer cases into counts; storing the
  tested entity's attributes on `testCase` rows would count them under default 6. Either changes
  `DataInsightSnapshotFields` and this record.
- While a snapshot index written before 1.13 exists, an owner-conditioned caller gets 403 on
  snapshot charts, searches that omit its rows and, on OpenSearch, an error on exports that reach
  it; the next reindex of the copy, or deleting the old backing indexes, ends it.
- A filtered caller sees KPI values without group labels, and cannot see the report charts that
  list entities or users.
- A filtered caller that names an index the server does not manage gets 403 rather than the
  engine's "unknown index" answer.
- The filter is user-specific, so dashboards hit the engine's request cache less.
- A new `DataAssetType`, a new field in `dataInsights/config.json` or a new attribute read by a
  policy leaf needs a row or a column here; `DataInsightSnapshotFieldsTest` fails until it has one.
- `/v1/search/query` on the copy fails for every caller while its default aggregations are on (they
  name fields the copy does not map); callers pass `include_aggregations=false`. Not changed here.
- Scope: the live mappings of `llmModel`, `mcpServer` and `aiApplication` have no `reviewers`
  field and the live `mcpServer` mapping has no `service` field; adding them is not changed here.

## Amendment

**v4, 2026-12-14: an incomplete filtered read answers 503.** A filtered chart read whose response
reports failed shards or a time-out was refused with 403. It is still refused, with no partial
count, but the status is now 503 (`SearchPolicyRenderer.refuseIncompleteRestrictedRead`). A time-out
or a failed shard is a passing state of the cluster, not a decision about the caller: clients treat
a 403 as final and stop, and a later attempt at the same read can succeed. A policy that reaches an
unknown leaf or was approximated when compiled still gets 403, because no retry changes it. Guard:
`SearchPolicyRendererIncompleteReadTest`, `ElasticSearchDataInsightChartPolicyTest`,
`OpenSearchDataInsightChartPolicyTest`.
