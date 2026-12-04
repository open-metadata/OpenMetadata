# Capability ledger — after backend #49–#58 + connector P0s, UI parity batches, main #147, and gap batch P0–P3

Factual inventory of Apache-facing capabilities vs product status on branch `fix/gap-batch-p0-p3`, code tip **`2d3ff606db2990f5fa8246ed9124c464b802a3a0`** (gap batch P0–P3; PR pending Bai confirmation).

Rewritten 2026-11-06 (M-Next C6) against that tip: baseline head moved from
#72 / `ca7174ff8c95` (≈70 PRs behind); the four conflict rows below were
corrected against router/view code at f78fad5f. Rows not touched by this
rewrite keep their original evidence pins.

This file is an **inventory**, not a license to invent a batch. Status
words only: **Missing | Partial | BehaviorMatched | IntegrationVerified |
ProductVerified**. Collate AI/RDF and other OutOfScope items are **not debt**
unless scope is expanded in writing.

Authority: official OpenMetadata (Apache) REST + docs; evidence in
`BACKEND_01_REVIEW.md` … `BACKEND_10_REVIEW.md` and `PARITY.md`.
Rebuild trees are product evidence, not a second authority.

## How to read

| Column | Meaning |
|---|---|
| Capability | What the product surface does |
| Apache contract | Path / behavior aligned to |
| Product | Where it lives in SmartMetadata |
| Status | Vocabulary above |
| Evidence | PR / REVIEW / test |
| Notes | Partial reason or OutOfScope pointer |

---

## 1. Ingestion metadata runtime (backend-01 · #49)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| MetadataWorkflow lifecycle | Official workflow prepare/run/close | `smartmetadata-ingestion` MetadataWorkflow | BehaviorMatched (unit) | #49 `BACKEND_01_REVIEW` | — |
| MySQL `databaseName` | Apache MySQL source config | MySQL connector config | BehaviorMatched (unit) | #49 | — |
| Kafka Schema Registry 404-only | Official SR error classification | Kafka connector | BehaviorMatched (unit) | #49 | — |
| Source/Processor prepare\|close | Official hooks | Source/Processor base | BehaviorMatched (unit) | #49 | — |
| CLI stack_trace | Official CLI error surface | ingest CLI | BehaviorMatched (unit) | #49 | — |

## 2. Pipeline status writeback (backend-02 · #50)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| Optional `ingestionPipelineFqn` | Pipeline status association | RestClient / workflow | BehaviorMatched (unit) | #50 `BACKEND_02_REVIEW` | — |
| `add_pipeline_status` | `POST/PUT` pipeline status | RestClient | BehaviorMatched (unit) | #50 | Locked by #58 harness |
| running → final writeback | Official status progression | workflow writeback | BehaviorMatched (unit) | #50 | soft-fail |

## 3. Topology / bulk / stale (backend-03 · #51)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| Topology `STAGE_ORDER` | Parent-before-child stages | topology stage order | BehaviorMatched (unit/static) | #51 / #58 | harness locks ranks |
| BulkMetadataRestSink default `useBulk` | Official bulk sink | Bulk sink | BehaviorMatched (unit/static) | #51 / #58 | — |
| SeenSet + deleteStale soft-fail | Stale reconcile | topology | BehaviorMatched (unit) | #51 | — |
| Lineage-before flush | Flush before lineage stage | topology | BehaviorMatched (unit) | #51 | — |

## 4. Lineage / usage (backend-04 · #52)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| LineageDetails `columnsLineage` / pipeline | Lineage PUT details | RestClient / models | BehaviorMatched (unit/static) | #52 / #58 | — |
| Usage DailyCount | `PUT /v1/usage` | RestClient | BehaviorMatched (unit/static) | #52 / #58 | — |
| `delete_lineage_by_name` client | Official delete-by-name | RestClient | BehaviorMatched (unit) | #52 | — |
| Query-log invent | — | — | OutOfScope | #52 | not invented |
| Lineage canvas UI write | Existing lineage PUT (`put_lineage` / MCP `create_lineage`) | Vue canvas connect -> PUT | BehaviorMatched (unit) | partial-lineage-canvas-write / `PARTIAL_LINEAGE_CANVAS_REVIEW.md` | delete API helper only; no delete UI invent |

