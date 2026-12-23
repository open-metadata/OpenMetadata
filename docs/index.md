# Documentation Index

The map to OpenMetadata's written knowledge — design docs, plans, generated references, and the
reference docs that live *outside* `docs/` (in the UI, ingestion, and bootstrap trees). Use it to
find an existing doc before reverse-engineering the code or guessing.

**Freshness** was verified against the working tree on **2026-07-24** (not inferred from age — each
verdict cites an artifact that was checked to still exist):

- **CURRENT** — its load-bearing references still exist and match the code.
- **STALE** — it references paths/classes/flags that no longer exist.
- **SUPERSEDED** — a newer doc or implementation replaced it (named in the row / footnotes).
- **⚠** — CURRENT overall, but with a specific caveat in the footnotes below.
- **by construction** — regenerated from source and CI-gated, so it cannot drift from its source.

> This index lists one file each; it does not move or relink anything (migration is out of scope).

## Start here — root guides (not under `docs/`)

| Guide | What it is |
|---|---|
| `AGENTS.md` | Always-loaded session guidance for every harness; the pointer index to `.claude/rules/*` and skills. `CLAUDE.md` and `.github/copilot-instructions.md` are symlinks to it |
| `ARCHITECTURE.md` | System map — modules, the request/ingestion/search paths, the invariants that hold |
| `DEVELOPER.md` | How to build, test, and add an entity or connector (end-to-end checklists) |
| `REVIEW.md` | The review bar every PR is held to — logic defects, test gaps, and the intent/trade-off ("is the change worth it?") framing reviewers apply |
| `CONTRIBUTING.md` | Contributor guide — best practices for a PR (why it is needed, tests that prove it, alternatives and trade-offs), what to check before asking for review (metadata check, green CI, review-bot threads), and setup pointers |

