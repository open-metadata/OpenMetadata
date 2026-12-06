# A declined definition is remembered by its content, and narrowing a draft keeps its classes

- **Status:** Accepted
- **Revisions:** v1 2026-11-22 (initial); v2 2026-11-26 (canonical form stated in full and made stable for set order, empty lists and server-derived fields; narrowing checks every kept operation; a permanent delete removes the rows; declining asks the draft read right); v3 2026-12-05 (a table binding and a shape can be declined); v4 2026-12-05 (a binding is keyed by its table, role, key and row filter, not its columns)
- **Deciders:** Ontology maintainers
- **Guard:** `OntologyDefinitionDigestTest`, `OntologyDeclinedDefinitionsTest`,
  `OntologyDeclinedDefinitionDaoTest`, `OntologyDraftNarrowingTest`,
  `OntologyDeclinedDefinitionRightsTest`, `OntologyDeclinedBindingShapeKeysTest`,
  `OntologyDeclinedDefinitionIT`, `OntologyDeclinedBindingShapeIT`,
  `OntologyDeclinedDefinitionReadIT` and `OntologyRolesMigrationIT`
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

**The digest.** The payload digest is the lower-case hexadecimal SHA-256 of the UTF-8 bytes of the
definition's canonical JSON, built by `OntologyDefinitionDigest` in these steps, in this order:

1. **Round trip and defaults.** Write the definition to JSON without its null fields, read that
   back into its own type, and write it again. A field that was `null` or left out takes the
   schema's default, so the two give one digest. The defaults that carry a value are, for a
   concept: `deleted` false, `provider` "user", `abstract` false, `deprecated` false and
   `conceptType` "BOTH"; for a property: `deleted` false, `provider` "user", `isIdentifier` false
   and `deprecated` false; for an axiom: `deleted` false, `provider` "user" and `provenance`
   "Manual". Every list a schema defaults has the default `[]`.
2. **Dropped fields.** Remove these top-level fields: `id`, `version`, `updatedAt`, `updatedBy`,
   `href`, `changeDescription`, `incrementalChangeDescription`, `impersonatedBy`,
   `lifecycleStatus`, `superClasses` and `subClasses`. A tool makes a fresh id on every run, and
   the server sets the next five on every write. The last three are `readOnly` in the schema and
   derived from other rows: the superclasses and subclasses from the subclass axioms, the lifecycle
   status from the ontology's releases. A parent class a person sets stays in the digest through
   the axiom's `targetIri`, and a property's `superProperties` is a field a person sets, so both
   stay.
3. **References.** Reduce the `ontology` reference and each entry of `owners` to its `id` and
   `type`, because the other fields of a reference (name, display name, description, `href`) change
   when something is renamed or served by another route.
4. **Empty values.** Remove every field whose value is `null` and every field whose value is an
   empty array, at any depth, so `owners: []` and a missing `owners` agree.
5. **Order.** Sort object keys by their code points at every depth. An array keeps its order,
   except the arrays the schema marks `uniqueItems`, which are sets: at the top level of a concept
   `synonyms`; of a property `domain`, `range`, `enumValues`, `characteristics`, `disjointWith` and
   `superProperties`; of an axiom none. Sort the elements of a set by the compact JSON text of each
   element and drop duplicates. `propertyChain` and an axiom's `expressions` are ordered, and keep
   their order.
6. **Numbers.** Write a number as its decimal value with trailing zeros removed, in the form of
   Java's `BigDecimal.toString`: `1.50` is `1.5`, and `10` is `1E+1`.
7. **Text.** Write compact JSON, with no space after `:` or `,`, strings in UTF-8 with no `\u`
   escapes except where JSON requires them, and hash those bytes.

The canonical text of the class `Order` in the unit test is
`{"abstract":false,"conceptType":"OWL_CLASS","deleted":false,"deprecated":false,"description":"A purchase a customer placed","displayName":"Order","fullyQualifiedName":"sales.Order","iri":"https://example.org/sales/Order","name":"Order","ontology":{"id":"00000000-0000-0000-0000-0000000000a1","type":"ontology"},"provider":"user"}`
and its digest is `d1bef0ebba86898d77e8b761c7d6c1c67a6de316a2d48a8e1595a714077b991b`. The data
property `total` of the same test gives
`dede90b4844e19579b0fc16accf3937493626d37d4cc668960eb95bdece30d10`.