## 5. Profiler / quality writes (backend-05 · #53)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| EntityProfile write | Profile REST | RestClient | BehaviorMatched (unit/static) | #53 / #58 | — |
| TestCaseResult write | DQ result REST | RestClient | BehaviorMatched (unit/static) | #53 / #58 | — |
| DQ validators (7 ported) | Official data_quality validations (columnValuesToBeAtExpectedLocation, tableColumnNameToExist, tableColumnToMatchSet, tableCustomSQLQuery, tableRowInsertedCountToBeBetween, Column/TableRuleLibrarySqlExpressionValidator) | `validators.py` VALIDATORS + builder (KNOWN_NEXT_BATCH / KNOWN_RULE_LIBRARY removed; unknown fails closed) | BehaviorMatched (unit) | gap batch P0–P3; `test_data_quality_validators.py` | ExpectedLocation reference dataset (fr-cities.json, 50.9 MB) provisioned into the ingestion/airflow images at build time (gh-proxy download, sha256-verified; `SM_LOCATION_SHAPES_PATH` overrides); validator loads it when no shapes are injected, fails closed when absent |
| data_diff bindings (7 types) | Official data_diff service specs (azuresql, clickzetta, databricks, mssql, snowflake, trino, unitycatalog) | `datadiff.py` DATA_DIFF_BINDINGS + table_diff.py registration | BehaviorMatched (unit) | gap batch P0–P3; `test_registry.py`, `test_data_diff_workflow.py` | mysql/postgres have no data_diff spec upstream — unbound, tableDiff fails closed; Mysql/Postgres data_diff modules deleted |
| Profiler / DQ **execution** | Official runner pipelines | `jobs.py` raises | Partial / Gap | PARITY | do not pretend they run |
| Profiler run UI | ProfilerConfigurationPage | read stored results only | Gap | PARITY | residual |

## 6. Classification / Tag / App / dbt (backend-06 · #54)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| Classification / Tag write | `PUT /v1/classifications`, `/v1/tags` | RestClient | BehaviorMatched (unit/static) | #54 / #58 | — |
| App write contract | `PUT /v1/apps` | RestClient | BehaviorMatched (unit/static) | #54 / #58 | — |
| dbt full parser | Official dbt ingestion parser | product | Partial | #54 | intentionally not invented |

## 7. Airflow APIs (backend-07 · #55)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| AirflowRESTClient route catalog | Java client prefixes/endpoints | `smartmetadata-airflow-apis` | BehaviorMatched (unit/static) | #55 / #58 | — |
| MemoryDagStore | In-memory DAG store | package | Partial | #55 | no real scheduler / plugin wheel |
| Production Airflow plugin packaging | Official operator packaging | — | Partial / Gap | #55 / PARITY | — |

## 8. MCP (backend-08 · #56)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| 14 Apache-backed tools | search / entity / lineage / tags / DQ defs / conversation / writes | `smartmetadata-mcp` | BehaviorMatched (unit/static) | #56 / #58 / Partial MCP writes | TOOL_NAMES locked |
| `create_entity` / `patch_entity` / `create_test_case` | Apache write REST (POST/PATCH/CreateTestCase) | MCP | BehaviorMatched (unit) | Partial MCP writes | not ProductVerified |
| Collate AI MCP tools | semantic_search, persona/context, NLQ | — | OutOfScope | #56 / PARITY DROP | OutOfScope this milestone (deliberate) — 12-tool gap is a next-milestone to-do, not permanent; see Next |
| RDF / KG MCP tools | sparql / shacl / ontology / neighborhood / RCA | — | OutOfScope | #56 / PARITY DROP | OutOfScope this milestone (deliberate) — 12-tool gap is a next-milestone to-do, not permanent; see Next |
| Java `/mcp` on slim server | CCL jar registration | unregistered | OutOfScope (intentional) | #56 | slim stays jar-free |

