# Ontology definitions use independent entity storage

- **Status:** Accepted
- **Revisions:** v1 2026-10-14 (initial) · v2 2026-10-14 (semantic identity) · v3 2026-10-14 (native IRI creation) · v4 2026-10-14 (client IRI fidelity) · v5 2026-10-15 (native axiom ownership) · v6 2026-10-15 (derived reference index) · v7 2026-10-15 (unreleased 2.1.0 migrations and scoped axiom reset) · v8 2026-10-15 (metadata usage search by concept UUID) · v9 2026-10-15 (shared search and CSV definitions) · v10 2026-10-15 (release-only review and affected-definition validation) · v11 2026-10-15 (metadata annotations moved to a follow-up) · v12 2026-11-21 (2.1.0 has shipped) · v13 2026-12-20 (every connection runs at READ COMMITTED)
- **Deciders:** Harsha
- **Guard:** `OntologyEntityDAOTest`, `OntologyDefinitionTest`, `CollectionDAOCompositionTest`, `IndependentOntologyAxiomIT`, `OntologyReferencesTest`, `OntologyReferenceDAOTest`, `OntologyReleaseCaptureTest`, `IndependentOntologyReferenceIT`
- **Related:** [Organizational ontology design](../plans/2026-10-14-organizational-ontology-design.md)

## Context

Ontology Studio currently stores its formal model in glossaries and glossary terms. Organizations
need independently governed ontology definitions, while business glossaries must retain their
configurable relationships, tagging and Relations Graph. Ontology Studio is unreleased, so existing
glossaries need no conversion into ontology entities.

## Decision

Store `Ontology`, `OntologyConcept` and `OntologyProperty` in dedicated entity tables. Use the
existing `EntityDAO` JSON persistence, FQN hashing, generated database columns and native migration
mechanisms on both MySQL and PostgreSQL. Schema-first models carry explicit semantic IRIs and
ontology membership. Concepts and properties have separate identity and kind fields; neither is a
glossary term or a glossary relationship type.

Keep the existing `OntologyDAO` glossary graph queries and `RelationshipType` registry. Name the
new ontology entity accessor `ontologyEntityDAO` so adding independent storage does not retarget
glossary graph callers. Append all ontology DDL to the unreleased native `2.1.0` migration on
both databases. The runner reprocesses the highest executed version in each release train; adding
a later 2.1.x migration would prevent subsequent 2.1.0 additions from running on upgraded databases.
Use unique MySQL guard variables and statement names because the runner deduplicates statement
text across versions. Do not convert glossary records.

## Consequences

The storage foundation can be tested without a glossary or RDF store. Repository lifecycle,
approval enforcement, ontology API and Studio integration, release storage and metadata annotations
remain separate implementation steps from this storage change. Working definitions use ordinary
entity history. Only immutable releases carry an approval status; working edits never grant
publication approval. Metadata annotations, search projection and CSV support below are preserved
in a follow-up patch; the native entity/publishing change does not extend `TagLabel`.

The Studio UI and glossary Relations Graph remain supported. Reusing graph rendering does not
justify sharing their domain-specific persistence or mutation handlers.

## Amendment: semantic identity

Concept and property tables each enforce uniqueness of the exact semantic IRI within their owning
ontology, including soft-deleted definitions. Different ontology modules may reuse an IRI. Ontology
IRIs have a lookup index without deployment-wide uniqueness. An IRI is compared as its original
string, including case and Unicode; Java URI equality must not normalize scheme or host case for
this check. Changing a definition's IRI requires a new definition.

Use generated `iriHash` columns and `(ontologyId, iriHash)` unique indexes on both databases,
following the existing hashed identity lookup pattern. These are MD5 lookup keys, not integrity
proofs; reviewed content and workflow evidence continue to use SHA-256. A future IRI lookup must
compare the complete stored IRI after finding its hash. A hash collision must reject an insertion,
never resolve a different definition as the requested one.

## Amendment: native IRI creation

Concept and property creation may omit the IRI. Mint it once from the owning ontology's namespace
and the new entity UUID, using the existing IRI minter's namespace separator rules. Names and
labels do not participate. Imported definitions retain their explicitly supplied IRIs. PUT with
an omitted IRI preserves the existing definition's identity, including when restoring a deleted
definition. PATCH cannot remove it. Persisted entities still require an absolute IRI.

## Amendment: client IRI fidelity

Use the shared `ontologyIri` schema with JSON Schema `format: iri`. The generated Python model
must retain the original string; URL models normalize host/scheme casing, Unicode and escaping.
Java keeps `URI` for parsing and absolute-IRI validation, but set-valued semantic references use
lists and explicit string-based duplicate checks: Java URI equality can merge distinct semantic
identifiers. Ordered property chains permit repetition. Namespace uniqueness also compares the
exact string, without URI normalization. `test_ontology_iris.py`, `OntologyDefinitionTest` and the
ontology property/resource integration tests guard client-to-database round trips.

## Amendment: axiom ownership

`OntologyAxiom` belongs to an independent ontology and implements `OntologyDefinition`, as do
concepts and properties. Definitions have no individual review lifecycle. The shared ontology lock
coordinates axiom writes with release capture. Captured axiom members retain their payload after a working
edit or deletion and enforce axiom read permissions.

