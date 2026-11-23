# An ontology change set can carry table bindings and shapes

- **Status:** Accepted
- **Revisions:** v1 2026-11-22 (initial); v2 2026-11-22 (every path that returns operations asks for the draft read right, and a save is refused when the writer's sight changed since its read)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyBindingAndShapeOperationTest`, `OntologyDraftPreflightTest`, `OntologyBindingChangeExecutorTest`, `OntologyChangeApplicationServiceTest`, `OntologyChangeEvidenceViewTest`, `OntologyChangeSetBindingIT`, `OntologyChangeSetEvidenceIT`, `OntologyChangeSetEvidenceMcpIT`, `OntologyChangeSetDraftReadIT`, `OntologyChangeSetDraftReadMcpIT`, `OntologyChangeSetSaveSightIT`, `RdfOntologyChangeSetViewIT`, `RdfExcludedEntitiesTest`, `PatchEntityToolTest`
- **Related:** ADR:2026-10-19-native-concept-bindings-remain-operational-metadata (amended by this
  record), ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records,
  ADR:2026-11-21-ontology-shapes-hold-the-supported-shacl-constraints,
  ADR:2026-10-26-masked-fields-stay-out-of-change-events-and-version-history,
  ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights

## Context

A change set carries classes, properties and axioms, and a person reviews and applies it as one
draft. A table binding and a shape were each written through their own API, one request at a time
and outside any draft. A draft that proposed a class could therefore not show, beside it, the table
that holds its records or the constraints those records should meet. Whoever applied the draft
wrote those afterwards, and a refusal then left the class in place without them.

A reviewer also could not see what a proposed operation rests on. Whatever names the tables behind
a proposal must not name a table to a reader who may not view it.

## Decision

**Two operation types, `UPSERT_BINDING` and `UPSERT_SHAPE`.** Neither has a delete type.

- `UPSERT_BINDING` carries `binding`, which is
  `{classIri, tableId, role, subjectKey, rowFilter, columns: [{propertyIri, columnPath, join}]}`.
  It names its class and each property by IRI, so it can name a definition that the same change
  set creates, and it names its table by id. `role`, `subjectKey`, `rowFilter` and the columns mean
  what they mean on a stored binding
  (ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records). Applying it adds or replaces
  that one table's binding of the class and keeps the other bindings of the class. A change set
  writes each pair of class and table once.
- A `join` in a binding operation is `{targetAssetId, on}` and has no status. The server stores it
  as `inferred`, also when it replaces a join that a person had confirmed. Only the bindings API
  stores `confirmed`.
- `UPSERT_SHAPE` carries `shape`, a shape as the shape API stores it, and may carry `basis`, which
  is `declared` or `observed`.
- A binding operation needs its class and a shape operation needs its target class.
  `requiresConceptIris` orders both after the class operations they need, as it orders a property.

**Any operation may carry evidence.** `evidence` is a list of at most 20 entries. Each entry is
`{tableId, columns, kind}`: one table, optionally up to 32 column paths of it, and a `kind` out of
`declaredKey`, `storedJoinCount`, `testCase`, `lineage`, `profile`, `name`, `sampleData` and
`measured`. Evidence is what the author says the operation rests on. The server never acts on it
and checks only that its author may view the table.

**Evidence passes through the view of the caller in both directions.** Every response that carries
operations leaves out each entry whose table its caller lacks `ViewBasic` on, and sets
`withheldEvidenceCount` on every operation that stores evidence. A deleted table is withheld from
every caller. The stored operation keeps every entry. "Every response" means every endpoint of the
change set resource, the versions it serves and the MCP tool that reads an entity.

The paths that return the operations of a change set and the way each is covered:

- The change set resource, its versions and its history: evidence masked per reader, and the draft
  read right, which is `EditAll` on the ontology the change set targets or on each glossary it
  targets.
- The audit log, read for one change set: the same draft read right, asked after `ViewBasic`. A
  change set that is deleted is still checked, and one that cannot be loaded leaves only the
  audit-log permission. A request that names the change set type and a service name is checked the
  same way, because the events of a change set carry its own name as their service name. The
  export of the audit log needs the audit-log permission.
- The MCP tool that reads an entity, in each call shape: the same draft read right, then the
  evidence masked per reader.
- The RDF view and the knowledge graph: a change set is not in them. It is excluded from the
  projection and from its relationship edges, and the RDF endpoint for one entity refuses the type.
  A graph built before this record holds change sets until its next full rebuild.
- Change events, recorded changes and stored versions: they hold the operations without evidence,
  and a version is masked when it is read.

No other endpoint returns the operations of a change set. Entity versions, feed and activity,
lineage, search and the generic entity readers carry no operations of a change set, and an event
subscription receives the stored change event, which holds no evidence.

The MCP tool that patches an entity refuses a change set. A JSON Patch can copy a stored entry into
a member that every reader is shown, and the change set resource itself offers no patch.

A save through the change set resource stores the entries its writer sends about tables the writer
may view, and keeps the stored entries the writer was not shown, each in its place. It stores no
entry about a table the writer may not view. Storing one would repeat a withheld entry, and merging
the repeat would tell the writer what is withheld.

A client sends back the `withheldEvidenceCount` that it read on each operation. When it is present
and differs from the number the stored operation withholds from that writer now, the save is a 412
that names the operation and tells the writer to read the change set again. Without this, a writer
who read an operation while a table was hidden from it, and saved after the table became visible,
would send an operation that omits an entry it could now see, and the save would remove that entry.
An operation that sends no count is not checked. One case is not caught: a table becomes visible to
the writer while another becomes hidden, so the two counts agree. The save then stores the entries
the writer sent about tables it can view and keeps those it cannot, and the entry that became
visible stays in the draft as the stored operation holds it.

`evidence` and `withheldEvidenceCount` are masked fields
(ADR:2026-10-26-masked-fields-stay-out-of-change-events-and-version-history), so no stored change
event holds them, and the recorded change of `operations` holds the operations without their
evidence. A save that changes evidence alone is stored without a new version.

**A save checks what an operation names, and an apply checks what its caller may do.**

- Creating a change set and replacing its operations check, with nobody's rights, that every IRI
  is absolute, that the class of a binding and each property it names is declared in the ontology
  or created by an earlier operation, that the target class of a shape is declared, created by an
  earlier operation or a class of a standard vocabulary, that the table, each join target and every
  column a binding names exist, and that the binding passes the binding rules that read only its
  own fields. A failure is a 400 that names the operation.
- Applying runs every check of a binding write again as the caller who applies: `EditAll` on the
  class, `ViewBasic` on the table, `ViewSampleData` for a row filter the write sets or changes, the
  right to view a join target, the mapping source of the ontology, and the data type of a row
  filter value. The rights of whoever built the change set play no part. A refusal answers with the
  status of the check that failed, rolls back every write of the change set and leaves the change
  set in the state it was in.
- A background job that applies a change set has no caller, so it refuses a binding operation.

**A binding operation says which binding revision it was built against.** `baseVersion` holds the
binding revision of the class that the author read. It is absent when the table was not bound to
the class. Under the ontology lock, an apply refuses with a 412 an operation that carries no
revision while the table is bound, and an operation whose revision is not the one the class had
before this apply wrote its first binding. The message names the class, the table and the
operation, so a client can rebuild that one operation. Every operation of a change set is judged
against the revision before the apply, so two of them can change two tables of one class that the
author read together. An operation that repeats the stored binding writes nothing and is not
judged.

A binding operation writes through the step that checks and saves every binding row, inside the
transaction of the apply, which already holds the ontology lock. It takes no other lock.

## Consequences

A draft can propose a class, its properties, the table that holds it and the shapes it should meet,
and a reviewer applies or discards all of it at once. Discarding writes nothing.

A binding write changes no definition, so it does not move the working revision of the ontology,
and a change set stays applicable while others edit bindings. `baseVersion` alone guards its
binding operations. That revision counts every binding of the class, so a change to another table
of the same class also makes an operation stale. The cost is a rebuild that the author did not
need. A revision for each table would remove that cost and needs a migration.

The save checks read the catalog with nobody's rights. An author who knows the id of a table can
therefore learn from a refusal whether the table and a named column exist. The alternative is a
draft that only someone who may view every table it names can save. That rule would tie a review
to the rights of the author.

The fields of a binding operation are part of the operation, and every reader who holds the draft
read right sees them, the table id, the key columns and the row filter among them. They are not
masked, for this reason: the same draft declares the classes and properties that were made from
those tables, so it already says what the columns are, and the bindings API hides a stored binding
and not a proposal. The table id is opaque. Applying still checks the rights of whoever applies.
Every path that returns them asks for the draft read right
(ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights), so a user who may only view
change sets learns none of it.

An author cites only tables it may view. A service that drafts with wider rights than the person it
drafts for therefore saves the draft itself, and that person then reads it through their own view.

A person's confirmation of a join is lost when a later operation writes that join again. Revisit
the rule when operations rewrite bindings that people maintain by hand. An operation could then
keep the status of a join it does not change.

A binding or a shape is still removed through its own API. Add delete operation types when a draft
has to retire one.
