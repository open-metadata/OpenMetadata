# A glossary term relation keeps the direction it was authored in

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Ontology / Governance
- **Guard:** `GlossaryTermRepositoryOntologyTest`, `TermRelationMetadataCodecTest`,
  `GlossaryTermRelationEdgeIT#ontologyEdgeKeepsAuthoredDirectionOfTypeWithoutInverse`,
  `#approvalFromTargetKeepsOneWayInverseDirection`,
  `#idlessStatusEditFromTargetKeepsAuthoredDirection`
- **Related:** #40842, #40843, ADR:2026-11-19-relationship-type-references-carry-their-name

## Context

A term relation is stored once per pair, with the lower term id as `fromId`. When the authoring
term sorts after its target, storage flips the type to its inverse. A type without an inverse
cannot be flipped, so its row reads backwards, and changing a type's `inverse` later changes how
rows already stored under it read (the follow-up named in
ADR:2026-11-19-relationship-type-references-carry-their-name). A term also lists an incoming
relation of such a type under the authored label, so an edit made from the target re-authored it
from the wrong side.

## Decision

- Each stored relation records `sourceTermId` and `authoredRelationType` (the type before any
  flip). `authoredRelationType` is declared without a default: absent means the row predates it.
- An ontology edge starts at `sourceTermId` when the stored row put that term second and storage
  kept the authored type. A row without `authoredRelationType` decides from the type's current
  inverse configuration.
- A metadata-only update (status or provenance, same presented type towards the same term)
  restores the stored row exactly, with only the edited metadata changed. It is matched by term
  and presented type, not by relation id, and never rebuilt from the presented label: a one-way
  inverse makes that label lossy, so rebuilding can reverse the edge. A type change is authored
  afresh from the editing term.
- Rows the 2.1.0 migration backfilled have `sourceTermId` equal to `fromId`, so they read as stored.

## Consequences

Relations written from now on keep their direction through inverse edits and edits made from either
term. Relations stored before this record still follow the current inverse configuration, and
relations from before 2.1.0 cannot be recovered, since their authoring side was never stored. The
term page still lists an incoming relation of a type without an inverse under the authored label;
showing it as incoming needs a direction on `TermRelation` and is left to a follow-up.
