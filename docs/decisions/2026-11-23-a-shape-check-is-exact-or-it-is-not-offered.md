# A shape check is exact or it is not offered

- **Status:** Accepted
- **Revisions:** v1 2026-11-23 (initial)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyShapeCheckCompilerTest` (the rule), `OntologyPortablePatternTest` (the patterns), `OntologyShapeCheckGoldenTest` and `OntologyShapeCheckSqlTest` (the queries), `OntologyShapeCheckAnswerTest` (the answer and the masking), `OntologyShapeCheckReaderTest` (the revision a check names, and the classes that get no answer), `OntologyShapeCheckValueCasesTest` (a listed value as each engine writes it), `OntologyShapeCheckIT` (each query on rows that satisfy and rows that break it), `OntologyShapeCheckAnswerIT` (the answer for each outcome, and the version read), `OntologyShapeCheckRightsIT` (who is answered), `OntologyShapeCheckReadsIT` (the reads)
- **Related:** ADR:2026-11-21-ontology-shapes-hold-the-supported-shacl-constraints (the constraints that are compiled), ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records (the roles, the subject key and the row filter), ADR:2026-11-22-record-statements-start-from-the-identity-table (the record, and the statement builders that are reused), ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text (how a value reaches the text of a query)

## Context

A shape says what the records of a class must satisfy: how many values a property has, which class
or datatype a value has, and which values are allowed. A table binding says which rows of which
tables are those records. A data quality test runs on one table and counts rows.

A row is not always a record. A binding can keep only some rows of a table, two rows can share a
key, a key column can hold a null, and a value can sit in a second table. A test that counts rows
then reports a violation that no record has, or misses one that a record has. A person who reads
the result cannot tell which of the two happened, so a test of that kind is worse than no test.

## Decision

**The server says how each constraint of a class's shapes is checked, and creates nothing.**
`GET /v1/ontologyConcepts/{id}/shapeChecks` compiles every shape that targets the class in the
release or the draft. A constraint is answered part by part: `minCount`, `maxCount`, `class`,
`datatype`, `range` (`minInclusive` and `maxInclusive` together), `in` and `pattern`. Each part gets
one of five outcomes.

| Outcome | Meaning |
|---|---|
| `check` | A test finds a violation exactly when a record breaks the part. One check for each table. |
| `heldByMapping` | No record can break the part, because of how the class is mapped. |
| `notMapped` | The class binds the property in no column, or the version has no such property. |
| `notEnforceable` | No exact test exists. A `reason` from a closed list says why. |
| `hidden` | The caller may not view a table that the answer rests on. |

**A check is exact.** Its number is 0 exactly when every record satisfies the part. Where no such
test exists the part is `notEnforceable`. The server never offers a test that is close.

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

**A table is simple for the class** when it is the identity table of the class, the binding has no
row filter, and the columns of its declared primary key are exactly the subject key. On a simple
table each row is one record and each record is one row. A primary key is declared by a
`PRIMARY_KEY` table constraint, or by the column constraint `PRIMARY_KEY` when exactly one column
carries it. The declaration in the catalog is taken at its word.

**The rule.** "Generated" is a `tableCustomSQLQuery` test whose query the server writes.

| Part | On a simple table | Anywhere else |
|---|---|---|
| `minCount 0` | `heldByMapping` | `heldByMapping` |
| `minCount 1`, a property bound to a subject key column of the identity table | `heldByMapping` | `heldByMapping` |
| `minCount 1`, one column | `columnValuesToBeNotNull` | generated: records with no value |
| `minCount 1`, a relation of several columns | generated | generated |
| `minCount n`, n above 1 | generated | generated: records with fewer than n distinct values |
| `maxCount n`, n at least 1, a value on a simple table, or on a table where a declared primary or unique key lies inside the subject key columns | `heldByMapping` | `heldByMapping` |
| `maxCount n` otherwise, `maxCount 0` included | generated | generated: records with more than n distinct values |
| `in`, literals | `columnValuesToBeInSet` with `matchEnum` `true`, for a text or whole-number column with the column constraint `NOT_NULL` or `PRIMARY_KEY` | generated: values outside the list |
| `range` | `columnValuesToBeBetween`, for a numeric column and bounds that a double holds exactly | generated: values outside the bounds |
| `pattern` | `columnValuesToMatchRegex`, for a portable pattern | `notEnforceable` |
| `class` | generated: values with no record of that class | the same |
| `datatype` | `heldByMapping` when every value of the column's type is a value of the datatype, else `notEnforceable` | the same |

**A column test needs a simple table, because it counts rows.** A row that the filter drops is no
record, and a column test still reads it. Two rows with one key are one record: when one holds a
null and the other a value, the record has a value and `columnValuesToBeNotNull` fails. A value in
a contributing table belongs to a record only when its key matches one, and a column test cannot
ask. A generated query starts from the records, so it is exact on every table.

**`columnValuesToBeInSet` runs with `matchEnum`.** Without it the test passes as soon as one listed
value occurs in the column, whatever the other rows hold. With it the test counts the rows whose
value is not listed. It counts a null as not listed, and a null is no value, so the column must be
declared `NOT_NULL` or `PRIMARY_KEY`. The test reads a list of text or of whole numbers, so other
column types get the generated query.

**`columnValuesToBeBetween` reads its bounds as doubles.** A bound that no double holds exactly
would move, so such a range gets the generated query. So does a range on a date, a time or a
timestamp column. A range on a column whose values have no order the server knows is
`notEnforceable`.

**A generated test counts in the source.** It runs with the strategy `COUNT`, the operator `<=` and
the threshold `0`, so the query returns one number and the test passes exactly when the number is
0. The strategy `ROWS` would bring one row for each violation to the runner. The count query has no
`ORDER BY` and no row limit. A second query, `inspectionQuery`, lists the keys of the records in
violation for a person to read. It has no order and no row limit either, so a person who runs it on
a large table adds a limit. Every column in both is qualified with its table alias, every table is
in one database, and no label, comment or name of an ontology term reaches the text. A value
reaches the text only as a typed value
(ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text).

**A pattern is checked only when every engine reads it alike.** The regex test is the only way to
check a pattern, so the column is a text column of a simple table. The pattern starts with `^` and
ends with an unescaped `$`. Between them it holds only letters, digits and spaces, escaped
punctuation, `.`, character classes of plain characters and ranges, negated or not, groups with no
prefix, alternation inside a group, and the quantifiers `?`, `*`, `+`, `{n}`, `{n,}` and `{n,m}`.
An alternation outside a group is refused, because `^a|b$` means something else on an engine that
anchors a pattern by itself. A back reference, a look-around, a lazy or possessive quantifier, a
class such as `\d`, an anchor in the middle and a flag are refused. On the `MYSQL` family a pattern
with a letter is refused too, because a match there ignores case under most collations. The `TSQL`
family has no such operator. A refused pattern is `notEnforceable`.

**`class` reads the confirmed join of a relation.** The class of the constraint must have its
identity table where the join arrives. The query counts the values that match no record of that
class, so it carries the row filter of that binding and its non-null key. When a subclass of that
class has its identity table on the same table and the binding of the class has a row filter, the
filter may leave out records of the subclass, and the part is `notEnforceable`. The subclass steps
are the named ones of the version that is read, so a release answers as it was sealed.

**`datatype` is settled by the column's type.** It supports `xsd:string`, `xsd:boolean`,
`xsd:integer`, `xsd:decimal`, `xsd:double`, `xsd:float`, `xsd:date`, `xsd:time` and
`xsd:dateTime`. A fixed-point column with a scale of 0 holds integers, and a whole-number column
holds decimals. When every value of the column's type is a value of the datatype the part is
`heldByMapping`. Otherwise no query can tell, and the part is `notEnforceable`.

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
| `columnTypeNotSupported` | The column's type has no values the part can be compared with. |
| `datatypeNotSupported`, `datatypeMismatch` | The datatype is not one of the nine, or the column's type can hold a value that the datatype does not have. |
| `patternNotPortable`, `tableNotSimple` | The pattern is outside the common core, or its column is not on a simple table. |
| `columnMissing` | A bound column, a key column or a join column left the table. |
| `otherDatabase` | A table of the check is in another database than the identity table. |
| `engineNotSupported` | A generated query on a service type that no statement is written for, a pattern on the `TSQL` family, or a query on the `CLICKHOUSE` family that keeps the records with no matching row, because an unmatched row there holds a default value and no null. |

A literal is parsed by the type of the column it is compared with, and the datatype of the literal
is not read. A property bound in several tables is checked once for each table for `in`, `range`,
`class`, `datatype` and `pattern`. When the tables do not agree, each answer is its own part entry.
A column test needs no statement, so it is offered on a service type that no statement is written
for.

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

**Each kind of input is read once.** After the class and the version, one request reads the shapes
that target the class, the properties their constraints name, the classes their `class` parts
name, the binding rows, and the tables those rows name. The number of statements does not grow
with the number of shapes or of constraints. For a class with 5 shapes, 40 constraints and 6
tables, an administrator's request runs 36 `SELECT` statements from the draft and 44 from a
release, as many as for one shape with one constraint. Of these, 23 read the tables with what the
check of the right to view them needs. A server setting whose cached value has lapsed is read on
top of them. Two questions cost further reads, and only when a constraint asks them: the declared
inverse of a relation that the class binds nowhere, and a subclass on a filtered identity table
that a `class` part arrives at.

**An answer is whole or it is refused.** A class that binds more than 100 tables, and a draft
class that more than 1,000 shapes name, get 409. An answer built from a part of them would leave a
constraint unchecked or a count short.

**What a caller may not view is masked after the compile.** The compile is the same for every
caller. A constraint whose answer rests on a table the caller may not view, which is the identity
table, a table that binds the property in whatever role, or the table a join arrives at, has every
part `hidden`, with no check, no reason and no column. A hidden constraint has one entry for each
part, so it does not tell how many tables answered. No table name appears anywhere else in the
response.

## Consequences

A person is shown a test only when its result means what the shape says. Everything else comes with
a reason that names what to change: declare the key, confirm the join, pick an identity table.

A catalog whose declared primary key is wrong gives a column test that is not exact, because the
declaration is taken at its word. A generated query does not depend on it.

A pattern outside the common core, a pattern on a table that is not simple, and a count over a
property bound in several places have no check. Each needs its own exact form before it can be
offered, and a new record when it gets one.

The answer is computed for each request from the shapes and the bindings as they are. Nothing is
stored, so a check has no state here. Creating tests from this answer is a separate step that keys
on the identity of a check and compares the binding revisions it read.
