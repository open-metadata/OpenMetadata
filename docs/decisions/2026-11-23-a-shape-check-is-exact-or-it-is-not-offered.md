# A shape check is exact or it is not offered

- **Status:** Accepted
- **Revisions:** v1 2026-11-23 (initial) · v2 2026-11-24 (every check is a generated query, a pattern is checked on Postgres only, a datatype is held by engine family, and a shape or a property the caller may not view is not shown) · v3 2026-11-24 (a class that a `class` part names is masked when the caller may not view it, the pattern subset is what XPath reads, and a draft authorizes the rows it read) · v4 2026-11-25 (the statements do not grow with the classes a `class` part names, a filtered one included) · v5 2026-11-26 (the subclass question walks the ancestors of all the sharing classes together, and its bound leaves the sharing classes out)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyShapeCheckCompilerTest` (the rule), `OntologyPortablePatternTest` (the patterns), `OntologyShapeCheckGoldenTest` and `OntologyShapeCheckSqlTest` (the queries), `OntologyShapeCheckAnswerTest` (the answer and the masking), `OntologyShapeCheckReaderTest` (the revision a check names, what a caller may view, the pages of a release, and the classes that get no answer), `OntologyShapeCheckValueCasesTest` (a listed value as each engine writes it), `OntologyShapeCheckIT` (each query on rows that satisfy and rows that break it), `OntologyShapeCheckPatternIT` (a pattern on Postgres rows), `OntologyShapeCheckAnswerIT` (the answer for each outcome, and the version read), `OntologyShapeCheckRightsIT` (who is answered), `OntologyShapeCheckDefinitionRightsIT` (the shapes and the properties a caller may not view), `OntologyShapeCheckReadsIT` (the reads, the cost of the subclass question, and a sharing class whose second parent leads to the named class, read second and first), `OntologyConceptBindingFirstRowsIT` (the cap of the first rows is per table), `OntologyConceptBindingStoreAncestorsTest` (both halves of the bound of the walk, the classes above the starts and the axioms read, the level of more than 10,000 classes, a first level of more starts than one chunk holds and the bound across its chunks, the statements of chains that meet, and a class under two classes), `OntologyConceptBindingsIT` (a property of a class reached only through a second parent is applicable)
- **Related:** ADR:2026-11-21-ontology-shapes-hold-the-supported-shacl-constraints (the constraints that are compiled), ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records (the roles, the subject key and the row filter), ADR:2026-11-22-record-statements-start-from-the-identity-table (the record, and the statement builders that are reused), ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text (how a value reaches the text of a query)

## Context

A shape says what the records of a class must satisfy: how many values a property has, which class
or datatype a value has, and which values are allowed. A table binding says which rows of which
tables are those records. A data quality test runs on one table and counts rows.

A row is not always a record. A binding can keep only some rows of a table, two rows can share a
key, a key column can hold a null, and a value can sit in a second table. A test that counts rows
then reports a violation that no record has, or misses one that a record has. A person who reads
the result cannot tell which of the two happened, so a test of that kind is worse than no test.

A built-in column test does not read the whole table either. The test runner builds the data of
such a test from the profile sample of the table, and the server that offers the test does not
read how that sample is set.

## Decision

**The server says how each constraint of a class's shapes is checked, and creates nothing.**
`GET /v1/ontologyConcepts/{id}/shapeChecks` compiles every shape that targets the class in the
release or the draft. A constraint is answered part by part: `minCount`, `maxCount`, `class`,
`datatype`, `range` (`minInclusive` and `maxInclusive` together), `in` and `pattern`. Each part gets
one of five outcomes.

| Outcome | Meaning |
|---|---|
| `check` | A test counts the records that break the part. One check for each table that holds the property. |
| `heldByMapping` | No record can break the part, because of how the class is mapped. |
| `notMapped` | No identity table and no contributing table of the class binds the property, or the version has no such property. |
| `notEnforceable` | No exact test exists. A `reason` from a closed list says why. |
| `hidden` | The caller may not view a table that the answer rests on, or the property the constraint is about. |

**A check is exact.** Its number is the number of records that break the part, so it is 0 exactly
when every record satisfies the part. Where no such test exists the part is `notEnforceable`. The
server never offers a test that is close.

**What is checked.**

- A record of a class is a row of its identity table that the row filter of the binding keeps and
  whose subject key columns are all non-null. Rows with the same key are one record. Only records
  are checked. A row of a contributing table or a link table whose key matches no record is not
  checked.
- A data property has a value on a record in each bound column that is not null. A relation has a
  value where the columns of its confirmed join are all non-null. Whether that value is a record of
  some class is what `class` asks, so a key that matches no row still counts as a value for
  `minCount` and `maxCount`.
- Only the bindings of the class that the shape targets are read. A shape is not compiled for the
  subclasses of its target, because a statement about a class does not read their rows.
- Two values are equal when the source says so, its collation included. A source that compares
  text without regard to case counts `a` and `A` as one value, and finds `A` in a list that holds
  `a`. The check and the source agree, which is what a person who reads the table expects.

**Every check is a generated query.** A check is a `tableCustomSQLQuery` test whose statement the
server writes. The built-in column tests `columnValuesToBeNotNull`, `columnValuesToBeInSet`,
`columnValuesToBeBetween` and `columnValuesToMatchRegex` are not offered, for two reasons.

- A column test counts rows. A row that the filter drops is no record, and a column test still
  reads it. Two rows with one key are one record: when one row holds a null and the other a value,
  the record has a value and a test for nulls fails. A value in a contributing table belongs to a
  record only when its key matches one, and a column test cannot ask.
- A column test reads a sample. The test runner builds the data of a built-in test from the profile
  sample of the table (`create_data_quality_interface` in
  `ingestion/src/metadata/data_quality/runner/base_test_suite_source.py`). A sample that is set on
  the table, its schema or its database comes before the sample of the pipeline, and the partition
  and the sample query of the table apply too. The compile does not read those settings, and no
  binding revision moves when one of them changes. A column test that is exact today can therefore
  stop being exact while the shape and the mapping stay as they are.

A `tableCustomSQLQuery` test runs its statement on the session as it is written and never reads the
sample. The statement starts from the records, so it is exact on every table of the class, and it
returns 0 for an empty table.

**A table is simple for the class** when it is the identity table of the class, the binding has no
row filter, and the columns of its declared primary key are exactly the subject key. On a simple
table each row is one record and each record is one row. A simple table matters only for
`maxCount`, where it is one of the tables that the next rule covers.

**A declared key is trusted.** A declared primary or unique key whose columns all lie inside the
subject key columns of a table says that the table holds at most one row for each key. A record
then has at most one value there, so `maxCount n` is `heldByMapping` for n of at least 1. A key
with a column outside the subject key says nothing, because two rows can share the subject key and
differ there. A primary key is declared by a `PRIMARY_KEY` table constraint, or by the column
constraint `PRIMARY_KEY` when exactly one column carries it. A unique key is declared by a `UNIQUE`
table constraint or by the column constraint `UNIQUE`. The declaration in the catalog is taken at
its word on every engine, whether the database or a person declared it, and whether or not the
engine enforces it.

**The rule.** "Generated" is a check whose statement counts the records that the row names. The
table is read for a property that an identity table or a contributing table of the class binds. Two
answers come before it.

- A property that the version does not have is `notMapped`. A property that no identity table and
  no contributing table of the class binds is `notMapped` too, with two exceptions that the table
  of reasons names: `noIdentityTable` when the class binds it in a table with no role and has no
  identity table, and `boundOnInverse` when the class binds a relation in no table and another
  class binds the inverse.
- For every part but `minCount 0`, a class whose records cannot be read is `notEnforceable`:
  `noIdentityTable` when it has no identity table, `columnMissing` when the subject key is empty or
  when one of its columns or the column of the row filter is not in the identity table, and
  `valueDoesNotFitColumn` when the stored row filter no longer parses.

| Part | Answer |
|---|---|
| `minCount 0` | `heldByMapping` |
| `minCount 1`, a property whose value columns are all subject key columns of the identity table | `heldByMapping` |
| `minCount 1`, one column | generated: records with no value |
| `minCount 1`, a relation of several columns | generated: records with no value, where a value has every column of the join non-null |
| `minCount n`, n above 1 | generated: records with fewer than n distinct values |
| `maxCount n`, n at least 1, a value on a simple table, or on any table where a declared primary or unique key lies inside the subject key columns | `heldByMapping` |
| `maxCount n` otherwise, `maxCount 0` included | generated: records with more than n distinct values |
| `in`, literals | generated: records with a value outside the list |
| `range` | generated: records with a value outside the bounds |
| `pattern` | generated on the `Postgres` service type: records with a value that the pattern does not match. `notEnforceable` with `engineNotSupported` on every other service type |
| `class` | generated: records with a value that is no record of that class |
| `datatype` | `heldByMapping` when every value that the engine stores in the column's type is a value of the datatype, else `notEnforceable` with `datatypeMismatch` |

A null is no value, so it breaks none of `in`, `range`, `pattern` and `datatype`. A generated check
needs a service type that statements are written for, every table of its statement in one database,
and every column that it names still in its table. `minCount` on a contributing table and `class`
keep the records with no matching row. The `CLICKHOUSE` family gets no such statement, because an
unmatched row there holds a default value and no null.

A literal is parsed by the type of the column it is compared with, and the datatype of the literal
is not read. A range needs a column whose values have an order the server knows: a whole number, a
decimal, a date, a time or a timestamp. A list needs a column type that takes a value.

**A check counts in the source.** It runs with the strategy `COUNT`, the operator `<=` and the
threshold `0`, so the statement returns one number and the test passes exactly when the number is
0. The strategy `ROWS` would bring one row for each violation to the runner. The count statement
has no `ORDER BY` and no row limit. A second statement, `inspectionQuery`, lists the keys of the
records in violation for a person to read, and every check carries one. It has no order and no row
limit either, so a person who runs it on a large table adds a limit. Every column in both is
qualified with its table alias, every table is in one database, and no label, comment or name of an
ontology term reaches the text. A value reaches the text only as a typed value
(ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text).

**A pattern is checked on Postgres, the way XPath reads it.** SHACL reads `pattern` as the
`matches` function of XPath does with no flag. Postgres is the one engine that was run against
every construct a pattern may hold, so a pattern gets a check on the `Postgres` service type only.
Every other service type answers `engineNotSupported`, Timescale included, until an engine run
shows that it reads each construct the same way.

- The column is a text column of any table of the class. A `CHAR` column is refused, because the
  engine pads its values with spaces and nothing says whether the pattern is asked of the padding.
- The pattern starts with `^` and ends with an unescaped `$`. Between them it holds only ASCII
  letters, digits, spaces and punctuation, `.`, character classes, groups with no prefix,
  alternation inside a group, and the quantifiers `?`, `*`, `+`, `{n}`, `{n,}` and `{n,m}` with
  counts up to 255. No control character and no character outside ASCII is taken.
- An ASCII punctuation character that is not a metacharacter stands for itself, outside a character
  class and inside one. The metacharacters are `.`, `\`, `?`, `*`, `+`, `{`, `}`, `(`, `)`, `[`,
  `]`, `|`, `^` and `$`, and inside a class also `-`. So `^O'Brien$`, `^a:b$`, `^[^@ ]+@[^@ ]+$` and
  `^[A-Z]{2}-[0-9]{4}$` are taken.