## 9. Settings / UI (backend-09 · #57)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| Policies POST/PUT/DELETE | `/v1/policies` | Vue + api/policies | BehaviorMatched (unit/static) | #57 / #58 | — |
| CP definition add/update | `PUT /v1/metadata/types/{id}` | Vue + customProperties | BehaviorMatched (unit/static) | #57 / #58 | asset values tab unchanged |
| Apps list + detail | `GET /v1/apps` (+`/{id}`) | AppsList/Detail + hub route | BehaviorMatched (unit/static) | #57 / #58 | no marketplace invent |
| Apps marketplace install | Official /marketplace/apps/:fqn/install | AppInstallView + marketplace-app-install route (`router/index.ts:588`) | BehaviorMatched (unit) | P2 B4; AppInstallView.test.ts | Install wizard ends in POST /v1/apps via installApp (`api/marketplaceApps`); not ProductVerified |
| SSO deep config / Persona / Appearance | Official settings forms | SsoSettingsView + AppearanceSettingsView + PersonaListView / PersonaCustomizeView | BehaviorMatched (unit) | `router/index.ts:277-282,317-326`; views + tests | SSO saves via JSON Patch /v1/system/security/config (patchSecurityConfiguration); Appearance saves/resets theme + logo; Persona customize is docStore-backed; not ProductVerified |
| Inbox / admins / online-users / audit | Official inbox + admin + audit surfaces | InboxView + UsersListView (admins) + OnlineUsersView + AuditLogsView | BehaviorMatched (unit) | `router/index.ts:245,256,266,792`; views + tests | Routes + views + read APIs landed (listOnlineUsers, api/auditLogs); inbox websocket live-update not claimed; not ProductVerified |

## 10. Apache positive regression (backend-10 · #58)

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| Offline contract harness | Paths/constants claimed in #49–#57 | `check_apache_positive_regression.py` + verify-rebuild | BehaviorMatched (static/unit) | #58 `BACKEND_10_REVIEW` | not ProductVerified |
| Live catalog / Job C e2e | live HTTP | — | OutOfScope this gate | ADR offline verify | — |

## 11. Connectors & sample data (PARITY; not a fused backend node)

Sampler **Partial** means **metadata-only**: the sampler yields schema and statistics; it does not fetch live sample rows or messages. Live sampling is a next-milestone item (Wave 0 decision (b)).

