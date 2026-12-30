# UI code-quality gate

How frontend quality is enforced on every `openmetadata-ui` PR, and what you must configure in
branch protection to complete it.

The governing rule: **new code must be clean; existing debt is fixed gradually.** Every gate below is
scoped to what a change *adds*, never to the whole file or the whole repo, so the backlog can never
block a PR.

## The two sides

Almost all new UI code is AI-generated, so a check that only runs in CI arrives too late — the model
already chose the wrong pattern. Every rule therefore exists twice.

| | Generation-time (agent is writing) | Review-time (CI) |
|---|---|---|
| **Knowledge** | `.claude/rules/*.md`, auto-loaded by `paths:` glob | — |
| **Enforcement** | `.claude/settings.json` hooks | `ui-checkstyle` job |
| **Self-serve** | `make ui-checkstyle-changed` | required status check |

**One toolchain, three call sites.** The same ESLint config runs in the agent hook, in
`make ui-checkstyle-changed`, and in the `ui-checkstyle` CI job. Prefer an off-the-shelf ESLint plugin
over a bespoke script: a plugin matches the AST rather than diff text, gives live editor feedback,
and composes with `--fix` and `eslint-disable`. Reach for a script only when a rule genuinely cannot
be expressed in ESLint — `tw-guard` qualifies, because its `.less` and raw-SVG backlog makes
added-lines-only scoping unavoidable.