Only the server computes digests. A client never canonicalizes JSON. A definition that changes in
any other field gets a new digest, so it no longer matches and is proposed again.

**The IRI of a definition.** A concept or a property uses its `iri`. An axiom has none of its own,
so it uses its `subjectIri`, and several axioms of one subject differ by digest. An operation that
carries no definition, such as a delete, cannot be declined.

**A table binding and a shape.** An `UPSERT_BINDING` operation stands under the binding's class
IRI, and an `UPSERT_SHAPE` operation under the shape's `targetConcept`. A binding's digest is the
SHA-256 of the canonical JSON of the binding's table, role, `subjectKey` and row filter. The class
stays out, because a record keeps it as its IRI, and so do the columns and their joins. A reviewer
who rejects a binding rejects mapping that class to that table with that key and filter, and a
declined binding must stay declined when the same review declines one of its columns: a tool
that cuts the declined property or relation builds the binding without that column, and a digest
over the columns would then no longer match. A binding that differs only in which columns it maps
is the same declined binding. Another table, role, key or filter is another binding. The steps 1, 4,
6 and 7 above apply, with keys sorted. A binding with no role and one whose role is `null` or whose
`subjectKey` is empty give one digest. The `subjectKey` keeps its order, because a contributing
table pairs its key with the identity table's by position. A shape's digest is the SHA-256 of the canonical
JSON of its constraints alone, in authored order, so a fresh id, name or description does not
change it and another constraint does. A changed binding or shape does not match. The digests of
the test fixtures are pinned in `OntologyDeclinedBindingShapeKeysTest`.

**Endpoints**, under `/v1/ontologies/{id}/declinedDefinitions`:

- `POST` declines operations of one change set, named by change set id and operation ids, with an
  optional reason. The server reads the stored operations and writes one row each. A definition
  declined before keeps its first row, so declining twice changes nothing. It answers with the IRI
  and digest of each operation, so it asks the same right as reading the draft, in this order:
  edit on the change set, then edit on the ontology that owns the change set (the draft read
  right), and only then does it read the operations or write a row. The check that the change set
  belongs to the ontology in the path comes after the read right, so a caller who may not read the
  draft is refused as the read is and learns nothing from a mismatch.
- `GET` lists rows oldest first, in pages of at most 1000 with an opaque `after` cursor. It needs
  the right that reads the ontology's working-draft change sets, which is edit on the ontology
  (ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights), asked on the ontology in the
  path.
- `POST .../match` takes up to 1000 candidate operations and returns, for each in order, whether a
  row matches its type, IRI and digest, with the digest and the row. It asks the same right as
  `GET`, edit on the ontology.

**Narrowing.** `PUT /v1/ontologyChangeSets/{id}/operations` refuses a native draft with a 400 when
an operation it keeps needs a class that only a removed operation of the same draft creates. The
message names the class IRIs. The needs are the class positions preflight computes, plus the IRIs
in `requiresConceptIris`. Every kept operation is checked, not only the ones before the undo cursor,
because a redo moves the cursor forward and makes a kept operation active. The operation at index
`i` of the kept list is active together with `kept[0 .. max(i + 1, cursor))`, so each class it needs
must be created in that prefix, be a vocabulary class or a datatype, or be one the ontology already
declares. A class that a stored operation created and the prefix does not create is refused. When no
kept operation creates it, the message says that only removed operations create it. When a kept
operation creates it past the prefix, the message says that only kept operations past the undo
cursor create it, and asks to move the cursor past that operation. A class that nothing in the draft
creates is left to the check at apply, as before.

## Consequences
A tool matches its next draft against the rows and leaves out what a person declined, and brings a
changed definition back. The rows do not expire, and no endpoint removes one, so a definition can be
proposed again only by changing it. A later change can add removal if people need it.

The digest covers server defaults too: a field that gains a default in a later release changes the
digest of every definition declined before it. Revisit the canonical form before adding such a
default.

A permanent delete of an ontology removes its rows in the same transaction, after the check for
retained releases. A soft delete keeps them, and a restore serves them again.

Narrowing costs one read of the ontology's declared classes when a stored operation created a class
that a kept operation needs and its prefix lacks, and one scan of the kept operations for each
distinct prefix length, which the limit of 1000 operations bounds. The undo and redo endpoints move
the cursor by one operation and are not checked, because a narrowing that passed leaves every
cursor a redo can reach applicable.