- A backslash is taken only before a character of the single-character escape set of XPath (XPath
  and XQuery Functions and Operators 3.1, section 5.6.1): `n`, `r`, `t`, `\`, `|`, `.`, `?`, `*`,
  `+`, `(`, `)`, `{`, `}`, `-`, `[`, `]`, `^` and `$`. `\n`, `\r` and `\t` are a line feed, a
  carriage return and a tab, which Postgres reads the same way, in a class and outside one. Every
  other escape is an error in XPath, so the pattern is `patternNotPortable`, `\:`, `\'`, `\@`,
  `\;` and `\=` among them. The class escapes `\d`, `\s`, `\w`, `\i`, `\c`, `\p{...}` and their
  capitals are refused as well. A character class holds the same literal characters and escapes,
  and ranges of two digits or of two letters of one case, and may be negated.
- An alternation outside a group is refused, because `^a|b$` means something else on an engine that
  anchors a pattern by itself. A back reference, a look-around, a lazy or possessive quantifier, an
  anchor in the middle and a flag are refused too. A refused pattern is `patternNotPortable`.
- Postgres reads one construct of that core in another way. Its `.` matches a line feed and a
  carriage return, and the `.` of XPath matches neither. The statement therefore holds
  `[^\n\r]` in place of each `.`. Refusing every pattern with a `.` was the other choice, and it
  would leave every pattern that uses a wildcard without a check.
