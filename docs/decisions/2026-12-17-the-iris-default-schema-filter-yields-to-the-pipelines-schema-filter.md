# The IRIS default schema filter applies only when the pipeline sets none

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial); v2 2026-12-23 (the `Ens` exclude is anchored; the matching rule is recorded)
- **Deciders:** The connector's authors
- **Guard:** `test_iris.py` (`test_system_schemas_excluded_by_default` and the tests of `apply_default_schema_filter`)
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

An IRIS Namespace holds system content: `%` schemas, `INFORMATION_SCHEMA`, and, in an interoperability-enabled
Namespace, about a hundred `Ens*` schemas. A user rarely wants them cataloged. The framework filters schemas with the
ingestion pipeline's `schemaFilterPattern` only, never with the connection's.

## Decision

`irisConnection.json` carries a default `schemaFilterPattern` that excludes `^%`, `^INFORMATION_SCHEMA$` and, since v2,
`(?-i:^Ens(?:$|[A-Z_]))` (`^Ens` in v1).
`apply_default_schema_filter` copies it onto the pipeline's source config when the pipeline's pattern has neither
includes nor excludes. A pattern the pipeline sets replaces the default completely: the two are never merged. The same
function serves the metadata source and the lineage source, so UI, YAML and CLI runs behave alike.

## Consequences

- Nothing is excluded in Python code; the default is data a user can see and override.
- A user who sets a pipeline pattern must add the system schemas back to its excludes if they want them skipped.
- Adding a default pattern means editing the connection schema and the test that lists the three defaults.

## Amendment (v2, 2026-12-23)

The framework matches each pattern from the start of the schema name and ignores case (`re.match` with
`re.IGNORECASE`). `^Ens` therefore also hid schemas of the user's own, such as `Ensure`, `Ensemble_Notes` or `ens_data`.

The default is now `(?-i:^Ens(?:$|[A-Z_]))`: `Ens` with that exact case, followed by the end of the name, an underscore or
an uppercase letter. `(?-i:...)` switches the framework's case-insensitive matching off for this pattern only. Every
schema of the interoperability framework has that shape (`Ens`, `Ens_Config`, `EnsLib_HL7`, `EnsPortal`), so all of them
stay excluded, and the three names above are kept.

- A service that uses the new default, with no pipeline pattern, catalogs schemas such as `Ensure`. A service saved with
  `^Ens` in its connection keeps it until someone edits it.
- A user schema named like `EnsFoo` is still hidden: no rule on the name can tell it from `EnsLib`. A pipeline pattern
  brings it back.
- `^%` and `^INFORMATION_SCHEMA$` are unchanged.
