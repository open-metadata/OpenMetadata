# The article page matches its approved design to the pixel

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial); v2 2026-12-25 (the New article page follows its design too)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `ArticlePage.browser.test.tsx`, `ContextCenterNewArticlePage.browser.test.tsx`
- **Related:** ADR:2026-10-11-migrated-antd-components-adopt-core-styling, ADR:2026-12-24-article-text-is-drafted-and-reviewed-beside-the-article

## Context
The Context Center article page was designed as a clickable prototype, and the product owner asked for
that page to be reproduced to the pixel in AI mode. Core buttons, badges, text sizes and dark-theme
colours are close to the design but not equal: a 36px core button pads 12px and draws an 18px icon
where the design has 13px and 16px, and the design uses 13px, 17px, 21px and 36px text.

## Decision
- **The article page draws its own controls at the design's sizes**, on semantic elements or
  react-aria, from one set of class recipes in `ArticlePage.styles.ts`. No core component is
  overridden at a call site. Only the New article page, which the same prototype covers, shares these
  recipes and adds its own in `NewArticle.styles.ts`.
- **Its colours are the `article-*` roles** in core `globals.css`, one value per theme.
- **Its icons are the `Article*` glyphs** in the core icon library, generated from the design's paths.
- **Everything else follows the usual rules**: pickers for owners, tags, terms, tiers and assets, and
  dialogs, are the shared components.

## Consequences
A change to core buttons or dark-theme colours does not reach this page; it is changed by hand when the
design changes. Other screens, including the article list and Classic mode, keep the core components.
Revisit when core gains these sizes, or when a second page wants the same look.
