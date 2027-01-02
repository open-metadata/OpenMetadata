# Inbox text reviews default to side by side and virtualize long comparisons

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** SchmidtCode
- **Guard:** `AiInboxTaskPanel.browser.test.tsx` (initial comparison, view switching and scrolling through 100 paragraphs), reviewer for sizing
- **Related:** #40605, #41961

## Context

Reviewers need to distinguish the existing description from the suggestion without reading both in full. The old panel already placed the two texts in separate columns. A long rewrite can mount two rich-text editors per comparison row, including rows well outside the visible area.

## Decision

When the reviewer has no saved `textChangeView`, use `split` (Side by side). This keeps the existing column order and adds word-level marks. Respect a saved choice of `original`, `split` or `inline` across tasks and when switching between the embedded and full-screen views.

Virtualize highlighted comparisons with more than 50 comparison rows, following the UI performance guideline for rich content. Count rows after grouping unchanged blocks, not lines of Markdown or rows inside a table. Use a 480 px viewport with an initial estimate of 40 px per row. This allows roughly twelve short rows in view while leaving space for the task controls. The list measures the rendered content because tables and code can be taller.

## Consequences

Short comparisons use normal document flow. Longer ones have their own keyboard-focusable scroll area and only mount nearby rows. Browser find cannot search unmounted rows. The threshold does not limit the size of a single block. Revisit the sizing if profiling shows slow mounting or reviewers cannot navigate long suggestions comfortably.
