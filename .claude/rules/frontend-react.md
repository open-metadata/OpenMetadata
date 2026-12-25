---
description: React/TypeScript component, hook, state, and type-safety conventions plus the CI lint code-rules
paths: "openmetadata-ui/src/main/resources/ui/**/*.{ts,tsx}"
---

# Frontend React/TypeScript conventions

Applies to UI `*.{ts,tsx}`. Styling/tokens are in `frontend-styling.md`; component-library choice in
`component-library.md`; strings/i18n in `i18n.md`; Playwright in `frontend-playwright.md`;
reading permissions in `frontend-permissions.md`. For the
**formatting procedure** invoke the `ui-checkstyle` skill — do not hand-edit formatting.
**Folder structure and file naming for new code:
`openmetadata-ui/src/main/resources/ui/DEVELOPER_HANDBOOK.md`** — read it before creating any new
file. Forms reference `openmetadata-ui/src/main/resources/ui/docs/formutils.md`.

## Component patterns

- **Folder structure**: layers stay top-level (`components/`, `pages/`, `rest/`, `utils/`, `hooks/`);
  inside each, group by `domain/feature/` — `components/governance/glossary/GlossaryList/`. Domains:
  `discovery`, `governance`, `observability`, `insights`, `platform`; cross-cutting features
  (`lineage`, `data-contract`, `entity`, `activity-feed`) sit at the domain level, not inside one.
- **File naming (new code)**: one stem, suffix = role — `GlossaryList.tsx`, `.types.ts`, `.utils.ts`,
  `.constants.ts`, `.style.less`, `.test.tsx`, `.mock.ts`. Pure logic goes in `*.utils.ts` (no React,
  no JSX) so it is testable without rendering.
  *(Legacy uses `.component.tsx`/`.interface.ts` — don't rename; the suffix marks migration status.)*
- **Component files hold only the component** (plus its props type). Module-level constants go in a
  sibling `.constants.ts`, helpers in a sibling `.utils.ts` — or in root `constants/`/`utils/` when
  shared. Importers then never pull a component module for a value, which avoids import cycles.
- **No `index.ts` barrel** inside a component folder — `no-internal-barrel-imports` reports it.
- **Functional components only** — no class components.
- **State**: `useState` with proper typing; multiple loading states as one object
  (`useState<Record<string, boolean>>({})`).
- **Side effects**: `useEffect` with correct dependency arrays.
- **Performance**: `useCallback` for handlers, `useMemo` for expensive computations.
- **Custom hooks**: prefix `use`, place in `src/hooks/`, return typed objects.
- **Errors**: `showErrorToast` / `showSuccessToast` from ToastUtils.
- **Navigation**: `useNavigate` from react-router-dom, not direct history manipulation.
- **Data fetching**: async + try/catch, update loading states.

## State management

- Zustand stores for global state (`useLimitStore`, `useWelcomeStore`). Keep component state local
  with `useState` when possible. Context providers for feature-shared state (`ApplicationsProvider`).

## Forms

- New forms use the `react-hook-form` + `react-aria` stack from `@openmetadata/ui-core-components`
  (`getField`/`FieldProp`/`FieldTypes`/`HookForm`/`FormFields`): `FieldProp[]` config + RHF state + a
  pure values→payload transform. Full reference:
  [`openmetadata-ui/src/main/resources/ui/docs/formutils.md`](../../openmetadata-ui/src/main/resources/ui/docs/formutils.md).

## Application config & service utilities

- **A `*ClassBase.ts` exports only its class and instance**: Collate swaps every `*ClassBase` import for its
  override, so other exports go missing there. Put them in a sibling module (ADR:2026-10-16-ontology-ai-proposal-review-is-a-collate-extension).
- Applications use `ApplicationsClassBase` for schema loading; dynamic imports handle app-specific
  schemas/assets; form schemas use RJSF with custom widgets.
- Each service type has a dedicated utility file (e.g. `DatabaseServiceUtils.tsx`); connection schemas
  are imported statically and pre-resolved; service configs map types to schemas via switch.

## Type safety

- **NEVER use `any`** — use proper types, or `unknown` + type guards. Import types from existing
  definitions (e.g. `RJSFSchema` from `@rjsf/utils`); API response types come from `generated/`
  (see `schema-first.md`). Avoid type assertions; use discriminated unions for action/state variants.
  Add `// eslint-disable-next-line` only when unavoidable.
- **Import organization** — `yarn organize-imports:cli` auto-sorts. Order: external libs (React, …) →
  internal absolute (`generated/`, `constants/`, `hooks/`, …) → relative utilities/components → assets
  (SVGs, styles) → type imports grouped when needed.

## CI lint code-rules (enforced on every PR — code that violates these will not merge)

- **No `console.log/warn/error`** (`no-console`) — use the logger or remove.
- **`===` not `==`** (`eqeqeq`, smart, except `null` checks).
- **Max 200 characters per line.**
- **Self-closing components** — `<Div />` not `<Div></Div>`.
- **Sort JSX props alphabetically**, callbacks last.
- **Space after `//`** in comments.
- **Blank lines** before `function`/`class`/`export`/`return`.
- **Tests**: use `it()` consistently (don't mix `test()`); blank lines around `describe`/`it`/`beforeEach`.
- **Prettier** — 2-space indent, single quotes, strict HTML whitespace.
- **Apache-2.0 header** on new files (`yarn license-header-fix`).

> CI runs UI checkstyle as one `ui / lint` job (the `.github/actions/ui-checkstyle` composite) whose
> steps gate src lint, licence header, i18n sync, app-docs, playwright lint, core-components lint and
> more — not separate jobs. The
> `ui-checkstyle` skill runs the same ESLint → Prettier → organize-imports sequence locally.

## Commands

```bash
cd openmetadata-ui/src/main/resources/ui
yarn start                    # dev server on :3000
yarn test [path/to.spec.ts]   # Jest (add :watch, :coverage)
yarn lint / yarn lint:fix     # ESLint
yarn ui-checkstyle:changed    # CI checkstyle for changed files (excludes tsc)
yarn tsc:check              # type check
yarn build                    # production build (Vite)
```
