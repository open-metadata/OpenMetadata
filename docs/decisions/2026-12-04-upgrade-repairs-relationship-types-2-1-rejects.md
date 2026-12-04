# The 2.1.2 upgrade repairs relationship types a 2.1 save rejects

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** RelationshipTypeRepairTest; RelationshipTypeRepairMigrationIT; RelationshipTypeResolverTest#requireLooksUpADottedNameAsOneQuotedSegment; LegacyRelationshipTypeSynchronizerTest#upsertFindsADottedNameUnderItsQuotedFqn; RelationshipTypeResourceIT#putUpdatesATypeWhoseNameHoldsADotInPlace
- **Related:** ADR:2026-12-04-upgrade-turns-free-text-relation-inverses-into-relationship-types; ADR:2026-11-11-a-data-migration-carries-its-own-logic

## Context

The released 2.1.0 data migration stored every 2.0 relation type as a `RelationshipType` without
the checks a 2.1 write runs (`RelationshipTypeValidator` and the unique predicate check). 2.0
accepted shapes 2.1 rejects, so after an upgrade that succeeded:

- saving such a type with no change fails: a symmetric type naming another type as its inverse, a
  relative predicate, an incompatible characteristic pair, an asymmetric type that is its own
  inverse, a functional type with no limit of one;
- two types share a predicate, so whichever is saved second fails, and a seed type whose predicate
  a custom type holds is never created (each start logs "already governed by");
- glossary term links stored under a text that names no type (the inverse text of a type deleted
  in 2.0) fail to read: the term page, the relations graph, search, PATCH and CSV export all error;
- links 2.1.0 could not resolve never got the type id and json fields 2.1 reads;
- a name 2.0 defined twice kept its last definition, so a type can lack the inverse its partner
  names (`controlledBy` names `controls`, which names none); a link authored from the higher term
  then reads as the partner's inverse on both terms;
- a name holding a dot was stored under a hash no lookup computes.

Clusters already at 2.1.0 or 2.1.1 do not run the corrected 2.1.0 migration again, so the repair
is a 2.1.2 step, run once.

## Decision

In one transaction, each stored type is changed only as far as a 2.1 save requires:

1. The FQN is the quoted name and `fqnHash` its `buildHash`.
2. Both characteristics of an incompatible pair (symmetric/asymmetric, reflexive/irreflexive,
   asymmetric/reflexive) are cleared; a functional type gets `sourceMax` 1 and an inverse
   functional one `targetMax` 1; a symmetric type becomes its own inverse; an asymmetric type that
   is its own inverse loses asymmetric. A live, non-symmetric type with no inverse that exactly one
   live type names gets that type as its inverse, as a 2.1 restore relinks a partner, unless a link
   stored under it has `sourceTermId` equal to its `toId`. 2.1.0 set every older link's source to
   its `fromId`, so such a link was authored on 2.1 from the higher term while the type had no
   inverse, and a pair would read it the other way round; that type is left and logged. Inverse
   references are refreshed to their target's name.
3. Every type ends with an absolute predicate no other type holds. A seed type's predicate is
   reserved for that seed. Otherwise one holder keeps a predicate: live before deleted, system
   before custom, the type whose own default it is, then by name. Every other holder, and any type
   with a relative predicate, gets its default predicate with a numeric suffix until free; its IRI
   follows when it was unset or equal to the old predicate.
4. Each stored link text that names no type exactly moves to a live type named by it ignoring
   case, else to a new associative type whose display name is the text; texts that differ only in
   case share it. A display name is never matched, as 2.0 resolved link types by name only. A
   blank text moves to `relatedTo`.
5. Every glossary term link's type id and json fields are set from its column, as 2.1.0 did for
   the links it resolved.

The step works on rows and JSON trees, as every step after 2.1.0 does: the seed predicates it
reserves, a created type's shape and id, and the default predicate are its own constants, frozen
at the 2.1.2 seeds and formats. A type the repair does not need is not written, and a second run
changes nothing. Every runtime lookup of a type by name (the resolver, the settings synchronizer,
PUT `/relationshipTypes`) quotes the name, as the stored FQN is quoted.

## Consequences

Every upgraded type can be saved again, the seed types are created on the next start, and every
link reads under a stored type. Changes are logged per type. When the log reports changed
predicates or moved links, reindex the RDF store and the glossary term search index: search
documents carry each term's related terms with their relation type and are not rewritten here.

Left alone on purpose: names that differ only in case (2.1 allows them) and links of a
soft-deleted type, which 2.1 refuses until the type is restored. Link direction is not rewritten:
every writer since 1.3 stores a term link from the lower term id (Java `UUID` order), and the
migrations never swap it, so no stored link is the other way round. A link 2.0 stored under another
type, as a symmetric type's inverse, keeps reading as that type: 2.0 kept no trace of the type it
was saved under. The deprecated `/system/settings` relation type endpoints still read the 2.0
settings row, which this step does not rewrite; a write through them maps that row again. The UI
no longer calls them.
