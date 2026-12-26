# AGENTS.md

Always-loaded guidance for every session, whatever the harness — **the only instruction file:** every `CLAUDE.md` and `.github/copilot-instructions.md` is a symlink to the
`AGENTS.md` beside it (ADR:2026-10-09-agents-md-is-the-one-instruction-file), so edit this file, never a copy. **Language- and path-specific rules live in `.claude/rules/*.md`
(Claude Code auto-loads them on matching files; other harnesses read the matching one before editing); procedures live in skills (loaded on invoke).** This file is the map — see
the pointer index at the bottom. Read [ARCHITECTURE.md](ARCHITECTURE.md) for the **system map** (modules, the request/ingestion/search paths, the invariants that hold); read
[DEVELOPER.md](DEVELOPER.md) for **how to build, test, and add an entity or connector** (deep dives + end-to-end checklists). Consult [docs/index.md](docs/index.md) — the
**knowledge index** — to **find existing design, plan, and reference docs** for whatever area you're working on.
**How instructions are organized:** this file is the map, rule files say what to do, skills say how and when, `REVIEW.md` sets severity, decision records say why, READMEs
explain, and checks enforce; each rule is stated once and cited by id elsewhere (ADR:2026-12-18-agent-instructions-have-one-layer-per-job).

## About OpenMetadata

OpenMetadata is a unified metadata platform for data discovery, observability, and governance — a multi-module project with a Java backend, a React/TypeScript frontend, a Python
ingestion framework, and Docker infrastructure.

## Stack at a glance

- **Backend**: Java 21 + Dropwizard, multi-module Maven.
- **Frontend**: React + TypeScript, built with **Vite** (dev server on :3000); component library
  `openmetadata-ui-core-components` — the **UntitledUI + Tailwind v4** (`tw:` prefix, react-aria-components)
  go-forward design system, which replaced Ant Design (removed); legacy `.less` styling is deprecated. Machine-readable design-system
  specs: `openmetadata-ui/src/main/resources/ui/specs/` (read `specs/README.md` before UI work).
- **Ingestion**: Python (`>=3.10`, no pinned ceiling; **CI runs 3.10**) + Pydantic 2.x, 75+ connectors.
- **Database**: MySQL (default) or PostgreSQL. **Search**: Elasticsearch 7.17+ or OpenSearch 2.6+.
- **Infrastructure**: Apache Airflow for ingestion orchestration.

## Environment setup (every session)

- **Local Python commands synchronize locked profiles; application profiles reuse `env/`:**
  ```bash
  source env/bin/activate          # first time: python3.11 -m venv env
  python --version                 # expect 3.10.x/3.11.x
  ```
  `make install_test` bootstraps pinned uv and Nox; sessions in `ingestion/noxfile.py`
  synchronize dependencies from the lock before execution. Style, generation and coverage
  tools use separate `ingestion/.nox/` environments. `make install_dev_env` remains an alias
  for `make install_test`; published extras remain available. Use
  `make generate ARGS=--python-only` for Python-only generation and
  `python3 scripts/check_generated_models.py --check` to validate freshness.
  In a Claude Code **worktree** the venv is NOT copied: create one (`python3.11 -m venv env && source env/bin/activate && cd ingestion && make install_dev`)
  or symlink the main repo's (`ln -s /path/to/main-repo/env env`).
- **One-call setup (macOS + Linux)**: `make dev_setup` (or `./scripts/dev_setup.sh`) does everything
  below — toolchain, venv, generation, UI deps, pre-commit — and is idempotent. `make dev_check`
  diagnoses an existing checkout without changing it. See the `dev-setup` skill.
- **First-time bootstrap** (from the **repo root** — `make generate` is a root-only target; it does
  not exist under `ingestion/`):
  ```bash
  make prerequisites
  source env/bin/activate && cd ingestion && make install_dev_env && cd ..
  make generate                    # regenerate models after any schema change
  make yarn_install_cache
  make install_test precommit_install   # activate the commit-time format/license gate (pre-commit)
  ```
  The last line installs the `pre-commit` hooks (`.pre-commit-config.yaml`): on `git commit` they run Java format (spotless), Python format (ruff),
  UI format (prettier), design-token, and Apache-2.0 license checks on your changed files, matching CI. Do not skip them with `--no-verify`.
- **Java**: Java 21; use `mvn`. **Frontend**: use `yarn` (never `npm`); frontend root is `openmetadata-ui/src/main/resources/ui/`.
- **Docker dev services**: `docker compose -f docker/development/docker-compose.yml up -d`.

## Repository layout

Maven modules (reactor order is computed from the graph, not this list):

