# The table mapping of a whole ontology version is one read that counts what the caller may not view

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyTableMappingRulesTest`, `OntologyTableMappingsIT`
- **Related:** ADR:2026-11-22-record-statements-start-from-the-identity-table (the identity table and the join a relation follows), ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records (the roles, the subject key and the row filter)

## Context

A statement about the records of one class reads that class's bindings. Code in the server that
needs to reason about a whole version of an ontology, such as which table identifies each class and
which column joins which tables, had no way to ask for it. It could repeat the per-class reads for
every class, which costs queries in proportion to the classes and lets a binding change between two
of them, so it would see a mapping that never existed. It could also read the stored rows directly,
which skips the caller's rights.

A value that omits what the caller may not view looks the same as a value for a version that has
nothing more to show. A caller that acts on the whole mapping, for example by deciding that two
classes are unrelated, would act on a gap it cannot see.

## Decision

**The mapping of a version is one read.** `OntologyTableMappings.read(access, ontologyId, version)`
returns an `OntologyTableMapping`: every class of the version that binds an existing table, each
with its tables, subject keys, row filters, data columns and relation columns. A `null` version
means the active release. A read of the release of an ontology with no active release is a 404 that says so. The draft goes
through the same gate as the statements, a 403 without the right to read the working draft.

**One call reads the binding rows between two equal reads of the binding revisions** of all the
classes at once, as a statement does, and returns a 409 after the same three attempts. A change that
lands between the reads is either seen whole or refused, never half seen. The draft reads the ids of its classes again after the second revision read, and a changed set is a retry like a changed revision, because a class bound for the first time during the read has no revision to compare.

**The number of queries does not depend on the number of classes or bindings.** One query reads
each kind, in chunks of ids when a list is longer than one IN list: the ontology and its state, the
ids of the classes (twice for the draft), the revisions twice, the binding rows, the tables, the classes, the properties,
and the class hierarchy when a relation declares a range. A read runs 42 statements on MySQL for the release and 43 for the draft, for a version with 3 classes and for one with 300 classes and 600 bindings. A retry adds the statements of one attempt.

**A part the caller may not view is counted and never named.** The answer carries `hiddenTables`,
`hiddenClasses` and `hiddenProperties`. A hidden part appears in no field and no id, name, column
path or IRI of it appears in the value, its text or its JSON. The read never fails for a hidden
part, so the caller decides what a non-zero count means for it. A caller that needs the whole
mapping refuses a value with a non-zero count.

- `hiddenTables` counts the distinct existing tables that the classes of the version bind, and the
  tables that a listed relation column joins, that the caller may not view.
- `hiddenClasses` counts the classes of the version that bind an existing table and that the caller
  may not view.
- `hiddenProperties` counts the properties of the version that a column of a viewable table binds
  and that the caller may not view, whether or not the caller may view the class that binds the table.

**What is left out silently.** A deleted table is left out and counted nowhere, as the list of the
bindings of a class leaves it out. A class with no existing bound table is left out. A column whose
property the version does not declare is listed by its path as absent from the version. A column
that the table no longer has is listed by its path apart. A row filter that no longer applies is
given as a reason, a sentence that names the table and the column and never a value.

**A relation column lists the classes that identify its target.** They are the classes the caller
may view whose identity table is the join's target table. When the relation declares a range, only
those that are in the range or are subclasses of a class in it, as that version declares them.

**This is a Java API and has no endpoint.** The first caller is code in the same server that
already holds the caller's identity, and it needs a value to reason over, not a page to render. An
endpoint would add a response schema, a page size and a cursor over a read that must be consistent
as a whole, and none of them has a user yet.

## Consequences

A caller gets a mapping it can trust to be complete when the three counts are zero, and it can tell
when it is not. The cost of a read grows with the size of the data it returns, not with the number
of classes it asks about. A binding write that races a read makes the read retry or fail with a 409
and never return a mix.

The value holds the columns of each viewable table as the catalog holds them, so a mapping of a
large version is large. A caller that needs one class reads it with the statements. If a client
outside the server ever needs the whole mapping, an endpoint can wrap `read` without changing it.
