# The article pages match their approved design to the pixel

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial); v2 2026-12-25 (the New article page follows its design too); v3 2026-12-25 (so does the Articles list in AI mode); v4 2026-12-25 (where the product owner chose otherwise); v5 2026-12-25 (properties card, table block, mode menu and contents); v6 2026-12-25 (names, decisions and undo in the comments); v7 2026-12-25 (catalog picker); v8 2026-12-25 (empty states)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `ArticlePage.browser.test.tsx`, `ArticleProperties.browser.test.tsx`, `ArticleTable.browser.test.tsx`, `ArticleHistory.browser.test.tsx`, `CatalogBlocks.browser.test.tsx`, `ContextCenterNewArticlePage.browser.test.tsx`, `ContextCenterArticlesListPage.browser.test.tsx`, `emptyList.utils.test.ts`
- **Related:** ADR:2026-10-11-migrated-antd-components-adopt-core-styling, ADR:2026-10-21-empty-states-render-through-the-placeholder-wrappers, ADR:2026-12-24-article-text-is-drafted-and-reviewed-beside-the-article

## Context
The Context Center article page was designed as a clickable prototype, and the product owner asked for
that page to be reproduced to the pixel in AI mode. Core buttons, badges, text sizes and dark-theme
colours are close to the design but not equal: a 36px core button pads 12px and draws an 18px icon
where the design has 13px and 16px, and the design uses 13px, 17px, 21px and 36px text.

## Decision
- **The article page draws its own controls at the design's sizes**, on semantic elements or
  react-aria, from one set of class recipes in `ArticlePage.styles.ts`. No core component is
  overridden at a call site. Only the New article page and the AI mode Articles list, which the same
  prototype covers, share these recipes and add their own in `NewArticle.styles.ts` and
  `ArticlesList.styles.ts`.
- **Its colours are the `article-*` roles** in core `globals.css`, one value per theme. The list lies on
  the page instead of in the article's frame, so it points the line, hover and inset roles at its own
  `article-list-*` values.
- **The list shows 25, 50 or 100 rows**, as designed, not the 15, 25 or 50 of
  ADR:2026-10-13-ui-page-sizes-lists-15-25-50-grids-12-24-48. 100 is not saved as the person's page size.
- **Its icons are the `Article*` glyphs** in the core icon library, generated from the design's paths.
  Votes use the thumbs every other asset uses.
- **Comments name the person and show their picture**, also the reader's own, instead of "You". Accept and
  Reject belong to the suggestion and come before its replies. The card of a decision goes away after ten
  seconds; the undo shortcut takes the decision back until something is typed.
- **Three other things differ from the design on purpose.** Only Maximize fills the screen; the history and
  the Markdown open beside the article. The history is one list, with changes of the details between the
  versions, instead of two tabs that often showed the same. Each detail opens its picker for whoever
  has the permission to set it, in every mode; an older version is read only.
- **A table's column widths belong to the page, not to its Markdown.** They are saved in the table's
  `colgroup` and read back by the shared table cells of the block editor. Editing the Markdown keeps
  them unless the table's columns change.
- **The catalog picker is part of the text, not an overlay.** A react-aria combo box hides everything
  outside itself by changing attributes in the page; inside the editor's document that makes the editor
  redraw without end. The picker draws its own list and keeps to the combo box pattern by hand. A picked
  block stores the id and type of its asset, never its name, so a deleted, missing or closed asset can say so.
- **Empty lists say why and offer the way out.** The Articles, Documents and Archive lists of AI mode share
  one `EmptyList`, drawn as designed instead of with the placeholder wrappers. When a search or filters
  leave nothing, it counts what each single filter hides and offers to remove the ones that would show
  something, at most three. An empty folder is called empty, whatever else narrows it. The search window
  and Classic mode keep the wrappers.
- **A comment can be about the whole article.** The empty comments column and the article's menu start
  one; it quotes no words, so its card stands at the top and nothing in the text is marked.
- **Everything else follows the usual rules**: pickers for owners, tags, terms, tiers and assets, and
  dialogs, are the shared components.

## Consequences
A change to core buttons or dark-theme colours does not reach this page; it is changed by hand when the
design changes. Other screens, including Classic mode and the archive's table, keep the core components.
Revisit when core gains these sizes, or when a second page wants the same look.
