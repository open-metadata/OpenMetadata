# Nested-column data quality

Column-level SQL data-quality tests can address STRUCT leaves in BigQuery,
Databricks, Unity Catalog, and Athena. The compatibility check uses the leaf's
catalog type. Missing columns and unsupported services produce a failed workflow
status instead of stopping the compatibility filter.

The DQ interfaces project nested leaves after sampling, keeping dialect-specific
field quoting and stable SQL aliases. Catalog paths are retained separately for
validator lookup. This avoids changing the shared profiler ORM or interpreting a
sample's dotted alias as another STRUCT path.

Array-element traversal is not supported: it requires row expansion rather than
STRUCT field access. Pandas nested-column tests, including nested row-level and
tableDiff comparisons, remain unsupported. A literal dataframe column whose name
contains a dot is still a flat column and is supported.

Validation covers recursive lookup, non-mutating flattening, leaf-type
compatibility, explicit pandas failure, and SQL compilation for each supported
dialect against physical and sampled datasets. Live warehouse execution requires
connector credentials and is not covered by these unit tests.