| Capability | Apache contract | Product | Status | Evidence | Notes |
|---|---|---|---|---|---|
| postgres | Official `database/postgres` DefaultDatabaseSpec (metadata+lineage+usage+profiler+sampler+DQ+data_diff+connection) | `postgres` + lineage/usage/profiler/sampler/DQ (no data_diff — pin has no postgres data_diff spec) | BehaviorMatched (unit); live Partial | t228u/t229u A–B; `test_postgres.py` | Companions (lineage/usage/profiler/sampler/DQ) registered; data_diff cut (gap batch P0–P3): pin has no postgres data_diff spec (exactly 7 specs) — `postgres_data_diff.py` deleted, bindings removed, tableDiff fails closed; extras add psycopg2/GeoAlchemy2/packaging per OM plugins["postgres"]; live Cursor* deferred |
| mysql | Official `database/mysql` DefaultDatabaseSpec full chain | `mysql` + lineage/usage/profiler/sampler/DQ (no data_diff — pin has no mysql data_diff spec) | BehaviorMatched (unit); live Partial | t228u/t229u A–B; `test_mysql.py` | data_diff cut (gap batch P0–P3): pin has no mysql data_diff spec (exactly 7 specs) — `mysql_data_diff.py` deleted, bindings removed, tableDiff fails closed; no collate-data-diff (OM mysql ships it — SM OutOfScope); no cloud-sql invent |
| snowflake | Official `database/snowflake` DefaultDatabaseSpec full chain | `snowflake` + lineage/usage/profiler/sampler/DQ/data_diff | BehaviorMatched (unit); live Partial | t228u/t229u A–B; `test_snowflake.py` | Uses `snowflake.connector` (extra pin); OM setup.py pins snowflake-sqlalchemy — documented residual, not thinner chain |
| Snowflake semantic views (discovery + lineage + metrics) | Official snowflake semantic_view_lineage.py + semantic_view_metrics.py + metadata integration (TableType.SemanticView, Metric entities) | `snowflake_semantic.py` + SnowflakeSource + SnowflakeLineageSource + MetricRecord/sink | BehaviorMatched (unit) | gap batch P0–P3; `test_snowflake_semantic.py`, `test_snowflake_semantic_lineage.py` | Gated on includeSemanticViews (+ view lineage for lineage); non-Enterprise skips gracefully; no Java/UI |
| kafka | Official `messaging/kafka` BaseSpec (metadata+sampler+connection; schema supportsProfiler) | `kafka` metadata + `KafkaSampler` (RedpandaSampler mirror) + connection flags | BehaviorMatched (unit); live kafka-python fetch Partial | t228u/t229u A; `test_kafka.py` | Form was narrow by 1 field vs Redpanda at f78fad5f (securityProtocol missing; official Kafka 16 attrs vs Redpanda 14, product had it reversed); sampler/reader/backend passthrough at parity, only prepare() connection-test differs (M-Next B7). Form gap closed in #143 (`connectionFields.ts` adds securityProtocol, shared with Redpanda). Extra stays kafka-python (code path); OM confluent-kafka[schemaregistry] residual documented — not invent switch |
| Databricks (full chain) | OM `database/databricks` service_spec | `databricks` + lineage/usage/profiler/DQ/data_diff + UI tile | BehaviorMatched (unit) | CONNECTOR_DATABRICKS_UC_PLAN.md; tests | OSS locked Bernie t210u; live Usage aggregation Partial until CursorUsageReader IntegrationVerified |
| Unity Catalog (full chain) | OM `database/unitycatalog` service_spec | `unitycatalog` + lineage/usage/profiler/DQ/data_diff + UI tile | BehaviorMatched (unit) | same plan + tests | Separate tile; includeMetricViews; same OSS |
| Doris (full chain) | OM `database/doris` service_spec (metadata+lineage+connection; schema supportsProfiler) | `doris` + lineage/profiler/DQ + UI tile | BehaviorMatched (unit) | CONNECTOR_DORIS_MSSQL_PLAN.md; tests | No invent Usage/DataDiff/sampler_class; OSS pydoris==1.2.0 + PyMySQL live; job execution Partial |
| MSSQL (full chain) | OM `database/mssql` service_spec (metadata+lineage+usage+sampler+data_diff+connection) | `mssql` + lineage/usage/profiler/sampler/DQ/data_diff + UI tile | BehaviorMatched (unit) | CONNECTOR_DORIS_MSSQL_PLAN.md; tests | OSS sqlalchemy-pytds~=1.0 (+ optional pyodbc/pymssql); no collate-data-diff; live Cursor* IntegrationVerified deferred |
| MSSQL synonyms (`includeSynonyms`) | Official mssql synonyms.py + prepare()/get_table_aliases() | `mssql_synonyms.py` + MssqlSource.prepare + TableRecord.aliases | BehaviorMatched (unit) | gap batch P0–P3; `test_mssql_synonyms.py` | Flag-off = no discovery; sweep failure never aborts run; cap 5000; aliases carried into table payload |
| Redshift (full chain) | OM `database/redshift` service_spec (metadata+lineage+usage+profiler+connection; schema supportsSystemProfile) | `redshift` + lineage/usage/profiler/DQ + `RedshiftSystemMetricsComputer` + UI tile | BehaviorMatched (unit); live Partial | t228u/t229u C; CONNECTOR_DATABASE_P0_PLAN; `test_redshift.py` | OSS sqlalchemy-redshift~=1.0.0 + psycopg2-binary + GeoAlchemy2; no collate-data-diff; SystemProfile path wired (unit); live Cursor* deferred |
| MariaDB (full chain) | OM `database/mariadb` service_spec (metadata+lineage+profiler+connection) | `mariadb` + lineage/profiler/DQ + UI tile | BehaviorMatched (unit) | CONNECTOR_DATABASE_P0_PLAN.md; tests | OSS PyMySQL; no Usage invent; job execution Partial |
| Greenplum (full chain) | OM `database/greenplum` service_spec (metadata+lineage+connection; schema supportsProfiler) | `greenplum` + lineage/profiler/DQ + UI tile | BehaviorMatched (unit) | CONNECTOR_DATABASE_P0_PLAN.md; tests; parity cleanup | OSS COMMONS postgres; **no Usage invent** — UsageEventRow/UsageReader scaffolding removed (OM has no Greenplum Usage; no `greenplum-usage` registration) |
| Timescale (full chain) | OM `database/timescale` service_spec (metadata+lineage+usage+sampler+connection) | `timescale` + lineage/usage/profiler/sampler/DQ + UI tile | BehaviorMatched (unit) | CONNECTOR_DATABASE_P0_PLAN.md; tests | OSS postgres-family; no data_diff invent; live Cursor* deferred |
| Superset (full chain) | OM `dashboard/superset` BaseSpec (metadata+connection; API mode) | `superset` + dashboardService/chart/dashboard + UI | BehaviorMatched (unit) | Dashboard P0 | DB connection oneOf deferred; no lineage/usage invent |
| Metabase (full chain) | OM `dashboard/metabase` BaseSpec (metadata+connection) | `metabase` + dashboardService/chart/dashboard + UI | BehaviorMatched (unit) | Dashboard P0 | live IntegrationVerified deferred |
| S3 (full chain) | OM `storage/s3` BaseSpec (metadata+sampler+connection; schema awsConfig required) | `s3` + storageService/container + UI tile + sampler registration | BehaviorMatched (unit); live boto3 Partial | Storage S3 P0 | live IntegrationVerified deferred |
| Redpanda (full chain) | OM `messaging/redpanda` BaseSpec (metadata+sampler+connection; schema bootstrapServers required) | `redpanda` + messagingService/topic + UI tile + sampler registration | BehaviorMatched (unit); live consumer Partial | Messaging Redpanda P0 | live IntegrationVerified deferred |
| Prefect (full chain) | OM `pipeline/prefect` BaseSpec (metadata+connection; schema hostPort+authType required) | `prefect` + pipelineService/pipeline + UI tile | BehaviorMatched (unit); live HTTP Partial | Pipeline P0 | live IntegrationVerified deferred |
| Dagster (full chain) | OM `pipeline/dagster` BaseSpec (metadata+connection; schema host required) | `dagster` + pipelineService/pipeline + UI tile | BehaviorMatched (unit); live GraphQL/`dagster_graphql` Partial | Pipeline P0 | live IntegrationVerified deferred |
| ~100 other official connectors | `service_spec.py` families | absent | Gap / Missing | PARITY | **do not invent sprawl as next batch without written scope** |
| Sample-data one-click | official sample stack | seed via API / ingest | Gap | PARITY | — |

