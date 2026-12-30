# Description previews cut at fixed character limits, with Show more on the line where the text ends

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Rohit Jain
- **Guard:** `Description.test.tsx` (600-character limit), `DescriptionSection.test.tsx` (120-character
  limit, `xs` toggle), `RichTextEditorPreviewerV1.test.tsx` (inline toggle class, collapse on new
  text), `entityColumnPanel.contract.tsx` (drawer expands behind Show more); reviewer for the CSS
- **Related:** #39696, #40093

## Context
Long descriptions collapsed early and the toggle was easy to miss. Each surface used a different
mechanism and label: the entity page cut at 350 characters with a small `more` on a new line, the
entity drawer clamped to two lines with CSS and measured overflow to show `Show More` on a new line,
and table cells clamped by height with a fade and `View more`. Design asked for one label, a toggle
the same size as the text, and the toggle on the line where the text ends, never on a line of its
own.

## Decision
- Descriptions that collapse behind a toggle use one previewer, `RichTextEditorPreviewerV1`, which
  cuts the text at a fixed number of visible characters (`getTrimmedHtmlContent`) and appends `...`.
- Limits: 600 characters on the entity page (`ENTITY_DESCRIPTION_MAX_PREVIEW_CHARACTERS`), 120 in
  the entity drawer, explore and lineage panels (`SUMMARY_DESCRIPTION_MAX_PREVIEW_CHARACTERS`), and
  350 everywhere else (`DESCRIPTION_MAX_PREVIEW_CHARACTERS`). The drawer limit does not adapt to
  the panel width.
- The toggle reads `Show more` / `Show less`, uses the description's font size (`readMoreSize`), and
  sits inline after the text. A non-breaking space and `white-space: nowrap` tie it to the last
  word, so when the line is full the last word wraps with it.
- Table description cells are the exception: they keep their height clamp, fade and toggle below
  the text (`RichTextEditorPreviewNew`), and only share the label.

## Consequences
One mechanism and no layout measurement: the preview is decided before render, so it cannot
flicker or loop. The cost is that the preview length is in characters, not lines, so a narrow
panel shows more lines than a wide one. Revisit if a surface needs an exact line count; that would
need measuring the rendered text, which was tried and dropped as too complex for a toggle.
