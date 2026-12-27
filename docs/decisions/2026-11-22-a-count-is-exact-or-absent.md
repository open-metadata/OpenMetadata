# A record or link count comes from the stored profiles when they are exact, and is absent when they are not

- **Status:** Accepted
- **Revisions:** v1 2026-11-22 (initial); v2 2026-11-22 (a class cut by the first read is read again, a deleted table holds no join, a distinct count taken after a transform is not exact); v3 2026-11-23 (a table profiled through a dataframe or from catalog statistics, including SAS, gives no exact count, and the second-read and limit paragraphs say what they do); v4 2026-12-25 (same-run column profile timestamps allow up to 5 minutes after the table profile timestamp)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyCountRulesTest`, `NativeOntologyDataGraphCountIT`, `NativeOntologyDataGraphCountBoundIT`, `IndependentOntologyTableBindingIT`
- **Related:** ADR:2026-11-21-graph-table-assets-carry-latest-profile-facts (the profile facts this record does not reuse), ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records (the roles, subject key and joins that a count reads), ADR:2026-11-22-record-statements-start-from-the-identity-table (the identity table and the join that a count follows)

## Context

The graph of an ontology draws a class for each bound concept and an edge for each relation. A
reader wants to know how many records a class has and how many links a relation has. A number that
is wrong is worse than no number, so the number must come from stored facts that settle it, and
nothing may be sent to the database that a bound table lives in.

A table profile has a `rowCount`, but it is not always counted. Where an engine's catalog holds a
row count, the profiler stores that figure and runs no `COUNT(*)`. On Postgres it is `reltuples`
and on MySQL `TABLE_ROWS`, and both are estimates. The column metrics `valuesCount`, `nullCount`
and `distinctCount` are different: the profiler counts them with a query over the rows it read.
Those rows are the whole table, a sample, a partition window or the result of a custom query. A
connector can also write a profile of its own, from the catalog's statistics, and a count in it is
not a count over the rows.

## Decision

**`rowCount` is never used.** Every count comes from the metrics of columns.

**The response carries a count or the reason for none.** `NativeOntologyCount` has a `state`, and
`value` and `profiledAt` exactly when the state is `exact`. A cluster has `records` and an edge has
`links`.

| State | Meaning |
|---|---|
| `exact` | the stored profiles give the number |
| `noIdentityTable` | the class binds tables and none is its identity table |
| `identityTableHidden` | the identity table is deleted, or the reader may not view it; one state answers both, so it says no more than a statement about the class does |
| `noProfile` | the reader may not view the data profile of the table, or the table has no stored profile; the two are not told apart |
| `joinNotConfirmed` | the relation has a join onto the identity table of the related class and it is only inferred; this wins over `noJoin` |
| `noJoin` | the relation has no join onto it |
| `notDerivable` | any other rule below fails: the stored profiles cannot give the exact number and a query over the table could |

A class that binds no table has no `records`. An edge whose first class the page does not hold has
no `links`. A name, id or column path of a hidden table is never in a count.

**A column's metrics covered the whole table** when the latest column profile belongs to the same
profile run as the latest table profile — its timestamp is at or up to 5 minutes after the table
profile timestamp (the profiler timestamps `TableProfile` when profiling starts and each
`ColumnProfile` as that column finishes, so same-run timestamps are routinely a few seconds apart)
— and the table profile records no sample, a `PERCENTAGE` of 100 or more, or a `ROWS` cap that
the column's `valuesCount` plus `nullCount` stays below, and the table has no `tablePartition`,
and its profiler configuration names no `profileQuery` and enables no partitioning.

**A declared key counts only on an engine that checks it.** Postgres, Timescale, Cockroach,
Greenplum, MySQL, MariaDB, SingleStore, SQL Server, Azure SQL, Oracle, Db2 and SQLite check a
declared primary or unique key. Snowflake, BigQuery, Redshift, Databricks, Unity Catalog, Synapse
and Fabric store one and do not, so a duplicate row would make a count wrong with nothing to say
so. The list is in `OntologyCountRules`.

**A key is unique** when its column is alone in the key, its metrics covered the whole table, and
`distinctCount` equals `valuesCount`; when those metrics exist the catalog is not asked, and a
difference means not unique. Otherwise it is unique when the catalog declares a primary or unique
table constraint whose columns are all in the key, or a primary or unique column constraint on one
of them, on an engine that checks it. **A key column has no nulls** by the same order: its metrics
when they covered the table (`nullCount` of 0), otherwise a `NOT_NULL` column constraint, or a
primary key on an engine that checks it.

**Records of a class** need an identity binding with no row filter on a table the reader may view
and may view the data profile of. A key of one column counts `distinctCount` of that column when
its metrics covered the table and the profiler did not count its distinct values after a transform
(next paragraph). A key of several columns needs the key to be unique, every key
column's metrics to have covered the table and at most one key column to hold nulls. The count is
`valuesCount` of that column, or of any key column when none holds nulls.

**A distinct count taken after a transform is not exact.** The profiler counts
`count(distinct(CountFn(column)))`, and `CountFn` changes the value first for some column types. On
SQL Server, Azure SQL, Synapse and Fabric (one `mssql` dialect) a `TEXT`, `MEDIUMTEXT` or `NTEXT`
column is cast to `nvarchar` with no length, which keeps 30 characters, and an `IMAGE` column is
cast to `varbinary` with no length, which keeps 30 bytes, so two values that share that prefix
count once. On Oracle a `BYTES`, `BYTEA`, `BINARY`, `VARBINARY` or `BLOB` column is counted as
`DBMS_LOB.GETLENGTH(column)`, so the count is the number of distinct lengths. The records of a key
of one column of such a type on such an engine are `notDerivable`. The list is in
`OntologyCountRules`, with the profiler functions it comes from. On the SQL path only,
`valuesCount` and `nullCount` are not changed by any transform, because a cast or a length of a
null is null and of a value is never null, so a link count, which reads those two and asks
`distinctCount` to equal `valuesCount`, and a count of a key of several columns, which reads
`valuesCount`, are as exact as before on that path.

**A table profiled through a dataframe gives no exact count.** Datalake and BurstIQ tables are read
in chunks, and the profiler casts every chunk to the column types of the catalog before it counts.
A null in a string column becomes the text `'None'` or `'nan'`, in a bytes column `b'None'` and in
a boolean column `True`, so `nullCount` falls to 0 and `valuesCount` and `distinctCount` count the
nulls. Every records or links count that reads a profile of a table of these service types, which
is a key on the identity table or a child column of a join, is `notDerivable`. The service types are the ones whose profiler is
`PandasProfilerInterface` or a subclass of it, and the list is in `OntologyCountRules` with the
profiler code it comes from.

**A table whose counts can come from a catalog's statistics gives no exact count.** Trino and
StarRocks tables are profiled by a profiler that, when the pipeline sets `useStatistics`, takes
`distinctCount` and `nullCount` from the engine's statistics: `SHOW STATS`, a rounded null
fraction, and a HyperLogLog estimate. The SAS connector writes the column profiles itself, from the
SAS catalog (`ingestion/source/database/sas/metadata.py:468-488`): `missingCount` becomes
`nullCount`, `cardinalityCount` becomes `distinctCount`, and the table's `rowCount` becomes
`valuesCount`, so `valuesCount` counts the null rows. The stored profile does not say which path
made it, a pipeline's setting can change after a run, and a run can come from outside a pipeline,
so no table of these service types gives an exact count, whatever the setting. The rule is the one above, with
its own list in `OntologyCountRules`. A stored marker of where a count came from would let these
tables give exact counts again.

**Links of a relation** need the join that `OntologyRelationPath.lookup` finds for the relation
onto the identity table of the related class, confirmed and held by the identity binding of the
first class. A join held by a contributing table gives no count, and a contributing table that does not exist
holds no join, as in the statements of the mapping. The join's parent columns are the
related class's subject key in order. A join target must sit in the bound table's database
(`IndependentOntologyTableBindingIT`), so one service type covers both tables. Neither identity binding has a row filter. The key of the
first class is unique and holds no nulls. The metrics of every child column covered the whole table
and at most one holds nulls. The count is `valuesCount` of that child column, or of any child
column when none holds nulls. It counts non-null references, so a reference that matches no row of
the related table still counts. The reader needs the data profile right on the first class's table
and the right to view the related class's table.

**The counts are read again for each response, with one read for each kind.** One statement reads
the binding rows of all classes of the response, with the identity row of each class first and at
most five rows for each class. The
identity tables come from one batch read with their columns, constraints, partition and profiler
configuration. One statement reads their latest table profiles, and one reads the latest column
profiles of their key columns and join columns. A page of 60 classes and 500 edges runs those four
reads and no query for a class or an edge.

A class whose first read reached five rows may bind more tables, and a table not read could hold
the join of a relation. When a relation's first class is cut that way, its identity table is
visible and has a profile, and the rows read hold no confirmed join for the relation, the class is
read again as the statements of the mapping read it: its identity row and its contributing rows, at
most 33, in one statement for each group of 14 such classes, so that no scan maps more than 500
rows. A class whose identity binding has a row filter is read again in the same way, because the
state of its join does not depend on the filter, and reading it keeps that state independent of the
number of tables the class binds. A page where no class is cut runs no such statement. A page of 60
classes of which every one is cut runs five. A class over the 32 contributing tables that a
statement accepts has no state for its join and its links are `notDerivable`. Its records, and its
links when its identity table holds a confirmed join, keep the counts its identity table gives,
although the statements of the mapping refuse the class: that limit bounds a statement and does not
change what the identity table holds. Because of this read, the state of `links` never depends on
how many tables the first class binds. Nothing is stored and nothing is cached. The counts are
not part of `contextDigest`, so a count changing between two pages never refuses a cursor.

## Consequences

A client shows a number only when the state is `exact`, and shows what is missing otherwise.

A profile taken by a workflow that runs outside the platform can use a partition or a query that
neither the table nor the profile records. A count from such a profile covers that window. This is
a known limit of reading stored profiles.

A class with a row filter, a sampled or partitioned table, or a key that no metric or enforced
constraint proves unique has no count here. A query over the table is the way to count it, and that
is not part of this record.
