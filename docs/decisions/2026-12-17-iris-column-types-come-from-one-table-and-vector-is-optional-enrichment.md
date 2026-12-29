# IRIS column types come from one table, and VECTOR is an optional enrichment

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** The connector's authors
- **Guard:** `test_iris_types.py`, `test_iris_vector.py`
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

The types the dialect reflects are wrong for some columns (a `VARCHAR(1)`, an unknown type loses its name), and the
SQL catalog reports a `VECTOR` column as `varchar`. Only the class dictionary knows its element type and length, and
reading it needs a grant that core ingestion must not require.

## Decision

A single module, `iris/types.py`, holds the table from the catalog's raw `INFORMATION_SCHEMA.COLUMNS.DATA_TYPE` (with
length, precision and scale) to an OpenMetadata `DataType`. A column's type comes from its own catalog row through that
table, not from the reflected type. An unmapped type becomes `UNKNOWN` with one warning per type per run.

A `VECTOR` column is cataloged as `VARCHAR` until enriched. When the login can read `%Dictionary.CompiledProperty`, one
read per run supplies the element type and length, and the column becomes an array of the element type, displayed as
`VECTOR(<TYPE>, <dim>)`. Without the grant the column stays `VARCHAR` and the run gets one `IRIS-VECTOR-GRANT` warning.
If a future IRIS release reports `VECTOR` in `DATA_TYPE`, the catalog's text wins and the dictionary is not read.

## Consequences

- Adding a type is one table row and one test; the connector's documentation table is generated from the module.
- `VECTOR` detail is an optional grant, never a prerequisite.
- An unusable length or element type keeps the column `VARCHAR` with one `IRIS-VECTOR-PARAMS` warning.
