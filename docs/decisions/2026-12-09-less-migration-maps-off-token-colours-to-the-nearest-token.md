# A LESS-to-Tailwind migration maps off-token colours to the nearest token

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Harshit Shah
- **Guard:** `yarn token-audit` and `yarn tw-audit` (fail on raw colours and hex); reviewer for the
  per-PR deltas table
- **Related:** open-metadata/openmetadata-collate#8288; ADR:2026-12-08-less-migration-keeps-what-a-fresh-page-load-shows

## Context
Legacy LESS paints some elements with colours no design token holds: antd-era hex values
(`#e8e8e8`, `#f2f2f2`, `#1890ff`) and `rgba()` tints of brand colours. Keeping them exact on a
`tw:` class needs an arbitrary value (`tw:bg-[#f2f2f2]`), which the audits reject and which never
follows dark mode. Off-scale spacing has the same problem against the spacing scale.

## Decision
- Light mode keeps its exact colour whenever a token holds that value.
- A colour no token holds maps to the nearest semantic or utility token for the same role
  (background, border, text, foreground). The light value may shift by that small delta; dark
  follows the token.
- Off-scale spacing rounds up one step, as in ADR:2026-10-20-less-non-colour-values-read-tailwind-theme-vars.
- Moving an element onto a core component adopts the core component's look
  (ADR:2026-10-11-migrated-antd-components-adopt-core-styling).
- Every such delta is listed in the PR's deltas table with its before and after value.

## Consequences
Migrated elements carry only tokens, so they theme in dark without overrides. Light mode can shift
by a few RGB units on the listed elements; reviewers check those against the table and screenshots
instead of each PR re-arguing exactness.
