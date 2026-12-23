# The 2.1 upgrade turns a free-text relation inverse into a relationship type

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** OntologyMigrationTest#createsTheInverseTypeAFreeTextInverseNamed; OntologyMigrationTest#resolvesAnInverseThatNamesAnExistingTypeInAnotherCase; OntologyMigrationTest#anInverseMatchingOnlyAnotherTypesDisplayNameGetsItsOwnType; OntologyMigrationTest#generatedNameNeverCollidesWithAnExistingType; OntologyMigrationTest#aSymmetricTypesFreeTextInverseIsTheTypeItself; OntologyMigrationTest#aNameDefinedTwiceKeepsTheSystemDefinitionElseTheFirst; LegacyRelationshipTypeMapperTest#aNameWithASpaceGetsAnEncodedDefaultPredicate; LegacyRelationshipTypeMapperTest#aDottedNameIsStoredUnderTheQuotedFqnItIsLookedUpBy; OntologyInverseRepairMigrationIT
- **Related:** ADR:2026-11-19-relationship-type-references-carry-their-name; ADR:2026-12-04-upgrade-repairs-relationship-types-2-1-rejects

## Context

In 2.0 a glossary term relation type's `inverseRelation` was free text: the settings form did not
check it against the configured types. A link saved from the inverse end was stored with that text
as its `relationType`, because the canonical row is keyed by the smaller term id and takes the
inverse name when the link points the other way.

2.1 turns each configured type into a `RelationshipType` entity, and both the inverse reference
and every stored link must name one. An inverse that names no type made the 2.1.0 data migration
throw, which halted the upgrade, and the links stored under that text could not be read in 2.1
even if the migration got past it.

Dropping the inverse is not enough: the links stored under the text would still name no type.
Rewriting those links onto the base type in reverse would change rows the user saved without
saying so, and would discard the inverse label they chose.

## Decision

Before mapping the settings, the 2.1.0 data migration keeps one definition per name, since each
name becomes one stored type: the system-defined one, else the first. The others are dropped from
the settings row and logged. It then resolves every inverse that does not match a configured type
name exactly:

1. A blank inverse is removed.
2. A symmetric type's inverse points at the type itself, since a symmetric relation is its own
   inverse; links stored under the text are renamed to the type.
3. An inverse that matches a configured type's name ignoring case points at that type. A display
   name is never matched: 2.0 resolved an inverse by name only, so text equal to another type's
   label (for example "Controlled By" on `regulates`, while `controlledBy` is the inverse of
   `controls`) was never that type, and reusing it would leave a one-way pair.
4. Otherwise a type is added to the settings for it: the display name is the inverse text; the
   name is that text in camelCase or, when that is not a valid name, `inverseOf<BaseName>`; a
   numeric suffix makes it unique ignoring case, and it is capped at 60 characters, below the
   64-character `relationType` column. It names the base type as its inverse, keeps the
   base type's category and symmetric flags, and mirrors the directional ones (`sourceMax` and
   `targetMax`, functional and inverse functional, domain and range, one-to-many and many-to-one).
   Types that name the same missing inverse, ignoring case, share one added type.

Glossary term links stored under the old inverse text are renamed to the resolved name, in the
column and in `json.relationType`. Where the same pair already has a row under that name, the old
row is deleted instead. Links are renamed before the settings are written back, so an interrupted
run repeats the whole repair. A second run finds nothing to repair. On MySQL the stored text is
matched byte for byte, so a case-insensitive collation cannot merge two texts that differ in case.

The conversion into `relationship_type_entity` runs in one transaction and only when that table is
empty, and it only inserts. A changed 2.1.0 migration runs again on a cluster still at 2.1.0, and
by then the table holds the types as 2.1 edited, deleted or hard-deleted them; overwriting them
from the 2.0 settings would undo that. Each row's FQN is the quoted name and its `fqnHash` is
`FullyQualifiedName.buildHash` of it, the hash a lookup by name computes, so a name holding a dot
is one segment. A type with no predicate gets the default one with the name URL-encoded, so a name
holding a space yields a valid URI.

## Consequences

Upgrades from 2.0 no longer stop on an unmatched inverse, and every link saved in 2.0 is readable
in 2.1 under a type the administrator can see, rename or edit. The added types are not system
defined. The repair runs only inside the 2.1.0 data migration: settings saved later go through
the 2.1 relationship type API, which already requires an inverse to name a type.
