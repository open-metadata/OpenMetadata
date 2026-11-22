# A declined definition is remembered by its content, and narrowing a draft keeps its classes

- **Status:** Accepted
- **Revisions:** v1 2026-11-22 (initial)
- **Deciders:** Ontology maintainers
- **Guard:** `OntologyDefinitionDigestTest`, `OntologyDeclinedDefinitionsTest`,
  `OntologyDeclinedDefinitionDaoTest`, `OntologyDraftNarrowingTest`,
  `OntologyDeclinedDefinitionIT` and `OntologyRolesMigrationIT`
- **Related:** ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights

## Context
A tool that proposes definitions builds a draft change set, and a person keeps some of its
operations and discards the rest. Discarding keeps the draft's operations, but nothing reads them,
so the next draft proposes the same definition again. A tool cannot tell a definition that was
declined from one that was never proposed.

A person can also narrow a draft to a subset of its operations. Nothing checked the subset, so a
property kept without the class that only a removed operation creates was accepted, and the failure
came when the draft was applied.

## Decision
**A record of declined definitions.** Table `ontology_declined_definition` holds one row per
declined definition. Its key is the ontology id, the operation type, the SHA-256 of the
definition's IRI and the payload digest. A row also keeps who declined, when, an optional reason,
the change set and the operation the definition came from.

**The digest.** The payload digest is the lower-case hexadecimal SHA-256 of the canonical JSON of
the definition, built by `OntologyDefinitionDigest`:

- object keys sorted, arrays in their order, numbers without trailing zeros, null fields left out;
- `id`, `version`, `updatedAt`, `updatedBy`, `href` and `changeDescription` left out, because a tool
  makes a fresh id on every run and the server sets the rest;
- the `ontology` reference reduced to its `id` and `type`, because the ontology is already in the
  key and its display name or description can change between runs.

Only the server computes digests. A client never canonicalizes JSON. A definition that changes in
any other field gets a new digest, so it no longer matches and is proposed again.

**The IRI of a definition.** A concept or a property uses its `iri`. An axiom has none of its own,
so it uses its `subjectIri`, and several axioms of one subject differ by digest. An operation that
carries no definition, such as a delete, cannot be declined.

**Endpoints**, under `/v1/ontologies/{id}/declinedDefinitions`:

- `POST` declines operations of one change set, named by change set id and operation ids, with an
  optional reason. The server reads the stored operations and writes one row each. A definition
  declined before keeps its first row, so declining twice changes nothing. It needs the right to
  edit the change set.
- `GET` lists rows oldest first, in pages of at most 1000 with an opaque `after` cursor. It needs
  the right that reads the ontology's working-draft change sets, which is edit on the ontology
  (ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights).
- `POST .../match` takes up to 1000 candidate operations and returns, for each in order, whether a
  row matches its type, IRI and digest, with the digest and the row. It needs the same right as
  `GET`.

**Narrowing.** `PUT /v1/ontologyChangeSets/{id}/operations` refuses a native draft with a 400 when
an operation it keeps needs a class that only a removed operation of the same draft creates. The
message names the class IRIs. The needs are the class positions preflight computes, plus the IRIs
in `requiresConceptIris`. Only the operations before the undo cursor count. A need is met by a
vocabulary class, a datatype, a class a kept operation creates, or a class the ontology already
declares. A class that nothing in the draft creates is left to the check at apply, as before.

## Consequences
A tool matches its next draft against the rows and leaves out what a person declined, and brings a
changed definition back. The rows do not expire, and no endpoint removes one, so a definition can be
proposed again only by changing it. A later change can add removal if people need it.

The digest covers server defaults too: a field that gains a default in a later release changes the
digest of every definition declined before it. Revisit the canonical form before adding such a
default.

Deleting an ontology leaves its rows, as it leaves its other side tables.

Narrowing costs one read of the ontology's declared classes when a removed operation creates a class
a kept operation needs. The undo and redo endpoints move the cursor and are not checked, so a
cursor moved past a class's creation fails at apply, as before.
