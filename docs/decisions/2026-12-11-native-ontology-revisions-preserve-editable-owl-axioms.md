# Native ontology revisions preserve editable OWL axioms and language-tagged text

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial), v2 2026-12-11 (SKOS label selection and bundled release capacity)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `NativeOntologyRdfImporterTest`, `OntologyExpressionRdfWriterTest`, `OntologyReleaseExporterTest`, `OntologyDraftQueryTest`, `NativeOntologyCsvCodecTest`, `OntologySkosProjectionTest`, `BundledOntologyPackImportTest`, `OntologyReleaseContentDigestTest`
- **Related:** ADR:2026-10-19-native-ontology-imports-use-working-drafts

## Context

Round trips through Studio changed the asserted OWL model of the Pizza ontology and a family ontology saved in Protégé. Consumers also lost language tags, and two downloads of one working revision had different identities.

## Decision

A class complement has one structured operand. A native axiom can also carry one parsed OWL Functional Syntax axiom in `functionalSyntax`. These forms are mutually exclusive. Store each accepted axiom as a versioned member so an edit or deletion changes the next export. Materialize each axiom's anonymous RDF nodes in a fresh scope. Class and property `textAnnotations` store the predicate, lexical value and optional language. The predicate's stored values supply its exported text.

Use the same native import review for RDF and local OWL/XML, Manchester and Functional Syntax documents. Keep import declarations inert during parsing. An external source version is recorded as an editable `om:sourceVersionIRI` annotation on its source ontology IRI. Each release retains its own version identifier. The draft uses a name-based UUID derived from the ontology ID and working revision. Expanded JSON-LD node arrays let Protégé Desktop 5.6.9 open the same graph as the RDF/XML export. Native RDF/XML downloads use explicit blank-node references to preserve multi-class disjointness across OWL readers. Declared annotation assertions retain their literal or IRI values on the original subject.

Preserve named datatype declarations, definitions and ranges as editable axioms. Keep explicit declarations of built-in datatypes when a document supplies them. JSON-LD retains explicit `rdf:type` triples on RDF list cells. Negative property assertions and n-ary axioms carry release provenance directly on the OWL axiom node. Reimport recognizes provenance generated for that release and preserves the author's annotations. The [OWL 2 coverage fixture](../../openmetadata-service/src/test/resources/ontology/protege/axiom-types.ofn) exercises the standard axiom types and the six entity declaration forms.

SKOS and SKOS-XL exports select one preferred label per language. An explicit SKOS preference takes precedence over an RDFS label, with lexical order breaking ties. Other distinct labels become alternatives. Release and pack digests omit an empty text annotation set and sort a populated set so equivalent inputs retain their identity.

Preserving the FIBO production quickstart yields 97,452 definitions. Allow 100,000 members in a working snapshot or release so the pack and its root fit together. The existing 1 MiB per-member and 256 MiB total payload budgets still apply. The bundled-pack test projects the previewed definitions into release members and checks both byte budgets.
