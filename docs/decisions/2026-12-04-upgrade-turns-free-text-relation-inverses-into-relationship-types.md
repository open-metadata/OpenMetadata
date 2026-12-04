# The 2.1 upgrade turns a free-text relation inverse into a relationship type

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** OntologyMigrationTest#createsTheInverseTypeAFreeTextInverseNamed; OntologyMigrationTest#resolvesAnInverseThatNamesAnExistingTypeInAnotherCaseOrByDisplayName; OntologyMigrationTest#generatedNameNeverCollidesWithAnExistingType; OntologyInverseRepairMigrationIT
- **Related:** ADR:2026-11-19-relationship-type-references-carry-their-name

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

Before mapping the settings, the 2.1.0 data migration resolves every inverse that does not match
a configured type name exactly:

1. A blank inverse is removed.
2. An inverse that matches a configured type's name ignoring case, or else its display name
   ignoring case, points at that type.
3. Otherwise a type is added to the settings for it: the display name is the inverse text; the
   name is that text in camelCase or, when that is not a valid name, `inverseOf<BaseName>`; a
   numeric suffix makes it unique ignoring case, and it is capped at 60 characters, below the
   64-character `relationType` column. It names the base type as its inverse, keeps the
   base type's category and symmetric flags, and mirrors the directional ones (`sourceMax` and
   `targetMax`, functional and inverse functional, domain and range, one-to-many and many-to-one).
   Types that name the same missing inverse share one added type.

Glossary term links stored under the old inverse text are renamed to the resolved name, in the
column and in `json.relationType`. Where the same pair already has a row under that name, the old
row is deleted instead. Links are renamed before the settings are written back, so an interrupted
run repeats the whole repair. A second run finds nothing to repair.

## Consequences

Upgrades from 2.0 no longer stop on an unmatched inverse, and every link saved in 2.0 is readable
in 2.1 under a type the administrator can see, rename or edit. The added types are not system
defined. The repair runs only inside the 2.1.0 data migration: settings saved later go through
the 2.1 relationship type API, which already requires an inverse to name a type.
