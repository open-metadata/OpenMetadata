# A table binding says how its rows become records

- **Status:** Accepted
- **Revisions:** v1 2026-11-21 (initial) · v2 2026-11-22 (a row filter value is parsed as the data type of its column)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyBindingRulesTest`, `OntologyMappingHealthRulesTest`, `OntologyConceptBindingDaoTest`, `OntologyReleaseManifestTest#theMappingSourceOfAnOntologyIsNotCapturedDefinitionContent`, `IndependentOntologyTableBindingIT`, `IndependentOntologyMappingSourceIT`, `IndependentOntologyMappingHealthIT`
- **Related:** ADR:2026-10-19-native-concept-bindings-remain-operational-metadata (amended by this
  record), ADR:2026-10-14-ontology-releases-seal-canonical-sql-members

## Context

A binding links a class to a catalog asset, and a column binding links a property to a column
(ADR:2026-10-19-native-concept-bindings-remain-operational-metadata). That tells a reader which
tables hold data about a class. It does not tell a reader how one row of such a table becomes one
record of the class. The binding did not say which columns identify a record, which of several
bound tables decides that a record exists, which rows belong to the class, or which table a
foreign-key column points at. Every consumer of a binding had to guess, and two consumers could
guess differently.

A class can also be bound to tables in several databases. One SQL statement cannot be relied on to
join tables across databases, so such a class has no single query that reads its records.

## Decision

**An ontology may name one database as its mapping source.** `mappingSource` on the ontology is a
reference to one `database` entity. The server stores it as a `MAPPED_TO` relationship from the
ontology to the database, not in the ontology JSON, and returns it when a request asks for
`fields=mappingSource`. Setting, changing or clearing it requires `EditAll` on the ontology. A PUT
that names no mapping source keeps the stored one. A PATCH removes it. Setting it never reads,
changes or rejects the bindings that already exist, and a deleted database cannot become one.

**A table binding may carry a role, a subject key and a row filter.** All three are absent on a
binding nobody has assigned, which includes every binding written before they existed. The server
never fills in a default.

- `role` is `identity` or `contributing`. The identity table decides which records of the class
  exist. A contributing table adds columns to those records. A class has at most one identity table.
- `subjectKey` is an ordered list of 1 to 16 column paths. A role and a subject key are set
  together, and each key column must exist in the bound table when the key is set or changed.
- `rowFilter` is `{column, operator, value}`. `operator` is one of `equals`, `notEquals`,
  `lessThan`, `lessThanOrEquals`, `greaterThan`, `greaterThanOrEquals`, `in`, `isNull` and
  `isNotNull`. A comparison takes a string of at most 1024 characters, a number or a boolean. `in`
  takes a list of 1 to 100 of them. `isNull` and `isNotNull` take no value. The server stores the
  value as given. It does not compare the value with the column's data type and renders no SQL
  from it.

Only a table binding takes these fields. The native 2.2.0 migration adds three nullable columns to
`ontology_concept_binding` (`bindingRole`, `subjectKey` and `rowFilter`) and backfills nothing.
Each statement adds the columns only where they are missing, so running it again changes nothing.

**A column bound to an OBJECT property carries a join.** `join` is
`{targetAssetId, status, on: [{child, parent}]}` with 1 to 16 pairs. Each `child` is a column of
the bound table and each `parent` is a column of the target table. `status` is `inferred` or
`confirmed`. The target is a table that the writer may view and that sits in the database of the
bound table. A column bound to a DATA property takes no join.

**One step checks every binding write.** The step that saves a binding row runs under the ontology
lock and applies these rules, so no write path can skip them.

- A write that sets or changes a row filter requires `ViewSampleData` on the table, on top of
  `EditAll` on the class and `ViewBasic` on the table. A filter is a question about the rows of a
  table, so it takes the right that reads those rows. Removing a filter requires no extra right,
  because deleting the binding and writing it again without one already reaches that state.
- Once the ontology names a mapping source, a table binding that a write adds or changes must sit
  in that database. A change of the mapping source takes the same lock.
- A write that repeats the stored row stays a no-op and is checked against no rule. A binding
  written before a rule existed therefore stays as it is until someone changes it, and it can
  always be deleted.

**`GET /v1/ontologies/{id}/mappingHealth` lists what an editor still has to fix.** It requires view
access to the ontology and reads catalog metadata only. It never queries a bound table. It pages
the ontology's table bindings in class, then table id order, with a `limit` of at most 100 (default
50) and an opaque `after` cursor. It names only the classes, tables and properties that the caller
may view. The entry types are `noIdentityTable`, `unassignedBinding`, `relationColumnWithoutJoin`,
`joinNotConfirmed`, `keyLengthMismatch`, `keyTypeMismatch`, `joinTypeMismatch`,
`outsideMappingSource` and `multipleDatabases`.

Two columns hold the same kind of data when their data types are equal or both belong to one of
four groups: numbers, character strings, timestamps, and binary strings. The key and join type
entries report a pair that fails this test.

## Consequences

Existing bindings read back unchanged and appear in mapping health as unassigned. An ontology whose
bindings span databases is reported and never migrated. An editor chooses a mapping source and
rebinds or deletes the bindings outside it.

A key that differs from the identity table's key in length or type is a mapping health entry, not a
rejected write. The answer depends on another binding of the class, and an editor may write the two
in either order.

The bindings PUT still replaces one whole asset association. A client that does not send `role`,
`subjectKey` or `rowFilter` clears them, and a client that adds an OBJECT property column without a
join gets a 400.

The mapping source and the three binding fields stay out of release content. A release digest also
binds the version of every member, the ontology among them. A change of the mapping source therefore
writes its relationship row and records no field change. The ontology keeps its version and its
working revision, the release digest stays the same, and the change leaves no entry in the version
history and no change event.

The mapping health cursor remembers one table for each of the first 8 databases it finds. An
ontology bound across more than 8 databases gets `multipleDatabases` again on later pages.

Revisit the single mapping source if a class must be read across databases. The rule would then
name a set of databases, and every consumer of a join would have to handle a join that crosses
them.

## Amendment 2026-11-22. A row filter value is parsed as the data type of its column

A write that sets or changes a row filter now parses each value as the data type of the filter
column (ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text). A value that does not
parse is a 400 that names the column, the data type, and what the data type expects. The write
answers it before it checks `ViewSampleData`. A column whose data type has no written form takes
`isNull` and `isNotNull` only. A string value holds no control character.

The server still stores the value as given. The Decision says that the server renders no SQL from a
row filter. That no longer holds: the generated statement of a class applies the row filter of
every table it reads, and it parses the stored value again when it does.