- The statement is `NOT (CAST(<column> AS text) COLLATE "C" ~ <pattern>)`, with the pattern as a
  typed text value. Under the collation `C` a range in a class goes by code point whatever the
  collation of the column or of the database, which is how XPath reads a range. The cast makes one
  rule for every text type: a `citext` column would fold case, an enumerated type has no match
  operator, and a nondeterministic collation refuses a regular expression.
- `$` matches at the very end only, so a value that ends with a line break does not match
  `^[0-9]+$`.

**`class` reads the confirmed join of a relation.** The class of the constraint must have its
identity table where the join arrives. The query counts the records with a value that matches no
record of that class, so it carries the row filter of that binding and its non-null key. When a
subclass of that class has its identity table on the same table and the binding of the class has a
row filter, the filter may leave out records of the subclass, and the part is `notEnforceable`. The
subclass steps are the named ones of the version that is read, so a release answers as it was
sealed.

**`datatype` is settled by the column's type on the engine that stores it.** It reads `xsd:string`,
`xsd:boolean`, `xsd:integer`, `xsd:decimal`, `xsd:double`, `xsd:float`, `xsd:date`, `xsd:time` and
`xsd:dateTime`. A part is `heldByMapping` only where every value that the engine stores in a column
of that type is a value of the datatype. The catalog gives one name to types that differ between
engines, so the table is by engine family
(ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text). A column of a service type
with no family is held for nothing.