- `openmetadata-spec/` — JSON Schemas + generated POJOs; the schema-first source of truth
- `openmetadata-sdk/` — Java client SDK
- `common/` — shared utilities (`CommonUtil`, etc.)
- `openmetadata-shaded-deps/` — ES/OS clients relocated behind `es.*`/`os.*` (do not edit — see rules)
- `openmetadata-service/` — core Java backend, REST APIs, repositories, migrations runner
- `openmetadata-k8s-operator/` — Kubernetes operator
- `openmetadata-integration-tests/` — backend API integration tests (`*IT.java`)
- `openmetadata-mcp/` — MCP server
- `openmetadata-ui-core-components/` — canonical React component library
- `openmetadata-ui/src/main/resources/ui/` — React frontend application
- `openmetadata-dist/` — packaging/distribution
- `openmetadata-clients/` — client artifacts

Other key trees: `ingestion/` (Python framework + connectors), `bootstrap/sql/` (DB migrations), `conf/` (configuration), `docker/` (local + prod deployment).

## Hard cross-cutting constraints (apply to every session, all languages)

**Secrets & security.** Never commit secrets — use environment variables or a secrets manager. Auth is JWT with OAuth2/SAML; RBAC lives in Java entities; config in
`conf/openmetadata.yaml`. **Do not modify `.github/workflows/**` on your own** — CI workflows are a supply-chain surface; a `PreToolUse` hook blocks edits there unless the user
explicitly authorizes them (by setting `CLAUDE_ALLOW_WORKFLOW_EDITS=1`). Ask first.

**All caches MUST be bounded.** Never use a bare `dict` / `HashMap` / `Map` as a cache without an explicit size cap — they grow with input and OOM on large catalogs/ingestions
(only exception: the user explicitly asks for unbounded). Pick a sane default (100–1000 entries); if unsure, ask. Python: `collections.OrderedDict` + `popitem(last=False)`,
`@functools.lru_cache(maxsize=N)`, or `cachetools.LRUCache` (cache hits **and** misses). Java: Caffeine/Guava `maximumSize(N)`. TypeScript: `lru-cache`. Before adding a cache,
check it isn't already cached a layer down (e.g. `OpenMetadata._search_es_entity` is already `@lru_cache(maxsize=512)`).

**Comments explain *why*, never restate code.** Do NOT add comments that describe what obvious code does (`// Create user` before `createUser()`). Only comment complex business
logic, non-obvious algorithms/workarounds, public-API JavaDoc, or `TODO/FIXME` with a ticket reference. If code needs a comment to be understood, refactor it to be clearer instead.

**One return per method, at the end (Java).** Compute the result through `if`/`else`, a ternary or a `switch` expression and return it once as the last statement; a `void` method has no `return` and puts its work inside the condition that allows it. No guard-clause or early returns; throwing a specific validation exception is allowed, and conditions nested past three levels move into a named helper. Details and examples in `.claude/rules/java.md`; rationale in ADR:2026-11-20-a-method-returns-once.

**Testing philosophy.** Test real behavior, not mock wiring: if a test mocks 3+ of your own classes to verify a method call, it tests the wrong thing. Test at the lowest level that can see the behaviour; ITs go through the API (R1, R2).
The rules are stated once: `.claude/rules/java-tests.md` (every test, unit tests) and `.claude/rules/java-it.md` (ITs); run the `test-plan` skill before writing any test. Mocks replace our own I/O adapters
(a fake, else a mock), not third-party types — wrap those first. Ask "what breaks if this test passes but the code is wrong?": if "nothing", rewrite it. Assert on observable outcomes (API responses, DB state), not internal `verify()` calls.

**License headers are per-module — copy one from a sibling file, never assume Apache.** UI TS/TSX: Apache-2.0 (`yarn license-header-fix`). Python: `ingestion/` is **Collate
Community License 1.0** (`ingestion/LICENSE`); `openmetadata-airflow-apis/` Python files use the same Collate header template. Java: Apache-2.0, most files carry none. Only the UI
is enforced — the `ui-license-header` pre-commit hook and CI `ui-checkstyle`; spotless and `py_format_check` never look at headers, so a wrong Python or Java header ships silently.

**Schema-first.** JSON Schemas in `openmetadata-spec/` are the single source of truth; all generated code (Java POJOs, Pydantic models, TS types) is derived. **Edit the schema,
then regenerate — never hand-edit generated output.** Details in `.claude/rules/schema-first.md`.

**Output style.** Clean code blocks, no unnecessary explanation; assume an experienced reader; focus on functionality over education. Do not add unnecessary blank lines between prose and code blocks.

**No wrappers around core-ui components.** If a wrapper component exists that wraps a core-ui component, skip it — use the `openmetadata-ui-core-components` component directly at the call site. Only create a wrapper if it adds genuine, non-trivial behaviour (custom hook logic, composed sub-components, domain-specific state). A wrapper that only passes props through is a maintenance liability: it hides which core component is in use and drifts from upstream updates.