## Backend & platform design docs (`docs/`)

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| [OpenSearch embedding upgrade](opensearch-embedding-upgrade.md) | Repair and recreation steps for entity mappings | Upgrading Semantic Search on OpenSearch | 2026-12-14 | CURRENT |
| `docs/impersonation-design.md` | Bot→user impersonation: `updatedBy`=user / `impersonatedBy`=bot, gated by `allowImpersonation` + RBAC `Impersonate` policy scoping | Touching bot impersonation auth — the flag, `BotImpersonationPolicy` seeds, `checkImpersonationAuthorization` (§4.4 is authoritative) | 2026-06-16 | CURRENT ⚠¹ |
| `docs/settings-config-source-design.md` | Which source wins for settings defined in both yaml/env and `openmetadata_settings`: AUTO/ENV/DB modes, per-field three-way merge, write guard (409), secrets at rest, the cross-server watcher, status/adopt API | Touching a dual-source setting (auth, authorizer, email, base URL, SCIM, MCP, app), `config/source/*`, `SettingsCache` seeding, or the security settings endpoints | 2026-10-06 | CURRENT |
| `docs/jwt-signing-key-rotation.md` | Operator guide for rotating the JWT signing key: new key pair, restart, `regenerate-bot-tokens`, exit codes, what users, PAT holders and JWKS consumers must do | Rotating the signing key or changing `regenerate-bot-tokens` | 2026-11-06 | CURRENT |
| `docs/fernet-key-rotation.md` | Operator guide for rotating the Fernet key: two rolling restarts, `rotate-fernet-key` report and `--apply`, exit codes, the checks before and after the old key leaves, rollback and leak response | Rotating `FERNET_KEY`, changing `rotate-fernet-key`, or adding a place that stores Fernet tokens | 2026-11-09 | CURRENT |
| `docs/secret-path-migration.md` | Operator guide for moving external-secrets-manager secrets after `clusterName` or the prefix changes: `migrate-secret-paths` report, `--apply`, `--delete-old`, report columns, exit codes, what stays behind | Changing the cluster name or secrets prefix, restoring a database into another deployment, or changing how secret ids are built | 2026-12-16 | CURRENT |
| `docs/session-management-multi-node-design.md` | Shipped multi-node server-side session + websocket system: shared JDBC/Redis store, `OM_SESSION` cookie, session-bound JWTs, CAS refresh | Working on login/refresh/logout across pods, `SessionService`/`SessionStore`, JWT session validation, websocket handshake | 2026-06-03 | CURRENT |
| `docs/sso-integration-testing.md` | The `Sso*IT` harness: in-JVM mock OpenID provider, headless SSO browser, config swap and session-state injection; the rules for new SSO tests and their coverage | Writing or debugging an SSO integration test — `MockOidcProvider`, `SsoBrowser`, `SecurityConfigSwap` | 2026-10-21 | CURRENT |
| `docs/streamable-logs.md` | S3/MinIO-backed streamable ingestion logs: HTTP append/close, `partial.txt`→`logs.txt`, SSE live tail, abandoned-run sweeper | Working on ingestion log storage/streaming — `S3LogStorage`, `LogStorageInterface`, `/logs/{fqn}/{runId}` endpoints | 2026-05-15 | CURRENT |
| `docs/ingestion-log-streaming.md` | Live log tail over SSE: `LogStreamEvent` schema, resume cursors, one shared reader per run, and the limits that bound every stream | Building or debugging a client that tails ingestion logs live — `/logs/{fqn}/stream/{runId}`, `IngestionLogTailer`, `LogStreamSettings` | 2026-08-10 | CURRENT |
| `docs/rdf-local-development.md` | Run RDF/knowledge-graph support locally with Apache Jena Fuseki — startup scripts, env vars, `rdf.*` config, `/api/v1/rdf/*`, `RdfIndexApp` | Setting up or debugging local RDF/Fuseki development | 2026-07-16 | CURRENT |
| `docs/rdf-fuseki-image-release.md` | The published `openmetadata/fuseki` image of record — where it is built and tagged, the pinned tag, the environment OpenMetadata needs, the readiness probe and its failures, cutover from the retired in-repo image | Moving the Fuseki image pin; deploying Fuseki; debugging "RDF storage is not ready"; migrating off the in-repo image or an upstream Jena | 2026-10-14 | CURRENT |
| `docs/rdf-production-setup.md` | Production sizing/tuning for a remote Fuseki triple store — TDB2 heap vs page-cache, batch/timeout, weekly recreate, compaction | Sizing, scheduling, or troubleshooting a prod Fuseki deployment; tuning RDF bulk-write | 2026-07-16 | CURRENT |
| `docs/rdf-ontology-contract.md` | RDF predicate availability, canonical lineage direction, extension key/value projection, and contract tests | Adding RDF predicates or upgrading an existing RDF store | 2026-09-08 | CURRENT |
| `docs/rdf-scale-validation.md` | Full catalog RDF rebuild, query latency, resource sampling, interrupted rebuild, and restart validation | Reproducing RDF capacity measurements or evaluating #32057 | 2026-09-08 | CURRENT |
| `docs/csv-relation-types-plan.md` | Carry glossary term relation types through CSV export/import via a `relationType:termFQN` prefix (default `relatedTo`) | Modifying glossary CSV round-tripping — `CsvUtil.addTermRelations`, `GlossaryRepository.getTermRelationsFromCsv` | 2026-03-17 | CURRENT |
| `docs/auto-classification/add-support-for-another-entity.md` | Step-by-step: extend auto-classification (PII + sample data) to a new entity across schema/Java/Python/UI via the `EntityAdapter` registry | Adding auto-classification/sample-data support for a new entity type | 2026-05-19 | CURRENT |
| `docs/prometheus-metric-migration.md` | Canonical Prometheus meter names, units and monitoring queries for a mixed-version rollout | Updating scrape rules, latency dashboards, CPU or Jetty alerts | 2026-11-26 | CURRENT |
| `docs/perf/lineage-scale-validation.md` | Lineage scene p95, first-render and map-interaction benchmark, plus per-API latency recorded from every Java suite, the nightly trend page and regression gate, and benchmarking a `scripts/lineage_seed` graph: what each scenario measures, why cold vs warm differs, the `jpw.lineage.*` / `jpw.bench.*` knobs | Running or reading the lineage scale benchmark — `LineageScenePerformanceScaleIT`, `ApiLatencyRecorder`, `benchmark_trend.py`, `scripts/lineage_seed`, `compare_benchmark_metrics.py`; evaluating #32050 | 2026-10-21 | CURRENT (no numbers published yet) |
| `docs/auto-classification/model-provisioning.md` | Provision spaCy models for Auto Classification before a workflow runs | Building an air-gapped classification environment or a tailored ingestion image | 2026-09-22 | CURRENT |
| `docs/perf/cdn-deployment-guide.md` | AWS design proposal: per-customer/per-release UI bundles from one CloudFront + S3 via an embedded CloudFront Function router (no Lambda@Edge) | Planning/reviewing CDN delivery of the UI bundle + per-customer version pinning — infra design, not existing code | 2026-05-25 | CURRENT (unimplemented proposal) |