| Datatype | Column type | Engine families | Why no stored value breaks it |
|---|---|---|---|
| `xsd:boolean` | `BOOLEAN` | all but `MYSQL` and `TSQL` | The type stores true and false only. |
| `xsd:integer` | `TINYINT`, `BYTEINT`, `SMALLINT`, `BIGINT`, `LARGEINT` | all | Every source type that gets one of these names is a whole-number type. |
| `xsd:integer` | `INT` | all but `SPARK` | The same. |
| `xsd:integer` | `DECIMAL` or `NUMERIC` with a scale of 0 | all but `POSTGRES` | A fixed-point value with no fraction digit is a whole number, and the type stores no `NaN` on these engines. |
| `xsd:decimal` | the six whole-number types | all | A whole number is a decimal. On `SPARK` a column named `INT` can be a `decimal` column, whose values are decimals too. |
| `xsd:decimal` | `DECIMAL`, `NUMERIC` | all but `POSTGRES` | A fixed-point value is a decimal, and the type stores no `NaN` and no infinity on these engines. |
| `xsd:double` | `FLOAT` | all | Every source type that gets the name is a binary floating-point type of 32 or 64 bits. Each of its values is a 64-bit value, and `xsd:double` has `NaN` and both infinities. |
| `xsd:date` | `DATE` | `BIGQUERY`, `TSQL` | The type stores calendar days from year 1 to year 9999 and nothing else. |
| `xsd:time` | `TIME` | `BIGQUERY`, `TSQL` | The type stores a time of day below 24 hours and nothing else. |
| `xsd:dateTime` | `DATETIME` | `BIGQUERY`, `TSQL` | Every source type that gets the name stores a calendar day from year 1 to year 9999 with a time of day. |
| `xsd:dateTime` | `TIMESTAMP` | `BIGQUERY` | The same. |

Every other pair is `datatypeMismatch`, and each is left out for a value that the type stores.

- `xsd:float` is held nowhere. A `FLOAT` column has 64 bits on SQL Server and on Snowflake, and a
  64-bit value need not be a 32-bit value.
- `xsd:double` is not held on `DOUBLE`, because a decimal floating-point type gets that name too.
- `xsd:string` is held nowhere. Every text type stores the control characters below U+0020, and an
  XML string holds none of them but the tab, the line feed and the carriage return.
