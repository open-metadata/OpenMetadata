# The impact screen, its link and its tools hold one question

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Guard:** `ImpactAnalysis.utils.test.ts`, `ImpactAnalysis.test.tsx`, `ImpactTools.test.tsx`, `TellOwnersModal.test.tsx`, `useLineageFilterLink.test.tsx`, `CustomControls.test.tsx` "keeps the filters when the view is switched"
- **Related:** ADR:2026-12-24-lineage-is-read-by-one-walker-over-the-tables, ADR:2026-12-24-lineage-remembers-when-an-edge-appeared-or-went

## Context
The impact table asked three endpoints, each with its own parameters. Its column view was built in the
browser from one page of assets for each hop, so the CSV and the screen could disagree. Switching
between the graph and the table cleared the filters, and a shared link kept only the view, the
direction and the depth.

## Decision
- The screen makes one `LineageQuery` out of its options and the filter bar. The table, the graph,
  the CSV, "why is this here?", a comparison, a saved analysis and a message to the owners all send
  that query to `/v1/lineage/impact`. The browser draws the answer and computes nothing from it.
- The link holds every option. `dir` and `depth` keep the names they have had, `impact` holds the
  other options that are not the default as JSON, `filters` holds the filter bar, and `since` opens
  the comparison with that time. A part that cannot be read counts as not given.
- Filters stay when the view is switched, in both directions.
- What the answer leaves out is said above the rows: a limit that was reached, assets the person may
  not view, steps without column mappings, and assets the graph has no room for. An asset reached by
  a step without column mappings keeps its row at column level.
- The graph draws at most the 200 nearest assets. More cannot be told apart, and the table has them.
- A message or a task to an owner says how many of the affected assets they own and links to the
  analysis. It names no asset, because the sender may see assets that the owner may not.
- Owners are told through the existing conversations and tasks, and selected assets are changed
  through the existing tag and patch endpoints, so permissions, events and alerts stay as they are.
- While the lineage tables are off, the server answers 503 and the screen shows the table it had
  before, which reads search.

## Consequences
- A new option is a field of `LineageQuery`, of `ImpactOptions` and of the two functions that turn one
  into the other. Links and saved analyses made before it stay valid.
- Renaming a field of `ImpactOptions` breaks shared links and must keep reading the old name.
- An analysis that is saved shows what changed when it is opened. Nothing watches it in between, so
  nobody is notified of a change they did not look for.
- `LineageTable` goes when lineage no longer reads search.