## 12. UI residuals (PARITY; not invent)

| Capability | Status | Notes |
|---|---|---|
| Insights KPI CRUD | BehaviorMatched (unit) | `api/kpi.ts` POST/PUT/PATCH/DELETE + result GETs; `PARTIAL_KPI_CRUD_REVIEW.md` |
| Insights KPI history **charts** / app analytics | Partial / OutOfScope invent | result GET helpers exist; chart UI + web-analytics residual |
| Profiler run UI | Gap | runner residual |
| Ingestion `PIPELINE_TYPES` | BehaviorMatched (unit) | `PIPELINE_TYPES` = metadata/usage/lineage/profiler/TestSuite; `AGENT_KINDS_BY_SERVICE` from OM service_spec classes; PipelinesListView type select; sourceConfig/cliWorkflow lineage/usage mappings | t228u/t229u D; Vitest agentKinds/sourceConfig/cliWorkflow/PLV |
| Agents UI (pipeline-type Agents UX) | BehaviorMatched (unit) | Create-pipeline modal pipelineType select filtered by `agentKindsForService` (OM service_spec); no AutoClassification/dbt invent | t228u/t229u D |
| SSO / Persona / Appearance | BehaviorMatched (unit) | SsoSettingsView + AppearanceSettingsView + Persona views landed with save paths (see §9); not ProductVerified |
| Knowledge / Context Center / Ontology | BehaviorMatched (unit) | context-center routes (`router/index.ts:447-450`) + 5 shells + articles/memories/documents/filter/integrations views; govern/ontology explorer + studio routes (`router/index.ts:534-543`); relations graph wired into GlossaryDetailView (A3); not ProductVerified |
| Collate AI / RDF (NLQ, persona/user context, semantic search, SPARQL MCP tools) | OutOfScope | unchanged — the tools are not built; NLQ search routes to /v1/search/nlq/query (BE-Q1), not a Collate AI tool. MCP gap is a next-milestone to-do (Wave 0 decision (c)), not permanent OutOfScope |

---

## OutOfScope (not debt)

- Collate AI / NLQ / persona context MCP tools (this milestone; next-milestone to-do, not permanent)
- RDF / SPARQL / SHACL / ontology MCP tools (this milestone; next-milestone to-do, not permanent)
- Connector sprawl (~102) as an unscoped “must finish next”
- #18 purge branch as merged reality
- Copying CCL React / `openmetadata-mcp` / CCL airflow-apis
- Marking anything ProductVerified / IntegrationVerified without live proof

## Partial (honest leftovers)