- On the `MYSQL` family a `BOOLEAN` column can be a `TINYINT(1)`, which stores -128 to 127. The
  date types of that family store the zero date `0000-00-00`, and its `TIME` stores `25:00:00` and
  `-01:00:00`. The `TSQL` family has no type that gets the name `BOOLEAN`.
- On the `POSTGRES` family a fixed-point column stores `NaN`, and a date or a timestamp stores
  `infinity`.
- On the `SPARK` family the Databricks source reads a `decimal` column as a type that the catalog
  names `INT`.
- A `TIMESTAMP` column of the `TSQL` family is a row version.
- The date and time types of the other families are held for nothing until someone reads what
  their engines store.

**What is not enforceable, and why.**

| Reason | When |
|---|---|
| `noIdentityTable` | The class has no identity table, so it has no records. |
| `severalTables` | `minCount` above 0 or `maxCount` on a property that the class binds in several places. The count would run over all of them at once. |
| `boundOnInverse` | The class binds the relation in no table, and a class binds the inverse that the relation declares, in an identity table or a contributing table. |
| `noJoin`, `joinNotConfirmed` | The relation has no join, or one that is only inferred. Only a confirmed join is read. |
| `notARelation`, `notADataProperty` | `class` on a data property, or `datatype`, `range`, `in` or `pattern` on a relation. |
| `targetClassNotOnJoin` | The class of the constraint has no identity table where the join arrives. |
| `subclassOnJoinTable` | A subclass shares the filtered identity table of the class of the constraint. |
| `valuesAreRecords` | An `in` list names a record by IRI. |
| `valueDoesNotFitColumn` | A literal does not parse as a value of the column's type, or carries a language tag. A stored row filter that no longer parses gives the same reason. |
| `tooManyValues` | An `in` list of more than 1,000 values. |
| `columnTypeNotSupported` | The column's type has no values the part can be compared with: a range on a type with no order, a list on a type that takes no value, or a pattern on a column that is not text or is `CHAR`. |
| `datatypeNotSupported`, `datatypeMismatch` | The datatype is not one of the nine, or the engine can store a value in the column's type that the datatype does not have. |
| `patternNotPortable` | The pattern is outside the common core, or it is longer than a statement takes once it is written. |
| `columnMissing` | A bound column, a key column or a join column left the table. |
| `otherDatabase` | A table of the check is in another database than the identity table. |
| `engineNotSupported` | A statement on a service type that none is written for, a pattern on any service type but `Postgres`, or a statement on the `CLICKHOUSE` family that keeps the records with no matching row. |

A property bound in several tables is checked once for each table for `in`, `range`, `class`,
`datatype` and `pattern`. When the tables do not agree, each answer is its own part entry.

**A check has an identity that survives an edit of its bound.** It is the lowercase hex SHA-256 of
the shape id, the constraint id, the part, the class id, the table id and the column path, joined
by a separator that none of them can hold. A check also lists the class, the table and the binding
revision of every binding it read. A check belongs to the table whose binding holds the property,
the link table included.

**A check never names a stale revision.** A binding write commits its rows and its revision in one
transaction. The answer reads the revisions of the class and of every class a `class` part names,
then their binding rows, then the revisions again. When the two reads differ it starts over, and
after three attempts it answers 409. So every row that a check was compiled from belongs to the
revision the check names. A binding that does not exist has no revision to name: a subclass that
binds the filtered table later changes the answer, and a caller sees it when it asks again.

**Each kind of input is read once.** After the class and the version, one request reads the
shapes that target the class, the properties their constraints name, the classes their `class`
parts name, the binding rows, and the tables those rows name. It checks the caller's right to view
once for the shapes, once for the properties and once for the tables. The number of statements does
not grow with the number of shapes, of constraints, of tables or of named classes. An
administrator's request runs 48 `SELECT` statements from the draft and 56 from a release, and no
statement locks the rows it reads. A `class` part whose class has a row filter on its identity
binding adds one statement that reads the binding rows of every such table together, with the
first 101 rows of each table, so those requests run 49 and 57 whether the parts name 1 class or 8.
When another class has its identity binding on one of those tables, one more question asks the
version once for all the classes that have a subclass there. On a draft that question reads the
sharing classes in one statement and then walks the subclass steps above all of them together, one
statement for each level of the hierarchy and one more that finds nothing above the top. So a draft
runs 52 statements when the sharing classes are one step below the named class and 54 when they are
three, whether one class shares the table or eight, and whether the classes of the named parts are
1 or 8. A release runs 57 in every case, because it answers the question from its members, which it
reads through the cache that every sealed release shares.

