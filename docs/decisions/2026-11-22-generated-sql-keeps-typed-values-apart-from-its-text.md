# Generated SQL keeps typed values apart from its text

- **Status:** Accepted
- **Revisions:** v1 2026-11-22 (initial) · v2 2026-11-22 (finished text comes in a form to read and a form to run) · v3 2026-11-24 (statement text takes the tilde) · v4 2026-11-24 (how a pattern is written into the statement)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologySqlValueCasesTest`, `SqlEngineFamilyTest`, `TypedValuesTest`, `TypedStatementTest`, `OntologyConceptSqlGeneratorTest`, `OntologySqlLiteralIT`, `OntologyRowFilterValueIT`, `OntologyConceptQueryIT`
- **Related:** ADR:2026-10-21-ontology-live-data-execution-is-a-collate-extension (two of its rules
  are replaced here), ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records (amended by
  this record)

## Context

The server writes the `SELECT` that the table bindings of a concept describe
(ADR:2026-10-21-ontology-live-data-execution-is-a-collate-extension). That statement held names
only. A table binding can carry a row filter
(ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records), so a statement now compares a
column with a value that a person typed. A statement can also compare a column with a record key or
with search text.

A value concatenated into SQL text is how SQL injection happens. One escaping rule cannot prevent
it here, for three reasons.

- Engines read a string differently. MySQL, BigQuery, and Snowflake read a backslash as an escape.
  Trino and SQL Server read it as a backslash. Postgres reads it either way, depending on a server
  setting. Spark and BigQuery do not read two quotes as one quote.
- The six dialects of the response are too coarse. Postgres, Redshift, and Trino share `ansi` and
  need three string rules. ClickHouse shares `mysql` and reads a backslash inside a backtick name.
- A consumer can pass the finished text to a library that reads `:name` as a bind parameter. A
  colon in a value or in a name would then start a parameter.

A value of the wrong type is a separate problem. `1 OR 1=1` is not a number, and no escaping rule
should decide what an integer column does with it.

## Decision

**A value reaches generated SQL only as a `TypedValue`.** `TypedValues` is the only code that makes
one. It parses a value as the data type of its column. A value that does not parse is a 400 that
names the column, the data type, and what the data type expects. A `TypedValue` holds the data type
of the column, the parsed value, and the text that the value arrived as. SQL is written from the
parsed value only.

| Data types | A value is | Written as |
|---|---|---|
| `TINYINT`, `BYTEINT`, `SMALLINT`, `INT`, `BIGINT`, `LARGEINT` | ASCII digits with a leading minus sign when negative, no leading zeros, inside the range of the type | the digits |
| `DECIMAL`, `NUMERIC`, `NUMBER`, `FLOAT`, `DOUBLE` | the same with at most one decimal point and no exponent | the digits |
| `VARCHAR`, `CHAR`, `STRING`, `TEXT`, `MEDIUMTEXT`, `ENUM` | a string or a number | a string of the engine family |
| `BOOLEAN`, `BIT` | JSON `true` or `false` | `TRUE` or `FALSE` |
| `DATE` | `YYYY-MM-DD`, a real calendar day | `DATE '…'` |
| `TIME` | `hh:mm:ss` with at most six fraction digits | `TIME '…'` |
| `TIMESTAMP`, `TIMESTAMPZ`, `DATETIME` | a date, then `T` or a space, then a time, with no offset | `TIMESTAMP '…'`, the date and the time separated by a space |
| `UUID` | 32 hexadecimal digits in groups of 8, 4, 4, 4, and 12 | a string in lowercase |

A column of any other data type takes no value. The request is a 400, "SQL generation does not
support column type <type> of column <name>". A value takes at most 1,024 characters, whether it
arrives as a string or as a number. A list takes at most 100 values, and search text at most 256
characters. No value holds an ISO control character.

**A statement is a `TypedStatement`.** It is an ordered list of parts of four kinds: text that the
code wrote, names that the catalog holds, typed values, and text to search for. Statement text
takes only letters, digits, spaces, line breaks, and `_ , . ( ) * = < >`. It can therefore open no
string, quoted name, parameter, or comment, and no code path can put a value into it.

**An `SqlEngineFamily` writes the statement, and it is the one place where a value becomes text.**
`inline` returns finished text. `bind` returns a `BoundStatement`: the text with `:p0`, `:p1`, and
so on where the values go, and the values in that order. A family is the set of engines that read a
name, a string, and a `LIKE` pattern the same way. Every service type keeps its dialect, and a
service type that no family lists is still a 400.

| Family | Service types | Dialect | Name | String | `LIKE` pattern |
|---|---|---|---|---|---|
| `postgres` | Postgres, Timescale | `ansi` | `"…"` with a `"` doubled, when the name is not lowercase `[a-z_][a-z0-9_]*` or is a reserved word | `'…'` with the quote doubled. `E'…'` with the backslash doubled too when the text holds a backslash | `!` before `!`, `%`, and `_`, then `ESCAPE '!'` |
| `redshift` | Redshift | `ansi` | as `postgres` | the backslash and the quote doubled | as `postgres` |
| `trino` | Trino, Presto, Athena | `ansi` | as `postgres` | the quote doubled | as `postgres` |
| `mysql` | Mysql, MariaDB, SingleStore, Doris, StarRocks | `mysql` | backticks, a backtick doubled | the backslash and the quote doubled | `\` before `\`, `%`, and `_`, no clause |
| `clickhouse` | Clickhouse | `mysql` | backticks, a backslash doubled, a backtick as `` \` `` | as `mysql` | as `mysql` |
| `bigquery` | BigQuery | `bigquery` | as `clickhouse` | the backslash doubled, the quote as `\'` | as `mysql` |
| `snowflake` | Snowflake | `snowflake` | `"…"` with a `"` doubled, always | the backslash and the quote doubled | as `postgres` |
| `spark` | Databricks, UnityCatalog, Hive, Impala, Iomete | `spark` | as `mysql` | as `bigquery` | as `mysql` |
| `tsql` | Mssql, AzureSQL, Synapse, MicrosoftFabric | `tsql` | `[…]`, a `]` doubled | `N'…'` with the quote doubled | as `postgres`, with `!` before `[` too |