- Airflow MemoryDagStore / real scheduler / plugin wheel
- dbt full parser
- ~~MCP `create_entity` / `patch_entity` / `create_test_case`~~ → BehaviorMatched (unit); see Partial MCP writes
- Profiler/DQ **execution** (`jobs.py` raises)
- ~~Insights KPI CRUD beyond list~~ → BehaviorMatched (unit); see `PARTIAL_KPI_CRUD_REVIEW.md` (history charts / app analytics / write UI still residual or OutOfScope)
- Live IntegrationVerified / ProductVerified for #49–#58 claims
- postgres / mysql / snowflake full DefaultDB chain + Kafka Sampler: **BehaviorMatched (unit)** on branch `cursor/p0-om-full-chain-agents-a-d` (t228u/t229u); live IntegrationVerified deferred; extras honesty: kafka-python vs OM confluent; snowflake.connector vs OM snowflake-sqlalchemy; no collate-data-diff
- Redshift SystemProfile: **BehaviorMatched (unit)** via `RedshiftSystemMetricsComputer` (t228u C); Databricks SystemProfile still Partial if undeclared; live deferred
- UI PIPELINE_TYPES + Agents UX: **BehaviorMatched (unit)** (t228u/t229u D); sampler remains capability not pipelineType agent

## Next (optional; require written scope)

- (done) MCP write tools without inventing payloads — BehaviorMatched unit
- (done) Insights KPI CRUD client — BehaviorMatched unit
- MCP tool gap (12 tools with no product equivalent, §8) — clean-room self-built within CCL bounds, next milestone (Wave 0 decision (c))
- Profiler/DQ execution ADR
- (done 2026-10-30) Databricks + Unity Catalog full chain after Bernie t210u named type + OSS
- Further connector families **only after Bernie names type + OSS client**
- Alma tip: Dockerfile ARG fix on main `1f737fb` (#63); product stack was @ `bed0b267` + local hot-fix before that merge

## Pointers

- Matrix / stop-list: [PARITY.md](./PARITY.md)
- Per-slice reviews: `BACKEND_01_REVIEW.md` … `BACKEND_10_REVIEW.md`
- Product run path: [PRODUCT_PATH.md](./PRODUCT_PATH.md)

- (done 2026-10-30) Doris + MSSQL full chain after Bernie t215u named types + OSS lock
- (done 2026-10-30) Database P0 Redshift/MariaDB/Greenplum/Timescale full chain after Bernie t219u
- (shipped 2026-11-01) Storage S3 P0 full chain after Bernie t225u
- (shipped 2026-11-01) Messaging Redpanda P0 full chain after Bernie t225u
- (shipped 2026-11-01) Pipeline P0 Prefect+Dagster full chain after Bernie t225u; next leftovers other messaging/pipeline tiles
- (cleanup 2026-11-01) Parity review: Greenplum anti-invent Usage scaffold; Dagster UI host||hostPort reload; ledger Partial honesty for postgres/mysql/snowflake/kafka
- (docs tip sync 2026-11-01) Ledger header → #72 / `ca7174ff8c95.`; residual honesty: Redshift SystemProfile Partial, PIPELINE_TYPES metadata-only, Agents UI Gap
- (rewrite 2026-11-06, M-Next C6) Ledger header → #142 / `f78fad5f2b`; corrections: Context Center DROP → landed routes + views; marketplace install OutOfScope → landed (POST /v1/apps); PARITY:79 residual list → all landed; postgres "Companions registered" → data_diff unregistered (C2); Kafka wording narrowed per M-Next B7 (form narrow 1 field, sampler at parity).
- (Wave 0 Track 2, 2026-11-06) Sampler Partial defined (§11: metadata-only, no live row/message fetch); kafka row "in-flight A-batch" → #143 landed; MCP OutOfScope time-bound to this milestone, 12-tool gap to next milestone (§8/§12/OutOfScope/Next).
- (header sync 2026-11-06, Wave 0) Ledger header → #147 / `2c1b46261ccd`; Wave 0 landed: T1 Data Diff #145, T2 lean-forms database tier + SSO iSmart #146, T3 upstream P0+P1 ports incl. S4 whole #147 (body rows already updated by those tracks).
- (in progress 2026-11-01) t228u/t229u A–D: Kafka Sampler; PG/MySQL/Snowflake full chain; Redshift SystemProfile; Agents/PIPELINE_TYPES — ledger rows updated BehaviorMatched (unit); tip/PR pending merge

- (gap batch P0–P3, 2026-12-04) DQ 7 validators ported + KNOWN_NEXT_BATCH/KNOWN_RULE_LIBRARY removed; MSSQL synonyms; Snowflake semantic views/lineage/metrics; data_diff cut to pin's 7 specs (mysql/postgres unbound, modules deleted); postgres/mysql rows corrected; header → batch branch code tip `2d3ff606`.
