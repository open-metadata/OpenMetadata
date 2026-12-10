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
  reports failed shards gets 403 too.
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
6. A condition over all resources refuses every snapshot chart. Every attribute of `testCase` is
   unknown on the copy (see above), so a rule conditioned on owner, domain, tag or team whose
   resources are `All` cannot be judged for `testCase` rows, and default 3 refuses the chart even
   when it counts no test cases. This covers every caller whose roles hold the shipped
   `DomainOnlyAccessPolicy` (through `DomainOnlyAccessRole`); `TeamOnlyPolicy` when it is attached
   to a team the caller belongs to, since its `matchTeam()` becomes an owner condition there; and
   any custom policy of that shape. Domain or team isolation is a common reason to turn on search
   access control. `ReadPolicyFactorySnapshotTest` pins the domain and owner cases. Options: keep
   the refusal, or exclude `testCase` rows from snapshot charts for such callers so the rest are
   counted.
7. `GET /v1/kpi/{name}/kpiResult` and `GET /v1/kpi/{name}/latestKpiResult` are called by a user
   with `VIEW_BASIC` on the KPI, and compute the KPI's chart over the whole copy under
   `AccessScope.system(KPI_EVALUATION)` (`KpiRepository`), as the scheduled KPI evaluation does.
   Options: keep them catalog-wide, as KPI targets are defined over the catalog, or read them in
   the caller's scope like any other chart. Not changed here.

## Consequences
- Two callers can see different totals on the same chart, and a KPI (catalog-wide) can differ from
  a caller's own chart for the same metric.
- Past days are judged with today's policy against each asset's attributes as stored that day, so
  a change of roles redraws the whole history.
- A caller whose policy reaches an unknown leaf gets 403 on snapshot charts. Adding `policyTags`
  and `reviewers` to the copy (and a marker for documents written before) turns the tag and
  reviewer cases into counts; the all-resources case in default 6 depends on `testCase` instead.
  Either changes `DataInsightSnapshotFields` and this record.
- A filtered caller that names an index the server does not manage gets 403 rather than the
  engine's "unknown index" answer.
- The filter is user-specific, so dashboards hit the engine's request cache less.
- A new `DataAssetType`, a new field in `dataInsights/config.json` or a new attribute read by a
  policy leaf needs a row or a column here; `DataInsightSnapshotFieldsTest` fails until it has one.
- `/v1/search/query` on the copy fails for every caller while its default aggregations are on (they
  name fields the copy does not map); callers pass `include_aggregations=false`. Not changed here.
- Scope: the live mappings of `llmModel`, `mcpServer` and `aiApplication` have no `reviewers`
  field and the live `mcpServer` mapping has no `service` field; adding them is not changed here.
