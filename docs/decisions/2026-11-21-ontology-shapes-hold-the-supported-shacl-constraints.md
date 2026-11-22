# Ontology shapes hold eight SHACL constraints, and report every other construct instead of refusing the file

- **Status:** Accepted
- **Revisions:** v1 2026-11-21 (initial) · v2 2026-11-21 (deletes, import bounds and atomicity, reported constructs, size, upgrade)
- **Deciders:** Ontology Studio team
- **Guard:** `OntologyShapeRulesTest`, `OntologyShaclRoundTripTest`, `OntologyShapeValidationTest`, `OntologyShapeResourceIT`, `IndependentOntologyShapeReleaseIT`, `IndependentOntologyShapeDeleteImpactIT`, `IndependentOntologyShapeStatusIT`, `OntologyShapePolicyMigrationIT`, `OntologyShaclReaderTest`, `OntologyReferencesTest`
- **Related:** ADR:2026-10-14-ontology-definitions-have-independent-entity-storage, ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights

## Context
An ontology states what exists, not what a well-formed instance of a class looks like. SHACL is the
standard way to say the second, and ontology files in the wild carry SHACL node shapes next to the
OWL. The ontology release already reserved the member kind `SHAPE`, but nothing wrote it. Importing
a SHACL file whole is out of reach: SHACL has logical combinations, SPARQL constraints, property
paths and recursion, and a stored model that held all of that would need a validator of its own.

## Decision
- A shape is a native ontology entity, `ontologyShape`, owned by one ontology and living in its
  working draft like an axiom. It has a `targetConcept` (the full IRI of one class), a `severity`
  (`Violation`, `Warning` or `Info`, as SHACL defines them) and an ordered list of constraints.
- A constraint has an `id` that is unique inside its shape and does not change when the constraint
  is edited, a `path` that is the full IRI of one property, and any of `minCount`, `maxCount`,
  `classIri` (SHACL `sh:class`), `datatypeIri` (`sh:datatype`), `minInclusive`, `maxInclusive`,
  `in` and `pattern`. At least one must be present. These eight are the supported constraints.
- A shape is sealed in a release as a `SHAPE` member with the fields `targetConcept`, `severity`
  and `constraints`, and the release digest covers it. A release without shapes has the digest it
  had before.
- Release validation fails a shape whose target class or constraint path is not declared in the
  release (`UNDECLARED_CLASS`, `UNDECLARED_PROPERTY`), whose `classIri` names a class that is not
  declared (`UNDECLARED_CLASS`), whose `minCount` is above its `maxCount`
  (`SHAPE_CARDINALITY_CONFLICT`), whose `in` list is empty (`SHAPE_EMPTY_VALUE_LIST`), or that is
  otherwise malformed, such as a repeated constraint id or a pattern that does not compile
  (`SHAPE_INVALID_CONSTRAINT`). Saving a shape applies the checks that need no other definition;
  the checks that name other definitions wait for the release, because the class or property may
  be declared a moment later.
- SHACL is a Turtle export of the shapes (`format=shacl`) and an import (`POST
  /v1/ontologyShapes/import`). Each shape is an `sh:NodeShape` named by `sh:name`, with one
  `sh:property` node per constraint. The node is named by its shape's IRI, `#` and the constraint
  id, so a re-import reads every id back, and `sh:order` keeps the authored order. A node that is
  not named that way, such as a blank node in a file from elsewhere, gets `c1`, `c2` and so on in
  the order the constraints are held.
- Import takes every shape with one IRI `sh:targetClass` and the supported constraints of its
  property nodes with a single-IRI `sh:path`. Every other SHACL construct, such as `sh:or`,
  `sh:sparql`, `sh:qualifiedValueShape`, `sh:closed`, a path that is not a single IRI, or a
  second kind of target, is named in the response and left out. It is a report, not an error. A
  shape the rules above would refuse fails the whole request before anything is written.
- Shapes are left out of the OWL graph projection. They do not change what the ontology means, so
  the graph and its disjointness and hierarchy checks stay as they were.

## Consequences
A file with constructs the model does not hold still gives its owner the supported part at once,
and the response lists what to do by hand, which refusing the file would not. The cost is that the
imported shape can be weaker than the file's: the report is the only record of the difference, and
exporting does not bring the lost constructs back. Widening the model later adds fields and
reports fewer constructs; it does not change a stored id. A literal written with no datatype and
one written as `xsd:string` are the same RDF term, so an export and an import give the first form.

## Amendment

A shape names classes and properties, so the reference index holds them: the `targetConcept` and
each `classIri` as `CLASS_EXPRESSION` references and each constraint `path` as a `PROPERTY`
reference. A class or property that a live shape names cannot be deleted. The request returns 400
and names up to three of the shapes, and `GET /v1/ontologyConcepts/{id}/deleteImpact` lists each
such shape under `blockers`. Deleting or editing the shape first lifts the refusal. Saving stays
lenient: a shape may name a class or property that is declared a moment later, and declaring or
editing a definition never validates the shapes that name it, because one shape with a second
missing reference would then block an unrelated declaration. Capture still fails a dangling shape.

Shapes import through their own endpoint until change sets carry shape operations. The native
import (ADR:2026-10-19-native-ontology-imports-use-working-drafts) returns a change set for review
before anything is written. This endpoint writes the working draft directly, as saving one shape
does, and takes the same bounds as that import: at most 1,000 shapes, 100,000 statements and
10 MiB, and 30 seconds of parsing, with no relative identifiers or named graphs. It checks every
shape against the entity name rules and the shape rules before it writes anything, and refuses the
whole file with 400 if one fails; a name is never cut to fit, except that the suffix which tells
two equal names apart is fitted to the 256-character limit. The writes then run in one transaction
under the ontology's lock, so a failing request leaves the draft as it was. A `dryRun` request
writes nothing.

Reading a file reports, rather than guesses at, more than it did. A predicate that holds more than
one value (`sh:class`, `sh:datatype`, `sh:pattern`, `sh:minCount`, `sh:in`, `sh:name` and the
others) is reported under its own name, and the value first in lexical order is kept so the same
file always reads the same. A language-tagged literal in `sh:in`, `sh:minInclusive` or
`sh:maxInclusive` is reported and its constraint left out, because the model holds no language
tag. An `sh:in` list is read cell by cell, at most 1,000 of them, and a list that loops, ends
without `rdf:nil`, lacks a link or is longer is reported and its constraint left out.

A shape holds at most 200 constraints and at most 1 MiB of JSON, the member limit every other
definition meets, and both are checked when it is saved. A shape beyond either was already unable
to be captured. The table is created by the 2.2.0 migration, because 2.1.0 has shipped. A step in
that release adds `ontologyShape` to the seeded author and reviewer rules of an installed
catalog, since a seeded policy is created only when it is missing.