Depth behind the rules lives in `skills/vendor/` — `react-best-practices`, `web-design-guidelines`
and `composition-patterns`, vendored verbatim from
[vercel-labs/agent-skills](https://github.com/vercel-labs/agent-skills) (MIT) so they need no install
step. Skills load only when invoked, which is why the load-bearing subset is distilled into
`.claude/rules/frontend-performance.md` and `.claude/rules/frontend-a11y.md`, which auto-load on
matching files.

**Checkstyle is the enforcement point — not pre-commit.** New gates are deliberately kept out of
`.pre-commit-config.yaml`: every hook there is paid on every single commit. Committing must stay
fast. `ui-checkstyle` is the one place a gate has
to hold, and `make ui-checkstyle-changed` is how you get that answer locally before pushing.

## Run it locally

```bash
make ui-checkstyle-changed     # exactly what CI runs, on just your changed files
```

This is the command to trust — it runs the fixing steps (organize-imports, eslint, prettier, license
headers, i18n sync, app-docs) **and** the audit gates (`tw-audit`, `tw-guard`).
The gates are collected rather than short-circuited, so one failure does not hide the others.

In CI, warnings appear in the job summary of the `ui / lint` job, titled
**UI Checkstyle passed — lint findings in changed files**. The summary groups findings by rule and
includes file, line, column, and message details for the PR's changed files. The same output is in
that job's **ESLint + Prettier + Organise Imports (src)** step.
Warnings remain non-blocking; ESLint errors and formatting changes still fail `ui-tests-status`.

## What each gate enforces

| Gate | Scope | Fails when |
|---|---|---|
| ESLint + Prettier + organize-imports | changed files | output differs from committed form |
| Licence header | changed files | Apache-2.0 header missing/stale |
| i18n key-sync | all locales | locale files out of sync with `en-us.json` |
| `tw-audit` | changed files | hardcoded Tailwind value that maps to a design token |
| `tw-guard` | **added lines** | new `assets/svg/` `.svg` file or import (fails); new `.less` file (reported) |
| `jsx-a11y` (ESLint) | changed files | one of 19 zero-backlog accessibility rules trips |
| SonarJS (ESLint) | changed files | a SonarJS rule trips outside the `eslint-suppressions.json` baseline |
| OpenMetadata performance (ESLint) | changed files | eager route page import, unguarded lazy component, or unbounded module cache |
| OpenMetadata import architecture (ESLint) | changed files | warning-only architecture, cycle, barrel, or request fan-out finding |
| UI coverage trend | daily `main` run | reported, never gated: job summary daily, Slack weekly |

## Component reuse — guidance, not a gate

`.claude/rules/component-library.md` carries the table of what to import instead of hand-rolling
(`Select` rather than `<div role="listbox">`, and so on). **No linter knows this design system**, so
that table is guidance and review, not an automated check.

A bespoke `reuse-audit` script was built for this and then removed. It reimplemented, badly, what
ESLint already does well: matching regexes against raw diff lines produced false positives on
`data-role=`, on `[role="menu"]` selectors and inside comments, and its hand-rolled git handling
could report "clean" when the diff had failed to load. Its one real advantage — inspecting only
added lines — existed to tolerate a backlog of **16** instances, small enough not to justify ~430
lines of bespoke code and its own test suite.

What CI enforces instead is that a hand-rolled widget must at least be *accessible*: `jsx-a11y`
rejects an invalid `role`, a role missing its required `aria-*` props, and an unusable tab order.
Using the library component is the easy way to satisfy that.

## Two severity tiers, chosen by measurement

Every rule is on. Severity is decided by the rule's **measured backlog**, never by taste, because
ESLint reports per *file* rather than per added line — an `error` rule with existing violations
would fail PRs for code they merely touched, unless those violations are recorded in the
`eslint-suppressions.json` baseline.

| Tier | Meaning | Today |
|---|---|---|
| `error` | zero measured backlog — blocking | 16 SonarJS + 19 jsx-a11y + 3 OpenMetadata performance + `i18next/no-literal-string` |
| `error` + baseline | has a backlog recorded in `eslint-suppressions.json` — blocks only new violations | the Sonar-parity rules (see [SonarJS in ESLint](#sonarjs-in-eslint--sonars-rules-without-sonarcloud)) |
| `warn` | has a backlog — visible in the editor and CI output, not blocking | 21 SonarJS, 15 jsx-a11y, 4 React, 10 OpenMetadata import rules, `react-hooks/exhaustive-deps`, `@typescript-eslint/no-non-null-assertion` |

Repo-wide today: **0 errors, 10120 warnings** across 2228 files. The warnings *are* the backlog, made
visible instead of hidden — the target is zero, reached rule by rule.

`i18next/no-literal-string` was disabled with a `TODO: re-enable when the plugin supports ESLint 9`.
That incompatibility no longer reproduces; the backlog has since been cleared and the rule is now
enforced at `error`.

## Repository-specific performance rules

`openmetadata-ui/src/main/resources/ui/eslint-rules/openmetadata-performance.mjs` contains three
reporting-only rules. Their test suite is run with `yarn test:eslint-rules`. All three were enabled at
`error` only after a full `src/` scan reached zero findings.

- `no-eager-page-imports` applies to `src/components/AppRouter/**` and rejects runtime static imports
  whose path contains `pages/`. Type-only imports remain valid.
- `require-suspense-fallback` recognizes `lazy` and `React.lazy` only when imported from React. It
  accepts a component passed directly or subsequently to an approved helper imported from
  `components/AppRouter/withSuspenseFallback`, or a local variable-dependency path from the lazy
  binding to JSX rendered or passed beneath a real React `Suspense` boundary with an explicit
  `fallback` prop. An unrelated boundary elsewhere in the module does not satisfy the rule.
- `no-unbounded-module-cache` checks module-level `Map` and `Set` bindings with cache-like names. A
  cache needs an explicit numeric or uppercase named size comparison whose guarded `if` branch or
  `while` body evicts from the same binding using `delete` or `clear`.

The rules intentionally do not autofix because introducing a loading boundary, choosing an eviction
policy, and deciding which route dependency should remain eager require runtime context.

## Import architecture and request warnings

`openmetadata-ui/src/main/resources/ui/eslint-rules/openmetadata-imports.mjs` contains ten
reporting-only rules. None autofix. `no-hook-ui-imports`, `no-internal-barrel-imports` and
`no-lodash-default-import` have been cleared to zero and run at `error`; the rest stay at `warn`, so
they do not fail CI while their measured backlog is reduced. The baselines below are the counts at
introduction.

| Rule | What it reports | Baseline findings / files |
|---|---|---:|
| `no-impure-pure-utils` | React/JSX or upward UI, state, page, hook, or REST dependencies in `*PureUtils` | 62 / 23 |
| `no-lower-layer-page-imports` | page imports outside pages and the AppRouter owner | 291 / 271 |
| `no-cross-page-imports` | one page feature statically importing another page feature | 43 / 32 |
| `no-rest-ui-imports` | REST clients depending on components, pages, hooks, context, or stores | 55 / 37 |
| `no-hook-ui-imports` | hooks depending on components or pages | 10 / 6 |
| `no-circular-imports` | runtime imports/re-exports that participate in a cycle; type-only imports are ignored | 295 / 164 |
| `no-internal-barrel-imports` | runtime imports resolving to an app-internal `index` barrel; type-only imports are allowed | 143 / 134 |
| `no-lodash-default-import` | default or namespace imports from the Lodash package root | 1 / 1 |
| `no-api-calls-in-iteration` | REST calls inside loops or dynamic iteration callbacks such as `map` | 28 / 21 |
| `review-sequential-api-calls` | a second or later directly awaited REST call in one function, for dependency review | 207 / 105 |

The last rule is intentionally phrased as a review: static analysis cannot prove whether the second
request depends on the first. Keep legitimate sequencing; parallelize independent requests. Promote
each deterministic rule to `error` only after its repo-wide baseline reaches zero. Re-evaluate the
request-review rule separately before making it mandatory.

**Rules deliberately still off**, and why:

- `react/jsx-no-useless-fragment` — auto-fixes, so at any severity `eslint --fix` rewrites files and
  hard-fails the git-diff check. Land a one-time repo-wide autofix commit, then add it at `error`.
- `sonarjs/file-header`, `arrow-function-convention`, `shorthand-property-grouping`,
  `elseif-without-else` and similar — stylistic, and they conflict with Prettier and the repo's
  existing conventions. Turning them on would add thousands of warnings nobody intends to fix, which
  devalues every other warning.
- `sonarjs/no-reference-error`, `no-implicit-dependencies` — need resolver/global configuration this
  config does not supply; without it they are almost entirely false positives.

**Promotion path:** clear a rule's backlog, re-measure, move it to `error`. The counts live in
`eslint.config.mjs` next to each rule so the next person can see what it costs.

> **Before adding any rule to the `warn` tier, check whether it auto-fixes.** `ui-checkstyle` runs
> `eslint --fix` and fails on the resulting git diff, so an auto-fixing rule at `warn` would silently
> rewrite files and hard-fail the gate. Every current `warn` rule reports `fixable: none` or
> suggestions-only. `react-hooks/exhaustive-deps` declares `fixable: 'code'` but was verified
> empirically not to rewrite a dependency array under `--fix` — which matters twice over, since
> auto-adding an effect dependency changes runtime behaviour.

## SonarJS in ESLint — Sonar's rules without SonarCloud

There is no SonarCloud analysis of the UI (ADR:2026-12-03-ui-quality-runs-in-eslint-not-sonarcloud).
`eslint-plugin-sonarjs` runs the same `Sxxxx` rules locally, in the editor and in `ui / lint`.
Sonar's JS analyzer also runs some `eslint-plugin-unicorn` rules (S7773, S7761, S7776); those run
from `eslint-plugin-unicorn` directly.

A rule with a legacy backlog is still `error`: its existing violations are recorded per file in
`eslint-suppressions.json`, so only a new violation fails. Clearing a file's violations and running
`yarn lint:src:suppressions` prunes its entries; the counts only go down.

**A rule that autofixes cannot keep a backlog.** `eslint --fix` rewrites suppressed violations too,
so `ui / lint` would fail any PR that touches such a file. Fix an autofixing rule's backlog
tree-wide when enabling it, and baseline only its suggestion-only violations.

**No type-aware rules** (ADR:2026-12-23-ui-lint-runs-no-type-aware-rules). `ui / lint` lints only
the files a pull request changes, and a rule that reads types (`no-floating-promises`,
`no-deprecated`, …) reports on files that import a change, which no pull request lints. Every
`error`-level rule reads only the file it lints, except that `no-internal-barrel-imports` checks
whether import targets are folder `index` files; `no-circular-imports` follows the import graph and
so stays `warn`.

The stock `sonarjs/no-duplicate-string` is `off` because it flags i18n keys (`t('label.…')`) that
must stay inline; the i18n-aware `openmetadata-i18n/no-duplicate-string` replacement is enforced at
`error`. `eslint-plugin-sonarjs` is pinned **exactly**, so a new rule version lands in a reviewed
dependency bump.

## UI coverage trend

`.github/workflows/ui-coverage-trend.yml` runs Jest with coverage on `main` daily and combines it
with the browser coverage the 6-hourly full `ui-browser-tests.yml` run uploads. It writes line
coverage per layer (Jest, browser) and combined (a line executed by either) to the job summary,
keeps the summary in the `ui-coverage-trend` artifact (90 days), and on Mondays posts the
week-over-week change to Slack. Nothing gates on it; it is there to show whether coverage is
rising or falling.

### Branch protection

Mark `ui-tests-status` (from `ci-pr.yml` and `ci-merge-queue.yml`) required on `main`. It passes
only when every selected UI job passed:

The `ui` job (`ui-ci.yml`) runs:

| Check | Runs | Enforces |
|---|---|---|
| `ui / lint` | `.github/actions/ui-checkstyle`, `yarn tsc:check` / `yarn tsc:playwright` | lint (incl. SonarJS + jsx-a11y), prettier, licence, i18n, `tw-audit`, `tw-guard`, bundle runtime check, knip, type check |
| `ui / unit` | `.github/actions/ui-unit`, four shards | Jest |
| `ui / browser` | `ui-browser-tests.yml` | browser tests selected by impact |

`ui / unit` and `ui / browser` start only after `ui / lint` passes.

Bundle byte budgets (`yarn bundle:check`) do not run on pull requests. `ui-bundle-budget-nightly.yml` builds
`main` every night and posts any breach, with its import chain, to Slack.

## Tracking the backlog

The baseline is the backlog. Count it per rule:

```
node -e 'const s=require("./eslint-suppressions.json"),c={};for(const f in s)for(const r in s[f])c[r]=(c[r]||0)+s[f][r].count;console.log(c)'
```

Expectation: every count flat or falling. A rule whose count reaches zero has no entries left.

## Unit-test lint scope

Unit tests keep type and correctness checks but exclude production accessibility,
rendering-cost, architecture, design-token and complexity rules on their mock JSX
and fixtures. Production files retain those checks. Jest rules match the runner's
`src/**/*.test.{js,jsx,ts,tsx}` pattern; Playwright and the Vitest component library
keep separate policies. Unused disable directives fail lint.

See ADR:2026-11-23-unit-tests-enforce-runner-correctness for the measured rollout
and rejected rule candidates. Warning removal through scope correction is reported
separately from fixes to test logic and promotions from warning to error.