**Icons and assets: always go through the design-system layer.** Import icons from `@openmetadata/ui-core-components/icons`, never directly from `@untitledui/icons` — the barrel ships only the design team's own curated SVG set, so add a missing glyph there via `yarn icons:generate` (see the core-components `ICONS.md`) rather than reaching for `@untitledui/icons`. For the same reason, do not import SVG icons directly from `assets/` paths; use the designated abstraction instead.

## Pointer index — when to reach for what

### Path-scoped rules (`.claude/rules/*.md`, auto-load on matching files)

| Rule file | Reach for it when you are editing… |
|---|---|
| `java.md` / `java-impact-map.md` | any `**/*.java` — style, spotless, no-wildcard, Kafka-grade method/class rules, ITs; own new code and ITs in `.github/java-tests/impact-map.json` before the PR |
| `java-tests.md` | `**/src/test/java/**`: when a test earns its place (E1 to E13), unit and whole-suite rules (U1 to U5), how they apply here (I13 to I20) |
| `java-it.md` | `openmetadata-integration-tests/**`: what an IT is, the golden rules (R1 to R9) and how to meet them on today's shared server (I1 to I12, I21 to I23), one home per context |
| `frontend-react.md` | UI `*.{ts,tsx}` — components, hooks, state, types, and the CI lint code-rules |
| `frontend-styling.md` | UI `*.{ts,tsx,less,css}` — `tw:` prefix, design tokens, ring→border, token-audit |
| `component-library.md` | UI `*.{ts,tsx}` — prefer `ui-core-components` (Ant Design is removed) |
| `single-source.md` | UI `*.{ts,tsx}` — search core + this repo before creating any component; one component per concept; no `FooV2`/variant forks; grep Collate before deleting exports |
| `page-structure.md` | UI `src/pages/**` — sanctioned layouts (core `PageLayout` default; `PageLayoutV1` legacy-only; `ResizablePanels` for splits) + `PageLayout.Header`/`.PageHeader` + ui-core `Tabs` |
| `frontend-performance.md` | UI `*.{ts,tsx}` — waterfalls, barrel imports, re-renders, bundle discipline |
| `frontend-permissions.md` | UI `*.{ts,tsx}` — `useEntityPermissions` and derived flags; never read a permission key directly |
| `frontend-a11y.md` | UI `*.{ts,tsx}` — semantics over `div`+`role`, keyboard, focus, contrast, targets |
| `i18n.md` | UI `*.{ts,tsx}` + `src/locale/**` — no string literals, `yarn i18n`, translate placeholders |
| `frontend-playwright.md` | UI `playwright/**` — E2E test constraints |
| `frontend-browser-tests.md` | UI `*.browser.test.tsx`, `src/test/browser/**`, `playwright/e2e/**` — which test layer a check belongs in; writing a Vitest browser test; tagging a migrated Playwright test |
| `python-ingestion.md` | `ingestion/src/**/*.py` — pytest style, connector-specific-file rule, `model_str()` |
| `schema-first.md` | `openmetadata-spec/.../schema/**` and any `generated/**` — regen, never hand-edit generated |
| `migrations.md` | `bootstrap/sql/**`, `service/migration/**` — append-only, native path, MySQL+Postgres, idempotent, steps carry their own logic |
| `search-scripts.md` | `**/search/**/*.java`, `*BulkSink.java`, `jdbi3/*Repository.java`, `LineageUtil.java`, propagation ITs — Painless scripts sent to ES/OS: values in params, never a blank source, null-safe, every propagation type × operation |

### Repo coding conventions (read before writing non-trivial code)

- `docs/design-patterns.md`: the design patterns this codebase uses idiomatically (Template Method for repositories, Factory/Registry for dispatch,
  Strategy/Adapter/Observer, the ingestion Source→Sink pipeline, …) with the canonical class to copy each from. Extend the established pattern rather than inventing a parallel one.
- `openmetadata-ui/src/main/resources/ui/DEVELOPER_HANDBOOK.md`: **the UI folder structure and file naming spec.** Read before creating any new file under
  `openmetadata-ui/.../ui/src/`. Layers stay top-level (`components/`, `pages/`, `rest/`, `utils/`, `hooks/`) and are grouped inside by `domain/feature/`; new files use one stem
  with a role suffix (`GlossaryList.tsx`, `.types.ts`, `.utils.ts`, `.test.tsx`). Legacy `.component.tsx`/`.interface.ts` files stay as they are.
- `REVIEW.md` — **the review bar every PR is held to**: the logic defects, test gaps and flaky-test
  shapes reviewers keep finding here. Read it before writing code; `pr-checklist` self-reviews against it.