`OntologyShapeCheckReadsIT` counts those numbers for 1, 40 and 80 constraints on a class of 6
tables, for 40 constraints on a class of 3 tables and of 12, and for `class` parts that name 1
class and 8 classes, with and without a row filter on the identity bindings of those classes. It
finds no locking read in any request.

A draft reads the shapes once and the properties once, and authorizes the rows it read, with no
second read of them. The check of the right to view loads the owners, the domains, the reviewers
and the certification of the rows it checks, where the repository supports them, and the compile
reads none of the other fields that the check clears. A second read would let a row that changed
between the two be compiled from one version and authorized from the other. A server setting whose
cached value has lapsed is read on top of the statements. Two questions cost further reads, and
only when a constraint asks them: the declared inverse of a relation that the class binds nowhere,
and a subclass on a filtered identity table that a `class` part arrives at.

**An answer is whole or it is refused.** A class that binds more than 100 tables, and a draft
class that more than 1,000 shapes name, get 409. The draft cap counts every live shape that names
the class, including shapes the caller may not view, so a caller who may edit learns that more than
1,000 exist. Counting only the shapes the caller may view would read every row the cap exists to
bound. An answer built from a part of them would leave a
constraint unchecked or a count short.

**What a caller may not view is left out or masked.** A shape that the caller may not view is not
in the answer, and nothing is read for it. The compile of the other shapes is the same for every
caller, and one step after it masks the rest. A constraint about a property the caller may not view
keeps its id, has no `path`, and has every part `hidden`. A constraint that a `class` part ties to
a class the caller may not view has every part `hidden` too and keeps its `path`, and nothing of
that class is in the answer: no id, binding revision, table, key column or row filter. May not
view means `VIEW_BASIC` on `ontologyConcept`, judged on the class as this version holds it.
`OntologyShapeCheckDefinitionRightsIT` guards it for a draft and a release, and
`OntologyShapeCheckAnswerTest` and `OntologyShapeCheckReaderTest` guard the masking. A constraint
whose answer rests on a
table the caller may not view has every part `hidden` too, with no check, no reason and no column.
Such a table is the identity table, a table that binds the property in whatever role, or the table
a join arrives at. A hidden constraint has one entry for each part, so it does not tell how many
tables answered. No name, id or IRI of such a shape, property or table appears anywhere in the
response. A draft asks about the working rows. A release asks about the definitions as it holds
them, so a shape whose working row was deleted after the release still answers.

## Consequences

A person is shown a test only when its result means what the shape says. Everything else comes with
a reason that names what to change: declare the key, confirm the join, pick an identity table.

Every check is one kind of test, and its result is read one way. Each check costs one statement on
the source for each run.

A declared key can be wrong where the engine does not enforce it. Several engines accept a primary
key and do not enforce it, BigQuery, Snowflake, Redshift and Databricks among them, and a person
can declare a key in the catalog on any table. Where two rows share such a key, a record can have
two values. The answer for `maxCount` is `heldByMapping` all the same, and no test is written that
would find those rows. That is the cost of taking a declaration at its word.

A pattern has a check on Postgres only. A pattern on another engine, a pattern outside the common
core, and a count over a property bound in several places have none. Each needs its own exact form
before it can be offered, and a new record when it gets one. A Postgres database whose encoding is
`SQL_ASCII` counts bytes where XPath counts characters, and the server cannot see the encoding of a
database. A pattern check there can differ on a value that holds a character outside ASCII.

A `datatype` part is `heldByMapping` on fewer columns than a reader may expect: `xsd:string` on
none, and a date on two engine families. The table gains a line when someone reads what an engine
stores in a type.

The answer is computed for each request from the shapes, the bindings and the catalog as they are.
The type of a column is the name that the last read of its table wrote, so a table that an older
source read keeps the older name until it is read again. Nothing is stored, so a check has no state
here. Creating tests from this answer is a separate step that keys on the identity of a check and
compares the binding revisions it read.

