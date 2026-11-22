# A class has at most one display-name property, marked by om:displayNameIntent

- **Status:** Accepted
- **Revisions:** v1 2026-11-21 (initial)
- **Deciders:** Ontology maintainers
- **Guard:** `OntologyStructureValidatorTest#aClassHasAtMostOneDisplayNameProperty`,
  `OntologyReleaseContentDigestTest` and
  `OntologyPropertyResourceIT#aDataPropertyCanBeItsClassDisplayNameAndEachClassHasOne`
- **Related:** ADR:2026-11-07-ontology-property-hierarchies-are-superproperty-fields

## Context
A data property can say it is an identifier (`isIdentifier`). Clients also need to know which data
property holds the human-readable name of a class's instances, and exactly one answer per class,
or they have to guess. Release digests seal every property, so a new field must not change the
digest of a property that never sets it.

## Decision
`ontologyProperty` gains `isDisplayName`, a boolean that only a data property may set. It has no
schema default: an unset flag is absent, so a property that never sets it seals the same content
and digest as before. `false` and absent mean the same to every reader, so a write that states `false` stores it as absent.
The CSV format has no column for the flag, so a CSV import keeps the stored flag and a Turtle import
takes it from the file.

The RDF term is the annotation property `https://open-metadata.org/ontology/displayNameIntent`,
written as `"true"^^xsd:boolean` only when the flag is set, and read like `identifierIntent`: any
other value is a 400, and a missing statement imports as no flag.

Within one ontology, two undeleted data properties that share a domain class cannot both set the flag.
The ontology structure check enforces it on every write, on import apply and on release capture,
and reports `DUPLICATE_DISPLAY_NAME` at `/isDisplayName` naming both properties. The second write
is refused instead of moving the flag, so no write changes a property its author did not touch.

## Consequences
Moving the flag to another property takes two writes: clear it, then set it. A property with
several domain classes conflicts with any other flagged property on any of them. Revisit the
refusal if an author needs an atomic swap.