Three families write a value another way. T-SQL has no typed literal, so `tsql` writes a boolean as
`1` or `0`, a date as `CAST(N'…' AS date)`, a time as `CAST(N'…' AS time)`, and a timestamp as
`CAST(N'…T…' AS datetime2)`. `bigquery` writes the value of a `DATETIME` column as `DATETIME '…'`.
`trino` writes a UUID as `UUID '…'`.

**Four rules hold for every family.**

- Finished text writes every colon as `\:`, inside a name and inside a string too. The bound form
  writes every colon as `\:` except the colon that starts a parameter.
- A name that holds a control character is a 400 when the statement is built.
- A relation label is never part of a statement. The `JOIN` lines carry no comment, and the
  response returns each label in `hops`.
- A statement applies the row filter of every table it reads.

**This record replaces two rules of
ADR:2026-10-21-ontology-live-data-execution-is-a-collate-extension.** That record says that each
`JOIN` is commented with the relation label, and that the dialect decides the quoting. The label
rule and the family table above replace them. Where that record says that the SQL comment names a
relation, read the label of the hop. Its rules for joins, authorization, and batched reads are
unchanged.

**A row filter value is parsed twice.** A write that sets or changes a row filter parses each value
as the data type of the filter column. A value that does not parse is a 400, and the write answers
it before it checks `ViewSampleData`. The server stores the value as given. Every statement over
the binding parses the stored filter again, because the column can change its data type or leave
the table after the write. A stored filter that no longer parses is a 400 that names the table.

## Consequences

