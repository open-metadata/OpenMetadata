# A glossary term relation keeps the direction it was authored in

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Ontology / Governance
- **Guard:** `GlossaryTermRepositoryOntologyTest`, `TermRelationMetadataCodecTest`,
  `GlossaryTermRelationEdgeIT#ontologyEdgeKeepsAuthoredDirectionThroughTargetEdits`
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
  restores the stored row instead of re-authoring the relation. It is never rebuilt from the
  presented label: a one-way inverse makes that label lossy, so rebuilding can reverse the edge.
  - Matching: an added relation matches a deleted one towards the same other term under the same
    presented type; among those candidates an equal relation id is preferred, but a missing or
    regenerated id still matches. The stored row is then taken by the deleted or added relation's
    id when a stored row carries it, otherwise only when exactly one stored row towards that term
    could present under the added type (the stored type, or its inverse in either direction); with
    more than one compatible row and no id match, the stored row is not guessed and the relation
    falls through to re-authoring. Matches consume deleted and stored rows one-to-one, so two
    relations cannot restore the same row. An added relation with no deleted counterpart also
    restores when its id names a stored row towards the same term under a compatible type, so an
    unrelated edit merged into an earlier same-session edit cannot re-author the relation from
    the editing term and reverse it.
  - Restore: the stored row's id, `createdBy`/`createdAt`, stored type, `sourceTermId` and
    `authoredRelationType` are kept exactly; only status and provenance take the edited values. An
    update carrying the stored relation id that omits status or provenance, including a PATCH, keeps
    the stored values instead of the prepare-time defaults; an id-less relation takes the defaults.
    The relation returned to the caller carries the restored id and audit fields, so an id-less edit
    does not hand back an id that was never stored. A legacy row missing id or audit fields adopts
    the prepared values, or the editing user and current time when there are none, so storage and
    response agree.
  - A restored relation is not a new addition for cardinality: approving an incoming relation from
    its target does not count as a second outgoing relation of the presented type. A restored
    relation whose deleted counterpart was already removed is seeded into the count as baseline when
    the editing term is its source term, so a genuinely new relation of the same authored type still
    counts against the limit; a restored relation without a deleted counterpart is not seeded,
    because its stored row is still counted.
  - The RDF replay check accepts a stored row's authored triple (and its inverse form) as well
    as the stored label, so adding an inverse to a type later does not drop a relation stored
    under its authored label before the inverse existed.
  - Anything that does not match, including a type change, is authored afresh from the editing
    term.
- Rows the 2.1.0 migration backfilled have `sourceTermId` equal to `fromId`, so they read as stored.

## Consequences

Relations written from now on keep their direction through inverse edits and edits made from either
term, and approving or editing status/provenance from either side cannot flip them when the
stored row can be identified, with or without the relation id in the request. Relations stored
before this record still follow the current inverse configuration, and relations from before
2.1.0 cannot be recovered, since their authoring side was never stored. The term page still
lists an incoming relation of a type without an inverse under the authored label; showing it
as incoming needs a direction on `TermRelation` and is left to a follow-up. Ontology
Explorer's default Model view has the same limit: it draws edges from each term's
`relatedTerms`, so for a type without an inverse the arrow can start at whichever term loads
first and point backwards. Fixing that view needs the same direction on `TermRelation` and is
left to the same follow-up; this change does not claim to fix it.
