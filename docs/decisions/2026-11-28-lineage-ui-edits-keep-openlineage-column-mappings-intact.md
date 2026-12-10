# Lineage UI edits keep OpenLineage column mappings intact

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial)
- **Deciders:** muyanli
- **Guard:** `columnTransformation.utils.test.ts`, `EntityLineageEdgeUtils.test.ts` (`getUpdatedColumnsFromEdge`, `updateColumnLineageFunction`), `EdgeInfoDrawer.test.tsx`
- **Related:** #39212, #38615, ADR:2026-11-25-openlineage-input-transformations-use-column-function

## Context

OpenLineage ingestion writes one column mapping per destination column and transformation label (ADR:2026-11-25-openlineage-input-transformations-use-column-function). Inputs that share a label share a mapping, but they are not one function over all of them. A user-entered function is different: it describes all of the mapping's inputs together. The lineage UI treated every mapping the user-entered way. When it added a column edge, it put the new source in every mapping of the destination column. When it edited one column edge's function, it changed the whole mapping (#39212).

## Decision

A mapping whose `function` is entirely in the OpenLineage label format describes exactly the inputs it lists. UI edits never add an input to such a mapping, and never change the label of an input they did not edit.

- A new column edge joins the first mapping of its destination column with no label. If there is none, it gets its own mapping.
- Editing the function of one column edge in a labelled mapping that holds other inputs moves that edge into its own mapping. The other inputs keep their label.
- Any other mapping (no function, or a user-entered one) is edited in place, as before.

The UI recognises a label by parsing `function` with `parseColumnTransformations`. A value counts only if all of it parses. Otherwise it is user text.

## Consequences

OpenLineage mappings survive UI edits, and lineage without labels behaves as before. The UI now depends on the label format of ADR:2026-11-25-openlineage-input-transformations-use-column-function, which that record calls display text. A change to that format must update `columnTransformation.utils.ts` too. A user-entered function that happens to match the format, such as `DIRECT`, is treated as a label. Once lineage carries a typed transformation field, the UI should read that field and drop the parser.

Alternatives considered:
- Using the edge's `source: OpenLineage`. It cannot tell a producer's mapping from one a user edited on the same edge.
- Merging in the server's PATCH path. The UI sends the full `columnsLineage`, so the server cannot see which edge the user meant.