Native migration 2.1.0 replaces the unreleased axiom table's generated glossary owner column and
index with `ontologyId`. Before adding the non-null generated owner column, delete only
unreleased axiom rows without an ontology owner, their relationship/history rows and development
glossary-scoped change sets containing axiom operations. This is an explicit reset of development Studio axioms;
export any wanted draft axioms before upgrading and recreate them under an ontology.
Existing native axiom rows survive replay. Glossaries, terms and configurable relations are not
modified or converted. Axiom listings filter by that ID. Concept, property and axiom listings use
`(ontologyId, deleted, name, id)` indexes to match the standard entity cursor order. Local property checks use only the owning ontology, with exact IRI
comparison after hashed property lookup. The glossary relationship-type registry does not define
ontology properties, and glossary export no longer reads independent axiom rows. Native imports
are deferred; native entity schemas expose no imports field.

Nested expression and literal IRIs use the shared exact-IRI schema. Enumeration members retain
string-distinct identifiers in generated clients and reject exact duplicates in the authoring
guard.

The authoring guard permits an IRI to name both a class and an individual, as specified by
[OWL 2 entity declarations](https://www.w3.org/TR/owl-primer/#Entity_Declarations). The previous
class/individual exclusion applied an OWL 1 restriction to an OWL 2 editor. Assertions and
restrictions must instead respect each declared property's object/data/annotation kind. The
profile tests, native axiom API tests and an OWL API round trip guard these rules.

## Amendment: derived references

Native migration 2.1.0 adds `ontology_reference` on both databases. Definition JSON remains the
source of truth. Replace a definition's reference rows in the same retained transaction and under
the same ontology lock as its write. The shared write boundary covers ordinary edits, deletion
and restoration. Native bulk/CSV authoring is deferred. A failed write rolls back both representations.
Released payloads do not depend on this working index.

Index property domains, ranges, inverses, chains and disjointness; concept mapping targets and
schemes; and every IRI in an axiom, including nested expressions and literal datatypes. Deduplicate
only matching role and exact IRI spelling, retaining multiple roles for the same target. Iterative
expression traversal and reference collection have a combined 10,000-step limit per definition;
overflow fails the write instead of storing an incomplete index.

Use `(sourceType, sourceId, role, iriHash)` as the primary key and index
`(ontologyId, iriHash, sourceType, sourceId, role)` for reverse lookup. SHA-256 hashes the exact IRI
bytes for this index; a hash match still requires full, case-sensitive IRI equality. No IRI lookup
resolves a definition from an unrelated module. The working-reference API pages by source type,
source UUID and role and requires read authorization on each returned source definition. This is
local reference impact, not transitive import resolution or proof of logical consistency.

## Amendment: validation cost and hierarchy

Store named subclass relationships only as ontology-owned `OntologyAxiom` rows. Concept reads
expose derived, read-only `superClasses` and `subClasses`; these are neither persisted nor included
in semantic digests. Reject named subclass cycles and subclass relations on SKOS-only concepts.
Class concepts cannot use individual `sameAs` mappings as a substitute for class equivalence.

Documentation and ownership edits do not reload the complete ontology. Semantic writes read the
changed definitions, their dependent definitions, referenced declarations and subclass ancestors
through the reference index. These reads share the ontology state lock; MySQL reads that must see
recently committed changes use locking reads, including both sides of the reference/axiom join.
Cycle detection identifies every member of a strongly connected component without recursion.
An invalid unrelated draft does not prevent repairs. Capture still validates the complete model.

## Amendment: 2.1.0 has shipped

The "unreleased 2.1.0 migrations" of v7 no longer hold. 2.1.0 shipped as the final release
`2.1.0-release` on 2026-11-20, so its migration folder is closed: a database that has run it never
reads an earlier folder again, and a statement added to it would run only on a database that
upgrades from before 2.1.0. Ontology tables and indexes added after that date go in the next
folder that has not shipped, starting with `2.2.0`, and a data change to a seeded row needs its
own `runOnce` step in that release. The shape table is the first to follow this.

## Amendment: READ COMMITTED replaces FOR UPDATE on working-model reads

The validation-cost amendment above required MySQL `FOR UPDATE` reads on `ontology_reference` and
definition joins to see recently committed rows under `REPEATABLE READ`. On MySQL 8.4, locking
reads over `ontology_reference_target_index` take InnoDB secondary-index gap locks across unrelated
ontologies and deadlock concurrent writes to distinct ontologies.

Instead, every ontology definition write transaction (`OntologyEntityRepository`, except
`OntologyReleaseRepository`, which does not run working-model validation and participates in
`TaskRepository` review transactions) opens at `TransactionIsolationLevel.READ_COMMITTED` while
serializing same-ontology writes on the primary-key row of `ontology_state`. Under `READ
COMMITTED`, plain `SELECT`s read the latest committed rows of the locked ontology without taking
secondary-index gap locks, and MySQL joins on `ontology_reference` pin `FORCE INDEX
(ontology_reference_target_index) STRAIGHT_JOIN` so they scan only the owning ontology's rows.
Every outer transaction that writes ontology definitions (including native change sets and library
pack installs via `OntologyChangeApplicationService`) must open at `READ_COMMITTED`;
`EntityRepository.enterRetryableBoundary` fails fast if a `READ_COMMITTED` repository attempts to
join an outer transaction opened at a different isolation level.

## Amendment: every connection runs at READ COMMITTED

Ontology writes no longer choose their own isolation level. Every MySQL connection the server
opens runs at `READ COMMITTED` (ADR:2026-12-20-every-connection-runs-at-read-committed), so an
ontology write runs there whichever transaction it joins, and the outer transactions named above
need no level of their own. `OntologyEntityRepository` and `OntologyReleaseRepository` no longer
override the level, and `EntityRepository.enterRetryableBoundary` no longer checks it on join.
The `ontology_state` row lock and the pinned `ontology_reference` joins stay as described above.