No code path concatenates a value into SQL. A new comparison is a new part of a `TypedStatement`.
A new engine is a row in `SqlEngineFamily` with cases in `ontology/sql-value-cases.json`. Each case
gives a value, the data type of its column, and the exact text or the refusal that one family must
produce. `OntologySqlLiteralIT` sends each string case to MySQL and to Postgres and reads the same
characters back. On Postgres it does so with `standard_conforming_strings` on and off.

A MySQL server that runs with `NO_BACKSLASH_ESCAPES` reads a doubled backslash as two backslashes.
A value that holds a backslash then compares as a different value there, and a search for text
that holds `\`, `%`, or `_` does not find that text. Each value and each pattern still stays inside
its string, and `OntologySqlLiteralIT` asserts that.

Finished text is written for a consumer that reads `\:` as a colon. A person who copies a statement
into a console sees `\:` wherever a name or a value holds a colon, as every timestamp does, and has
to remove the backslash.

A column whose data type is outside the table cannot be compared with a value until someone adds
the written form of that type and its cases. Unsigned, interval, JSON, array, struct, and binary
types are outside it today. A null test takes no value, so it applies to a column of any type.

A row filter written before this record is not parsed until someone changes it. A statement over a
binding whose stored value does not parse is a 400 until someone fixes or removes the filter.

Revisit the single finished form if a consumer must send a statement straight to a driver. That
consumer needs the text without the backslashes, and the two forms must not be confused.

## Amendment

v2 (2026-11-22): finished text comes in two forms, and `SqlEngineFamily.finish` returns both from
one pass over the statement. `sql` writes every colon as a colon and is the form a person reads.
`escapedSql` writes every colon as `\:`. It is the only form to pass to a library that reads `:name`
as a bind parameter, such as a SQLAlchemy `text()` call. `inline` returns `escapedSql`. Where this
record says that finished text writes every colon as `\:`, read `escapedSql`.

Only `SqlEngineFamily` writes either form, so the colon rule has one owner. A caller passes both
forms on and never rewrites a statement.

Every response that carries a statement returns both forms under those two names. The `sql` of
`POST /v1/ontologyConcepts/{id}/query` writes every colon as a colon again, and that response gains
`escapedSql`. A person who copies `sql` into a console no longer removes a backslash. A consumer
that passed `sql` to a reader of `:name` parameters must pass `escapedSql` instead. A consumer that
sends a statement straight to a driver sends `sql`, which answers the last consequence above. The
statements that return both forms are in
ADR:2026-11-22-record-statements-start-from-the-identity-table.

v3 (2026-11-24): statement text also takes `~`, the operator that matches a regular expression.
Where this record lists the characters of statement text, add `~`. A tilde opens no string, quoted
name, parameter, or comment, so the rule that text can put no value into a statement still holds.
The pattern that the operator matches is a typed value like any other. The one statement that uses
the operator is in ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered.

v4 (2026-11-24): how a pattern is written into the statement. The pattern of a shape check is a
typed text value, and the family `postgres` writes it with the rule for its strings, which does
not change with the pattern:

- Text with no backslash is written as `'…'`, with each quote doubled. `^O'Brien$` is
  `'^O''Brien$'`.
- Text with a backslash is written as `E'…'`, with each backslash doubled and each quote doubled.
  The server reads the string literal first and gets the original pattern back, so the regular
  expression engine sees the pattern as the shape states it, whether `standard_conforming_strings`
  is on or off. `^a\tb$` is `E'^a\\tb$'`, and the `.` that the check rewrites as `[^\n\r]` is
  `E'^a[^\\n\\r]b$'`. `^x'\); DROP TABLE t; --$` is `E'^x''\\); DROP TABLE t; --$'`, so the
  quote, the semicolon and the dashes stay inside the string.
- The `E` prefix is the only difference between the two forms. Code does not choose the form by
  the pattern's meaning, only by whether the text holds a backslash.
- `escapedSql` also writes each colon of the pattern as `\:`, as it does for any value. A reader of
  `:name` parameters removes that backslash before the server sees the statement, so the pattern
  that runs holds the colon.

The pattern is never part of statement text. `~` is, and the pattern follows it as the one value.