## Decision records (`docs/decisions/`)

Dated, append-only records of the choices that shape the code. `ls docs/decisions/` is their
index, so only the entry point is listed here. A comment citing `ADR:<date>-<slug>` points at
`docs/decisions/<date>-<slug>.md`; read it before re-deciding what it settled.

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| `docs/decisions/README.md` | When a PR needs a record, the record format, `ADR:` citations (also into Collate's repos), and what checks them | Writing or citing a record; a choice in the code looks arbitrary | 2026-10-08 | CURRENT |
| `specs/tla/README.md` | Executable TLA+ formal specifications (`PolicyPushdownBounds`, `RbacAuthorizationModel`, `RbacCacheConsistency`) verified by TLC in the backend unit tests (`TlaSpecificationsTest`) | Modifying RBAC policy compilation, `SubjectCache`/`PolicyPushdownCache` invalidation, or adding formal specs for stateful/concurrent protocols | 2026-11-30 | CURRENT |

## Plans & specs (`docs/plans/`, `docs/superpowers/`)

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| `docs/plans/2026-11-12-glossary-term-properties.md` | Glossary term properties design. A term declares typed properties and their values, and chooses per property whether the terms below inherit them. Covers the write rules, the property lifecycle including deleting an inherited property at the top, backward compatibility, permissions and limits | Building or reviewing a glossary term properties PR, or deciding where per-term metadata belongs | 2026-11-12 | CURRENT (design for review, implementation not started) |
| `docs/plans/2026-10-14-organizational-ontology-design.md` | Approved pre-release scope: native ontology entities, whole-release workflow approval, immutable SQL captures, activation/rollback and active-only Fuseki; metadata labels are a separate follow-up, imports and per-definition reviews are excluded | Planning Ontology Studio's entity boundaries, storage, publication lifecycle, glossary Relations Graph continuity and readiness gates | 2026-10-15 | CURRENT (implementation and validation in progress; baseline `d099f6f553b`) |
| `docs/decisions/2026-10-15-fuseki-holds-only-the-active-ontology-release.md` | Active-release graph isolation, transactional activation delivery, rollback and rebuild behavior | Changing ontology publication or Fuseki projection | 2026-10-15 | CURRENT (accepted contract; implementation and validation in progress) |
| `docs/plans/2026-10-30-native-ontology-studio-correctness.md` | Consolidated native authoring/publication improvements and dispositions of all 57 prototype-v7 differences | Assessing Studio scope, shared classic/AI UI and deferred prototype capabilities | 2026-10-30 | CURRENT |
| `docs/native-ontology-csv.md` | The native ontology CSV: header, row kinds, cell syntax, strictness, limits, and canonical write | Reading or writing ontology CSV, or changing import or export formats | 2026-10-22 | CURRENT |
| `docs/decisions/2026-10-17-glossaries-do-not-own-ontology-models.md` | Retirement of unreleased glossary ontology fields and modeling tools; released relations, vocabulary identity and native ontology storage remain | Changing glossary/native model boundaries or cleaning development data | 2026-10-17 | CURRENT |
| `docs/plans/2026-10-07-fuseki-native-reasoning.md` | Design and nine implementation phases for reasoning packaged in the `openmetadata/fuseki` image built in the open-metadata/jena fork (reasoner worker JVMs with an owned HermiT build plus ELK, no sidecar): rule-input fixes, full ontology semantics, asset mappings, snapshots/freshness, memory budget and container sizing, HTTP/MCP contracts, open decisions | Historical context for the in-image worker design, its measurements and the typed reasoning contract it introduced | 2026-11-23 | SUPERSEDED (by `docs/decisions/2026-11-23-reasoning-runs-in-an-external-provider-that-publishes-into-jena.md`) |
| `docs/decisions/2026-11-23-reasoning-runs-in-an-external-provider-that-publishes-into-jena.md` | Planned `ReasoningProvider` publishes derived facts into Fuseki under `graph/inferred/<generation>/` behind a pointer graph. Konclude handles OWL 2 DL and Jena evaluates rules | Designing the provider integration, inferred graphs, reasoning freshness or the reasoning MCP tools | 2026-12-11 | CURRENT (accepted provider design) |
| `docs/decisions/2026-12-10-retire-the-rdf-inference-app-and-rule-api.md` | Retirement of the scheduled inference app and rule API, historical inference reads, and future refresh coordination | Upgrading RDF deployments or designing provider refresh scheduling and its maintenance exclusion | 2026-12-11 | CURRENT |
| `docs/plans/2026-01-27-search-indexing-stats-redesign.md` | Rework `SearchIndexingApp` stats into a per-stage pipeline model (`StageStatsTracker`/`StageCounter`), index-alias promotion, vector bulk processor | Before touching search reindex stats, `search_index_server_stats`, index promotion, vector indexing | 2026-01-29 | CURRENT (shipped design) |
| `docs/plans/2026-10-06-database-search-indexing-design.md` | Design for a shared search/Jena projection manager: Java interfaces, dependency rules, durable delivery, safe rebuilds and working app adapters; documents today's in-place reindex, shared write routes, the 2026-10-10 decision that search is eventually consistent and the 2026-10-11 scheduled repairs of search and RDF that replace both weekly reindexes | Centralizing live/rebuild execution, removing routine schedules and deferring app deprecation while preserving API contracts; before changing how a reindex picks in-place vs new indexes, or how search repairs itself | 2026-10-15 | ACCEPTED (implemented by the 2.2 stack #35570–#35577) |
| `docs/plans/2026-10-06-database-projection-implementation.md` | Ordered implementation and verification of the shared search/RDF projection design | Tracking transaction coverage, repository ownership, test consolidation and rollout gates | 2026-10-15 | IN PROGRESS (capture batching, extension capture, prefix-fact FQN capture, buffered point membership, savepoint-free single-statement capture, consumer-driven retention, in-place reindex, shared write routes, stored partition start keys, outage-safe recovery for search and RDF (reliability step 1), eventually consistent search writes off the API path (step 2) and repair and recovery — checked propagation, scheduled single-runner repair, empty-cluster rebuild, dual writes during rebuilds, no forced refresh, weekly reindex retired (step 3) and the scheduled RDF repair with the weekly RDF reindex retired (step 4) implemented in the 2.2 stack #35570–#35577; set-based header cost, remaining write coverage, delivery and rollout gates remain open) |
| `docs/plans/2026-06-22-bulk-deletion-redesign.md` | Fast, orphan-free, resumable service-level recursive hard-deletion by id-set; self-audits what landed on `main` vs remaining gaps | Before working on recursive/bulk deletion, `entity_relationship` orphan cleanup, the deletion-lock gate | 2026-06-26 | CURRENT (shipped design) |
| `docs/plans/2026-12-21-python-test-selection-design.md` | End-to-end design of the Python test layout, inventory, affected-test selector and assertion-smell guard: selection rules, measured selection sizes, CI events, alternatives, rollout state and the open merge-queue shard-path blocker | Before changing `select_python_tests.py`, `python_test_inventory.py`, the `python-unit` action's `select-tests`/smell steps, or wiring selection into CI | 2026-12-21 | CURRENT (implemented on the #40259 stack; `ci-pr.yml` wiring pending) |
| `docs/plans/2026-12-09-python-test-layers.md` | Python test layer map from `ingestion/.importlinter`, the mirrored test layout, the test inventory (placement and assertion smells), consumers, shared fixtures and exceptions | Before moving ingestion tests, changing shared test fixtures, or designing Python affected-test selection | 2026-12-09 | DRAFT (awaiting review) |
| `docs/plans/2026-09-17-entity-repository-epic.md` | The `EntityRepository` decomposition epic (#32946): why PR #33248 was closed, the measured baseline on `main`, the ~20-PR salvage inventory, the 13-pain list, and the wave order | Before touching `EntityRepository` or picking up any #32946 sub-issue; to find which salvage PR already covers a bug/perf fix from #33248 | 2026-09-17 | CURRENT (active plan) |
| `docs/plans/2026-10-07-policy-revocation-cache-invalidation.md` | Fix plan for #34826: post-commit authorization invalidation, MCP cleanup, shard retirement, and provider verification | Investigating stale authorization after a policy rule is removed, especially MCP-first requests | 2026-10-13 | CURRENT (review follow-up, acceptance coverage, and ADR recorded in section 10) |
| `docs/plans/2026-11-09-list-access-scope-design.md` | Design for row access on every list API: the caller's policies compile into one SQL predicate that a required `AccessScope` on `Filter<T>` carries into every list, count, history and time-series query, with the per-row check kept only for inexact plans. Covers the type sketch, the code facts any implementation must handle, alternatives and a nine-step migration | Before changing how list, count, history or search endpoints apply roles, policies or domains, or before touching `RowDecisionGate`, `ListFilter.getCondition`, `ListCountCache` or `RBACConditionEvaluator` | 2026-11-13 | CURRENT (partly implemented: the compiler, the renderer and the `EntityResource` list paths, per ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies; baseline `65d1a07dcdd`) |
| `docs/superpowers/specs/2026-06-22-logviewer-modal-design.md` | Design spec for the reusable `LogViewerModal` (dark terminal modal over `@melloware/react-logviewer`); self-marked "Implemented; revised 2026-06-24" | Before modifying `LogViewerModal`, its log-level parser, theming, or streaming container/hook | 2026-07-16 | CURRENT |
| `docs/superpowers/plans/2026-06-22-logviewer-modal.md` | Original TDD build plan for `LogViewerModal` (built-in LazyLog search, `CopyToClipboardButton`) | Historical context only — the shipped component follows the revised spec, not this plan | 2026-07-16 | SUPERSEDED ² |

## Generated references (`docs/generated/`)

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| `docs/generated/entity-index.md` | Auto-generated: 91 first-class entities → schema JSON, Java POJO, Python model, TS type, REST resource class | Locate every codegen artifact / the REST resource for an entity without grepping four trees | 2026-10-15 | CURRENT (by construction) ³ |
| `docs/generated/api-reference.md` | Auto-generated: all 1961 REST endpoints (method + path + `@Operation` summary) grouped by resource package | Find an endpoint's exact path/method, or enumerate a package's routes without reading JAX-RS classes | 2026-10-15 | CURRENT (by construction) ³ |

## Repo audit & quality (`docs/`)

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| `docs/golden-principles.md` | 8 candidate repo-wide invariants (DRAFT for ratification), each with a measured adherence number + reproducing command | Cite/enforce an invariant (acyclic modules, ServiceSpec contract, generated-as-sink, no bare `except:`, …) | 2026-07-24 | CURRENT |
| `docs/tech-debt.md` | Prioritized (impact÷size, 3 tiers) ledger of 21 audit findings, each with location, size, and agent-fixability | Pick up a bounded cleanup, or understand a known structural debt before working near it | 2026-07-24 | CURRENT |
| `docs/quality.md` | One evidence-cited quality grade (A–C / Not assessed) per Maven module | Gauge a module's structural health / known debt before a large change | 2026-07-24 | CURRENT |

## Assets (`docs/assets/`)

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| `docs/assets/` (4 PNGs) | Architecture/marketing diagrams for the "Open Context Layer for AI" — hero, architecture, context graph, memory-primitives | Editing the root `README.md` visuals | 2026-06-10 | CURRENT (sole consumer: root `README.md`) |

## UI reference docs (outside `docs/`)

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| `openmetadata-ui/src/main/resources/ui/DEVELOPER_HANDBOOK.md` | **UI folder structure + file naming spec.** Layers (`components/`, `pages/`, `rest/`, `utils/`, `hooks/`) stay top-level, grouped inside by `domain/feature/`; five domains (`discovery`, `governance`, `observability`, `insights`, `platform`) with cross-cutting features at the domain level. New files use one stem + role suffix (`GlossaryList.tsx`, `.types.ts`, `.utils.ts`, `.test.tsx`); legacy uses `.component.tsx`/`.interface.ts`. Also covers imports, barrels, routing and state locations | **Before creating any new file under `ui/src/`**, or when deciding where code belongs | 2026-08-21 | CURRENT |
| `openmetadata-ui/UI_PR_REVIEW_GUIDELINES.md` | What a review of a UI pull request checks: type safety, i18n, design-system use, React patterns, file naming (`.types.ts` for new files) | Reviewing a UI PR, or before asking for review of one | 2026-10-06 | CURRENT |
| `openmetadata-ui/src/main/resources/ui/specs/` | **Machine-readable design system** (41 files). `README.md` declares two stacks — **go-forward = UntitledUI + Tailwind (`tw:`)**, **legacy (deprecated) = Ant Design + Less** — plus `foundations/*` (color, spacing, typography, radius, elevation, motion), `tokens/*` (Tailwind-utility + master token reference), `untitled/*` (go-forward component specs), and legacy `components/*` | **Before writing or modifying any UI code** — start at `specs/README.md`, then the `foundations`/`tokens` and the `untitled/<component>.md` (or legacy `components/*`) spec for what you touch | 2026-07-27 | CURRENT ⁶ |
| `openmetadata-ui/src/main/resources/ui/docs/colors.md` | Semantic color-token system (`tw:bg-primary`, `tw:text-fg-*`, `tw:border-*`) with light/dark values + the mandatory `ring`→`border` migration (§2.3.1) | Before writing/reviewing any Tailwind color class or dark-mode styling, or when tempted to use `ring-*` or a raw hex | 2026-07-23 | CURRENT |
| `openmetadata-ui/src/main/resources/ui/docs/formutils.md` | The modern react-hook-form + react-aria form stack (`FieldProp`, `getField`/`FormFields`/`HookForm`) vs the legacy antd `@utils/formUtils` API | Before building/modifying any UI form — which API to use, and wiring to `useFormDrawerWithHook` + a pure transform | 2026-07-15 | CURRENT |
| `openmetadata-ui/src/main/resources/ui/docs/hover-cards.md` | Entity hover cards: the per-type config (`family`, `fields`, `toCard`, `liveFacts`), the registry on `EntityUtilClassBase.getHoverCardConfig`, the minimal card, and how Collate registers its types | Before adding or changing what an entity's hover card shows, or registering a Collate type | 2026-12-11 | CURRENT |
| `openmetadata-ui/src/main/resources/ui/playwright/docs/` | Auto-generated E2E test-coverage catalog (`README.md` + Discovery/Governance/Integration/Observability/Platform) mapping component → spec file → scenarios | Check what UI behavior is already E2E-covered before writing Playwright tests or reasoning about gaps | 2026-03-09 – 2026-07-16 | CURRENT (by construction) ³ |

## Ingestion & bootstrap reference (outside `docs/`)

| Doc | Purpose | Read when | Modified | Freshness |
|---|---|---|---|---|
| `ingestion/docs/design/ingestion-diagnostics.md` | DEBUG-gated ingestion diagnostics subsystem (operation registry, watchdog, heartbeat, memory tracker, HTTP introspection, stage backpressure, signal dumps) | Understand why/how the diagnostics subsystem works before instrumenting ingestion hangs/OOMs | 2026-05-20 | CURRENT ⚠⁴ |
| `bootstrap/MIGRATION_SYSTEM.md` | Hybrid DB-migration architecture — one version-sorted execution order (Flyway `0.0.x` first, native before extension on equal versions), `SERVER_CHANGE_LOG` tracking, file layout (Flyway *parsers* only, not the Flyway runner) | Before adding/debugging a migration under `bootstrap/sql/migrations/`, or reasoning about ordering / tracking tables / MySQL+Postgres dual paths | 2026-10-09 | CURRENT ⚠⁵ |

## Caveats (verification notes)

1. **impersonation-design** — §4.4 (v1.1) is authoritative and matches shipped code (`allowImpersonation` in `createBot.json`/`user.json`, `checkImpersonationAuthorization` in `DefaultAuthorizer.java`, the four policy/role seeds, `BotImpersonationIT`). The earlier §4.1/4.2 `POST /users/impersonate` token-exchange endpoint was **never shipped** — impersonation uses the `X-Impersonate-User` header (`JwtFilter.java`), which §4.4 supersedes 4.1/4.2 to reflect. Read §4.4.
2. **logviewer-modal plan** — superseded by the **2026-06-24 revision** of the design spec (row above): the plan's built-in LazyLog search + `CopyToClipboardButton` were reversed (search moved to the header, a footer status bar added). The shipped dir (`LogViewerModal.utils.tsx`, `LogsViewerModalContainer.tsx`, `useLogStream.ts`) follows the revised spec, not this plan.
3. **by construction** — `docs/generated/*` are regenerated by `make generate-reference-docs` and gated by the reference-docs freshness CI job; the Playwright docs by `playwright/doc-generator/generate.js` + the `playwright-docs-check.yml` workflow. They cannot drift from their source on the watched paths. (One benign lag: the Playwright `README.md` roll-up footer reads `2026-03-09` while `Governance.md` regenerated `2026-07-16`; self-corrects on the next spec-touching PR.)
4. **ingestion-diagnostics** — the design **shipped** (`ingestion/src/metadata/ingestion/diagnostics/`, activated at `loggerLevel == DEBUG`, installed in `metadata/workflow/base.py`), but the doc's §5/§7 *flat file map drifted*: files now live under `collectors/`, `monitors/`, `samplers/`; there is no standalone `heartbeat.py`; wire-in is `base.py`, not the doc's `base_workflow.py`. Treat the file map as design-era, the behavior as current.
5. **MIGRATION_SYSTEM** — accurate (the `flyway/`+`native/` layout, `SERVER_CHANGE_LOG`, `MigrationWorkflow`/`FlywayMigrationFile`, and `conf/openmetadata.yaml` `flywayPath`/`nativePath`/`extensionPath` all verified) except: the runner class is `MigrationProcessImpl` (doc says `MigrationProcess`), and the `extensions/` dir is not materialized on disk (`extensionPath: ""`) though the path is still supported.
6. **ui/specs** — tracked (41 files) and CURRENT: all four audit commands its `README.md` cites resolve to real `package.json` scripts (`tw-audit`, `tw-audit:report`, `tw-guard`, `token-audit`), and the two-stack policy it states (go-forward UntitledUI+Tailwind, legacy Antd+Less deprecated) matches the enforced rules — `tw-guard` blocks new `antd` imports / new `.less` files, and `.claude/rules/frontend-styling.md` routes agents into `specs/README.md`.

---

*Not indexed:* `docs/harness-audit/` exists in the working tree but is **untracked** (working audit notes, intentionally out of version control), so it is not part of the committed knowledge base.