## Amendment

v2 (2026-11-24): the text above is the amended rule. Four things changed from the first version.

- Every check is a generated query. The first version offered the built-in column tests
  `columnValuesToBeNotNull`, `columnValuesToBeInSet`, `columnValuesToBeBetween` and
  `columnValuesToMatchRegex` on a simple table. The reason `tableNotSimple` left the closed list.
- A pattern is checked on the `Postgres` service type only, with `[^\n\r]` in place of each `.`.
  The first version sent a pattern to the regex test of every engine.
- A datatype is held by engine family. The first version held it by the name of the column's type
  alone, and so counted `NaN`, `infinity`, the zero date and a time above 24 hours as values of a
  datatype.
- A shape that the caller may not view is left out, and a constraint about a property that the
  caller may not view is hidden. The first version showed both to every caller who could read the
  class. The two checks add 10 statements to a draft and 8 to a release.

v3 (2026-11-24): three things changed.

- A `class` part whose class the caller may not view is masked. Each of its parts is `hidden`, the
  `path` stays, and no id, binding revision, table, key column or row filter of that class is in
  the answer.
- The portable pattern subset takes what XPath reads (XPath Functions 3.1, section 5.6.1). A
  backslash is taken only before one of `n r t \ | . ? * + ( ) { } - [ ] ^ $`, inside a class and
  outside one. Any other escape, the multi-character escapes `\d \s \w \i \c \p` and their
  capitals, and a backslash before a character outside ASCII are `patternNotPortable`. ASCII
  punctuation that is no metacharacter stands for itself, so `^a_b$`, `^O'Brien$` and `^a:b$` are
  taken and `^a\:b$` is refused. Postgres 15 reads each of these as XPath does.
- A draft authorizes the shape, property and class rows it read and reads none of them again. The
  statements are 48 from a draft and 56 from a release, where they were 46 and 52.

v4 (2026-11-25): the statements of a request do not grow with the number of classes that `class`
parts name. The first read of the filtered identity tables ran one statement for each such class,
and another for each class that shared the table. It now reads the binding rows of all those tables
in one statement and asks the version once for every class that may have a subclass there. A
request with filtered identity bindings runs 49 statements from a draft and 57 from a release,
for 1 named class and for 8.

v5 (2026-11-26): the subclass question walks the ancestors of every sharing class together. The
first form of it walked each sharing class on its own, which cost one statement for each level of
each class, so 8 sharing classes three steps deep cost 82 statements. A draft now reads the sharing
classes once and runs one statement for each level of the hierarchy over the whole frontier, and it
decides each named class in memory, as a release does. It never reads every subclass axiom of the
ontology to answer, because that would read the whole hierarchy for each answer. The same walk gives
a class its ancestors for binding inheritance. The reads test asserts 52 and 54 statements from a
draft for 1 and for 8 sharing classes at depths 1 and 3, 57 from a release, and 52 for 8 named
classes with one sharing class each. `OntologyConceptBindingFirstRowsIT` guards that the cap of 101
rows counts the rows of one table and not of all the tables a call reads, and
`OntologyShapeCheckAnswerIT` guards it on a draft and a release where one table is crowded and
another holds one subclass.

The walk is bound once for all the sharing classes together, at 10,000. It counts the classes it
finds above the sharing classes and the axioms it reads, whichever is larger. It does not count the
sharing classes themselves, so the bound does not shrink with the number of them. The first level
reads its starts in chunks of one IN list, so that Postgres, which refuses more than 65,535
parameters in a statement, and MySQL answer the same draft the same way, and the bound counts the
chunks together. A level of more than 10,000 classes is refused at once, before the next statement.
Binding inheritance counts as it did: the class and the classes above it, 10,000 at most, and it
also refuses more than 10,000 axioms read. A draft whose sharing classes have more than 10,000
classes or axioms above them together answers 400, where its release answers, because a release
holds no such bound. The reads test asserts 53 statements from a draft where a sharing class
reaches the named class both directly and through a longer chain, because the class that both
chains reach is asked for once, and where it reaches the named class only through its second
parent, read second and read first, and 50 where the only class on the table is one of another
ontology, which is no candidate and leaves nothing to walk.