- `docs/decisions/` — dated records of the choices that shape the code. **When a choice looks
  arbitrary, find its record before re-deciding it; a PR that makes a durable decision adds the
  record in the same PR.** Cite as `ADR:<date>-<slug>`; format and triggers in its `README.md`.

### Skills (`skills/<name>/`, linked into `.claude/skills/` and `.agents/skills/`; invoke by name)

| Skill | Reach for it when… |
|---|---|
| `dev-setup` | setting up / repairing a dev environment, a fresh clone, or a new worktree |
| `planning` | starting any non-trivial, multi-file feature or refactor |
| `tdd` | implementing a feature or bug fix (RED→GREEN→REFACTOR) |
| `systematic-debugging` | a failing test/build/runtime issue whose cause isn't obvious |
| `test-enforcement` | before a PR: Java coverage gaps (E9, not a target), ITs for new endpoints, browser tests for UI page behaviour, Playwright for cross-feature journeys |
| `java-affected-tests` | before a PR touching Java/schemas/migrations — runs the impacted unit tests + ITs (PR CI runs no ITs) |
| `verification` | before claiming "done" — run real commands, show evidence |
| `code-review` | reviewing a local diff before it is a PR — `REVIEW.md` as the bar, spec compliance then code quality |
| `java-checkstyle` | after touching `.java` — runs `mvn spotless:apply` and verifies |
| `ui-checkstyle` | after touching UI `*.{ts,tsx,js,jsx,json}` — the exact CI ESLint+Prettier+organize-imports pass |
| `ui-core-components` | building UI layout/color before reaching for raw `<div>` + Tailwind |
| `component-docs` / `write-stories` / `ui-review` | Storybook 11 skills, run in `openmetadata-ui-core-components/src/main/resources/ui`: look up a core component's props, usage and meaning before using it; write stories for a core component you add or change; show changed components in Storybook |
| `test-locally` | spinning up the full local Docker stack to test a change/connector |
| `connector-standards` / `connector-building` / `connector-review` | building or reviewing an ingestion connector |
| `writing-browser-tests`; `playwright` / `writing-playwright-tests` / `playwright-validation` | writing a browser test for page behaviour; authoring or validating a Playwright journey |
| `pr-checklist` / `ui-pr-recording` | opening any PR — self-review against `REVIEW.md`, test evidence, the body; a UI feature PR also runs the build in Docker with sample data and uploads its screen recording |
| `openmetadata-pr-review` | reviewing a real GitHub PR (number/URL/batch) — maintainer merge verdict: live diff, CI, meaningful-test rubric |

> `openmetadata-workflow` is a meta-skill that routes tasks to the skills above; it is auto-loaded at session start when the `openmetadata-skills` plugin is installed.

### Harness integrity (CI, warnings-only)

A CI workflow (harness-integrity.yml) runs `scripts/harness/check_harness.py` on PRs — also `make harness-check` locally. It **warns, never blocks** (promote to a gate only with
maintainer sign-off) when the agent-facing config decays:

- **dead references** — a path, `make`/`yarn` target, or `mvn` goal named in this file,
  ARCHITECTURE.md, `docs/index.md`, `.claude/rules/**`, or a SKILL.md that no longer resolves;
- **one instruction file** — a `CLAUDE.md` or `copilot-instructions.md` that is not a link to its `AGENTS.md`, another
  harness's own file (`GEMINI.md`, `.cursorrules`, …), a rule missing from the index, a chain over Codex's 32,768 bytes;
- **skill symlinks** — a real file where a symlink into `skills/` is expected (`.claude/skills`,
  `.agents/skills`), a skill missing from either of them, or two same-named SKILL.md that differ;
- **doc-size budgets** — this file > 200 lines, ARCHITECTURE.md > 300, any single rule > 100;
- **rule globs** and **generated docs**: a `.claude/rules/**` `paths:` glob matching zero files; `docs/generated/**` out of date with its source;
- **decision records**: a malformed record or a dangling `ADR:` citation (also a pre-commit hook);
- **rule alignment**: a rule id defined twice or by no rule file, a rule stated outside the rule files, or a retired phrase.

## Task completion and resource use

Follow ADR:2026-11-05-agent-work-stops-at-the-requested-outcome: select verification once and reuse applicable evidence across skills. Implementation/push/PR creation uses focused
checks; merge readiness includes full coverage. Report pending checks honestly and finish after confirming the requested deliverable. Monitoring CI or dispatching extra workflows
requires that task scope. Expand checks for changed behavior, relevant failures or a named risk; retry infrastructure only after addressing its cause. Read instructions once, batch
independent reads, use compact tool summaries, and let runners wait instead of repeatedly inspecting unchanged logs.

## Git commit conventions
- Never add "Co-Authored-By" lines or any AI-attribution trailers to commit messages. 
- The commit is authored by me; you are a tool, not a co-author.
