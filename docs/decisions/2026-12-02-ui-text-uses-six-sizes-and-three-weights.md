# UI text uses six sizes and three weights, and the core-components Storybook is the design spec

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** UI / design system
- **Guard:** reviewer
- **Related:** ADR:2026-11-05-nested-cards-sit-one-step-off-their-panel

## Context
A scan of the AI-mode screens of OpenMetadata (591 files) and Collate (458 files) found text set at
8, 10, 11, 12.5, 13 and 15px, bold 700 in 26 places, modal titles at 16, 18 and 20px, and KPI
values in four sizes and three weights. Designers and design tools (Claude Design) had no single
place stating which size and weight an element gets, or what each core component means, so new
screens copied whichever page they looked at.

## Decision
- Text uses `text-xs` 12, `text-sm` 14 (default), `text-md` 16, `text-lg` 18, `text-xl` 20 and
  `display-xs` 24; `display-sm` and larger only on 404 and welcome screens.
- Weights are 400 (reading text), 500 (clickable or scannable) and 600 (every heading and title).
  No 700, no 300.
- Element mapping: page title 20/600 (one per page, from `PageHeader`), section 18/600, subsection,
  modal and drawer title 16/600, card title 14/600, body 14/400, button/tab/label 14/500, table
  column header 12/600, badge/tag 12/500, metadata 12/400 secondary, KPI 24/600.
- Core components own their typography; call sites do not restyle them. A core component that
  drifts is fixed in core.
- The core-components Storybook is the design specification for both products, and Storybook 11's
  manifests are how agents read it: the MDX pages in `src/docs/` (Typography rules, AI mode page
  patterns, Start here) reach the docs manifest, and each component's JSDoc — what it means, when
  not to use it, how AI mode uses it, its typography — reaches the components manifest, together
  with its props and story code. Agents query both with the `component-docs` skill.

## Consequences
- Off-scale sizes and bold in existing screens are drift to remove when those screens are touched.
- Core components that do not match yet are listed under "Known gaps" on the Typography rules page
  (Badge weight and default size, Tabs selected weight, TableCard title, `xs`/`xl` control sizes,
  and `Typography as="h1"`–`"h4"`, whose unlayered `.prose` heading styles override `size`);
  fixing them changes every consumer and needs its own PR.
- A new size or weight, or uppercase "eyebrow" labels, need an amendment here first.
