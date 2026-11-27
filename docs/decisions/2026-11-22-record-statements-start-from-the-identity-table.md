# A statement about the records of a class starts from its identity table

- **Status:** Accepted
- **Revisions:** v1 2026-11-22 (initial) · v2 2026-11-22 (the aggregate statement gains the link count of a relation) · v3 2026-11-26 (the expand statement orders by the related key and starts after a given key)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyStatementGoldenTest`, `OntologyRecordStatementTest`, `OntologyExpandStatementTest`, `OntologyAggregateStatementTest`, `OntologyLinkCountIT`, `OntologyExpandPagingIT`, `OntologyMappingReaderTest`, `OntologyConceptSqlGeneratorTest`, `OntologyRecordStatementIT`, `OntologyStatementRefusalIT`, `OntologyStatementReleaseDeleteIT`, `OntologyStatementValueIT`, `OntologyConceptQueryIT`
- **Related:** ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records (the roles and the subject key that a statement reads), ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text (amended by this record), ADR:2026-10-21-ontology-live-data-execution-is-a-collate-extension (three of its rules are replaced here), ADR:2026-11-21-a-class-has-at-most-one-display-name-property

## Context

The server writes the `SELECT` that the table bindings of a concept describe and never runs it.
One endpoint did that, for search-around hops. It started from the first bound table that the
reader may view, so two readers could get rows of different tables for one concept, and a row had
no id that another statement could name.

A table binding now says how its rows become records
(ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records). One table of a class is its
identity table, and the subject key of that table identifies a record. A client that lists
records, opens one, follows a relation from one, or counts them needs the same record id in every
statement. It also needs to know what each result column holds without reading the SQL.

## Decision

**Four endpoints each return one statement about the records of a class.** Each takes its own
request and returns an `OntologyStatementPlan`: one `SELECT` and a column plan.

| Endpoint under `POST /v1/ontologyConcepts/{id}/statements` | Request | Result columns | Rows |
|---|---|---|---|
| `/find` | optional `matchText` | the key, the display name, then the other bound columns of the identity table | 25 |
| `/open` | `key` | the same, then the bound columns of each contributing table | 100, and one more |
| `/expand` | `key`, `relation`, `direction`, optional `after` | the key of the start record, then the key and the display name of each related record | 25, and one more |
| `/aggregate` | nothing | the number of records | 1 |
| `/aggregate` | `relation`, `direction` | the key and the display name of the records that relate to the most records, each with its count | 8 |

**A record is a row of the identity table.** Its subject key holds no null, and the row filter of
the binding keeps it. Its id is the class IRI with the key values in key order. A request names a
record by a `key`, a list with one JSON value for each key column. Two rows with one key are one
record, so the class count counts distinct keys.

**Each of the four statements starts from the identity table of its class.** A class without one is
a 409 that names the class. A reader who may not view the identity table gets a 403 that names the
class and never the table. A statement never starts from another table because of who asks, so the
id of a record does not depend on the reader. Every table a statement reads is in the database of
that identity table, and a table in another database is a 409.

**`open` joins each contributing table on the subject key.** The keys pair by position. The join
is a `LEFT JOIN` that also carries the row filter of the contributing table, so a record with no
contributing row still opens. Several contributing rows for one key give several result rows. A
contributing table that the reader may not view leaves the statement and the plan, and no response
names it. A contributing table that adds no result column is not joined either, so a table that
only links two classes never repeats the rows of `open`. A class that binds more than 32
contributing tables is a 409.

**`expand` and the relation count follow the stored join of the relation.** The class that binds
the relation stores the join, on its identity table or on a contributing table that links the two
classes. The join names the identity table of the other class. The server follows only a join with
the status `confirmed`. A join that is only `inferred` is a 409 that says the join is not
confirmed, and no join is a 409 that says so. Which join the server follows never depends on the
reader. The identity table of the other class and the link table follow the rule of the start
table: a reader who may not view one gets a 403 that names the classes and never the table. A
related record takes its key from the identity table of its class and never from the join column.
`forward` goes from a record of the class that binds the relation to the records it names, and
`inverse` goes back. A request can name `relatedClass`. Without it, the related class is the one
class in the range of the relation going forward, or in its domain going back. When the relation
names several classes on that side, or none, a request without `relatedClass` is a 400.

**Values reach the text only as typed values.** `TypedValues.key` parses a key and
`TypedValues.searchText` parses match text
(ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text). Nothing else that a client
sends reaches the text. Match text with no uppercase letter matches the display name without regard
to case. Match text with an uppercase letter is compared as the engine compares the column, because
the pattern is written once from the parsed text and never rewritten. No label, comment, or name of
an ontology term is part of a statement.

**A statement applies the row filter of each table it reads, and parses only those filters.** A
stored filter that no longer parses is a 400 only for a statement that reads its table.

**Each statement carries its own row limit.** T-SQL writes `SELECT TOP n` and every other dialect
writes `LIMIT n`. The plan gives the limit as `rowCap` and `extraRow`. `open` and `expand` ask for
one row more than `rowCap`, and that row says only that more rows exist.

**A request names the version to read.** `release` is the default and reads the active release.
`draft` reads the working draft and takes `EditAll` on the ontology. The class, its properties, the
display name flag, and the relations come from that version. A class or a relation that the active
release lacks is a 404 that names its IRI, and an ontology with no active release is a 404 that
says so. Bindings sit outside versions and are always current. The server checks `ViewBasic` on
each definition the statement reads, as that version holds it.

**The plan says what the statement is and what it was built from.** `sql` is the statement for a
person to read and `escapedSql` is the form to run through a reader of `:name` parameters. `columns`
gives each result column its index, its kind (`key`, `displayName`, `property`, or `count`), its
class IRI, and its key part or its property IRI. The plan also gives the engine family, the dialect,
the tables in join order, the version it read, and the binding revision of each class whose
bindings it read. The server reads the binding revisions, then the binding rows, then the revisions
again. A binding write commits its rows and its revision in one transaction, so two equal reads mean
that the rows belong to those revisions. After three unequal reads the request is a 409 that asks
the client to send it again.

**The table bindings of a concept pick where `POST /v1/ontologyConcepts/{id}/query` starts.** That
endpoint is older than the roles, and a binding made before them has no role. The server guesses no
role for such a binding, and a concept with one table binding keeps the answer it had.

- A concept with one table binding starts from that table, whatever the role of the binding. A
  reader who may not view the table gets the 400 of a concept with no viewable table, as before.
- A concept with several table bindings starts from its identity table. A reader who may not view
  that table gets a 403 that names the concept and never the table.
- A concept with several table bindings and no identity table is a 409 that names the concept and
  asks for its identity table. The server never picks one of several tables for a reader.

A binding whose table no longer exists does not count for this rule, whatever its role, as the
list of the bindings of a concept leaves it out.

One generator writes the statement of this endpoint and the four above. Its `sql` writes every
colon as a colon again, and it gains `escapedSql`.

**This record replaces three rules of
ADR:2026-10-21-ontology-live-data-execution-is-a-collate-extension, for a start concept that binds
several tables.**

- That record reads the first 100 table bindings of the concept and keeps the first ten tables that
  the reader may view. The statement started from one of those ten. It now starts from the identity
  table, which the server reads by its role.
- That record treats a bound table that the caller may not view as unbound. A reader who may not
  view the identity table now gets a 403.
- That record answers a concept without a viewable bound table with a 400. A concept that binds
  several tables never gets that 400. Without an identity table it is a 409 for every reader.

Its rules for a start concept that binds one table or none, for the concepts that a hop reaches,
for joins, labels, directions, batched reads, and the hop limit are unchanged.

## Consequences

A client builds a record id from the plan, and the id is the same in every statement and for every
reader. A client reads a result by column index, because two result columns can have one name.

A concept whose bindings carry no role has no identity table. Each of the four statements about
its records is a 409 until one of its table bindings takes the `identity` role. The search-around
statement still starts from its table when it binds one.

A concept that binds several tables and has no identity table got a search-around statement
before, and now gets a 409. That request works again once someone picks its identity table. A hop
still reaches such a concept, because the rules for a hop are unchanged.

Only `topRecords` and the `expand` statement order their rows (amendment v3). A page of
`find` is any 25 records, and `find` reads no second page.

A statement counts and lists joined rows. A link table that repeats one pair shows it twice in
`expand` and counts it twice. Two contributing tables that each hold several rows for one key
multiply the rows of `open`.

A key column whose data type takes no value cannot be compared with a key, so `open` and `expand`
are a 400 for that class. `find` and the class count still work.

The relation count groups over the whole join. On a large table that is expensive, and a narrower
statement is a later change that must keep the row filters and the null rule of both classes.

A read of the active release does not depend on later deletions in the working draft. The class,
the relation, the related class and the properties come from the members of the release, read by
id, so a plain delete in the draft changes no answer of the release. Only the ontology of a class is
found from its working row, deleted or not, and that ontology must still be live. A request for a
class or relation that the release lacks is a 404, or a 400 when the working row belongs to another
ontology. The caller needs `ViewBasic` on each released definition, checked on the definition with
the owners, tags and domains the catalog holds now for its id, the way a read of a release
authorizes its members. A property the caller may not view leaves the plan. The right is never
`ViewAll`. A read of the draft keeps reading live working rows, so a deleted class or relation is a
404 there and a deleted property leaves the plan.

The one class that a relation names in its range or its domain is found by IRI among the working
rows, deleted ones too, and kept when the release holds a member with that id and that IRI. A class
deleted for good and made again with the same IRI has a new id that the release lacks, and the
request is a 404 that names the IRI. A hard delete of a class also removes its bindings. A statement
on it is a 404 when no working row is left, and a 409 that the class has no identity table when the
request still names a class that the release holds. Both are right, because bindings sit outside
versions. A request for a deleted class that names an ontology which is itself deleted is a 404,
checked before the right to the class, since the ontology comes from the working row.

## Amendment v2: the aggregate statement counts the links of a relation

A client that needs one number, how many links a relation has between the records of two classes,
had only the class count and the 8 records with the most links. The request of `/aggregate`
gains `measure`, one of `topRecords`, which is the default and the answer it always gave, and
`linkCount`. A measure belongs to a relation. `linkCount` needs a relation and a direction, as
`topRecords` does, and a class count that names any measure is a 400. The plan names the measure of
an aggregate over a relation, the binding revision of both classes, and one column of the kind
`count`.

**The link count is the number of distinct links of the relation.** The statement returns one row
with one column.

- A link is a pair of a record of the class that binds the relation and an object key with no null
  part. The record passes the row filter of the binding class and has a whole key. Over a link
  table or another contributing table, the row of that table joins the record on the subject key
  and passes the table's own row filter.
- The object need not be a record. A key that no row of the object class holds still counts.
- Forward from the binding class, the count is every link. The statement starts at the identity
  table of the binding class and reads the object key from the columns that hold the join.
- Inverse from the other class, the count is the links whose object is a record of the start class.
  The statement starts at the identity table of the start class and joins the identity table of the
  binding class, through the link table when one holds the join. It applies the row filter and the
  whole-key rule of the binding class, and the row filter of the link table.
- The row filter of the object class applies only when the count starts from it.
- Two rows that give one pair count once, so a link table that repeats a pair does not count it
  twice.

**The refusals are those of the records that relate to the most.** An inferred join or none is a
409, a table the reader may not view is a 403 that names the class, and the version rules are the
ones above. The count form has no `ORDER BY` and no row limit, and the plan gives `rowCap` 1.

**A forward count and an inverse count of one relation can differ.** They differ by the links whose
object key is no record of the object class: forward counts them, and inverse never does, because
the start class is the object class. A stored profile counts a reference in the same way as the
forward count, so the agreement with the stored-profile count holds for the forward count only. A
client that wants the links of the relation as a whole asks forward from the class that binds it.

Guard: `OntologyAggregateStatementTest`, `OntologyStatementGoldenTest` and `OntologyLinkCountIT`.

## Amendment v3: the expand statement pages by the key of the related record

**The statement orders and can start after a key.** `expand` ends with `ORDER BY` the key columns
of the identity table of the related class, ascending, in key order. The request gains `after`, the
key of the last related record the client holds, in the key order of the related class, with the
shape and the typing of `key`. Without `after`, or with an empty one, the statement starts at the
first related record. With it, the statement keeps the related records whose key comes after it:

    (k1 > v1) OR (k1 = v1 AND k2 > v2) OR ...

The comparison is written out and not as a row-value comparison, because several engines have no
row-value comparison. Each value goes through the escapers of ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text,
typed by its key column. The statement still asks for 26 rows, so the 26th row says that a next page
exists, and a client reads the next page with the key of the 25th row.

**The plan says which columns hold the key.** `orderedBy` lists the indexes of the result columns
that hold the related key, in key order. Only an `expand` statement sets it, and only when its
related key takes values, as the next paragraph says. Every other statement leaves it empty,
`topRecords` too, though it orders by its count. An empty list means the statement takes no
`after`. A client sends the values of those columns in the last row it keeps as `after`.

**A related key that takes no value is not ordered.** An `expand` statement whose related key has a
column of a type the generator writes no value for, such as JSON, has no order, an empty `orderedBy`
and no `after`, as before this revision. No `after` could follow its first page, and several engines
cannot order such a type. One predicate decides both, so the order and the 400 on `after` cannot
disagree: the statement orders by the related key only when every column of that key has a type
that takes a value. A start key keeps its rule, and a column without such a type is a 400 there, as
for `open`.

**A bad `after` is a 400, as a bad `key` is.** A value of the wrong type for its column names the
column, the data type and the problem. A number of values other than the key has says how many the
key has. A request that leaves `after` out reads as an empty list, so an empty `after` cannot be a
400 and means no `after`.

**The engine compares and orders.** The statement carries no collation, so a page boundary agrees
with the order the engine gives for its own columns. Two engines can order the same text
differently, and so can two collations of one engine: MySQL's default collation puts `x`, `Y` and
`z` in that order, and a binary one puts `Y` first. Two keys that the engine's collation holds equal
compare as one key, such as `x` and `X`, or `e` and `é`, under MySQL's default collation, which
ignores case and accents. A page that ends on one of them starts after both, so the other is
skipped, as for two rows with one key. A client must not merge pages that came from two
connections, and must not pass an `after` from one engine to another.

**Two related rows with one key are a data fault.** A related key that more than one row holds, or
a link table that repeats a pair, gives the same key on two rows. A page that ends between them
starts the next page after that key, and the second row is skipped. A client folds rows by key.

**A related record whose key has a null part stays out**, as before, so no page holds it and no
`after` can name it.

**`find` has no order.** A `find` over a whole table with `ORDER BY` makes each request scan and
sort that table on a warehouse, and a first page of any 25 records is enough
to see what a class holds. `expand` is different: the rows of one record are few, they are found
through the join, and a client needs the second page of them.

Guard: `OntologyExpandStatementTest` (including a related key of three columns, and a related key
with a JSON, BLOB or ARRAY column), `OntologyStatementGoldenTest` (the forward statements with
`after` too), `OntologyExpandPagingIT` (including the three-column pages and the JSON key) and
`OntologyRecordStatementIT`.
