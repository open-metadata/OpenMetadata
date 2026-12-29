# The Looker bulk parser scopes view refinements to each model's include graph and falls back to project-wide path order

- **Status:** Accepted
- **Revisions:** v1 2026-11-26 (initial) · v2 2026-12-28 (view references and `extends` chains per model)
- **Deciders:** Christopher Zerafa
- **Guard:** `ingestion/tests/unit/topology/dashboard/test_looker_bulk_parser_refinements.py`,
  `ingestion/tests/unit/topology/dashboard/test_looker_model_scoping.py`
- **Related:** ADR:2026-10-17-looker-refinements-apply-project-wide-in-path-order; issue #38745

## Context
ADR:2026-10-17-looker-refinements-apply-project-wide-in-path-order applied every LookML view
refinement (`view: +orders { ... }`) across the repository in file path order because
`BulkLkmlParser` did not resolve model `include:` graphs. In multi-model Looker projects where two
models include different refinement files for the same base view (or only one model includes a
refinement), project-wide merging leaked fields, descriptions, tags, and `extends` targets across
models and let whichever refinement came last alphabetically overwrite the other model's view.

## Decision
- `BulkLkmlParser.find_view(view_name, model_name=...)` accepts an optional `model_name`, and
  `LookerSource` passes `explore.model_name` when resolving explore and joined views.
- When `<model_name>.model.lkml` (or `.model.lookml`) is present in the parsed repository,
  `BulkLkmlParser` expands that model's transitive `include:` graph (supporting project-root `/...`,
  file-relative, and imported-project `//project/...` patterns with `*` and `**` globs) in
  cycle-safe depth-first post-order (included files before the file that includes them, and matched
  files per pattern in sorted path order) and applies only the refinements reachable from that model.
- When `model_name` is omitted or no matching `*.model.lkml` file exists in the parsed readers,
  `find_view` falls back to the project-wide path-ordered refinement cache from
  ADR:2026-10-17-looker-refinements-apply-project-wide-in-path-order.
- When resolving `extends` lineage for a view in a model, `LookerSource` prefers the same model's
  `<model>_<parent>_view` data model over the bare view-name cache entry so multi-model projects do
  not link a model's child view to another model's parent view.
- When several configured repositories define `<model_name>.model.lkml`, the primary project's file
  alone defines that model's include graph: additional repositories are consulted only when the
  primary project has no such file, and files under `imported_projects/` come last. Same-named model
  files from different repositories are never merged, so the refinement order never depends on how
  the configured repository paths sort.

## Consequences
Each model's `DashboardDataModel` (`<model>_<view>_view`) reflects only the base view and refinements
included by that model, including explicit `//project/...` includes from imported projects. Callers
or tests without `.model.lkml` files retain the project-wide fallback behavior.

## Amendment (v2, 2026-12-28)
A view's own model also decides what it reads and which parents it extends:

- `${view.SQL_TABLE_NAME}` in a view's `sql_table_name` or `derived_table.sql`, also through
  intermediate views, is read from that model's view definitions in the LookML project, not from the
  views parsed so far, which are keyed by bare view name and hold whichever model came last. Only a
  reference the project cannot resolve (e.g. a view of an imported project not in
  `additionalRepositories`) still waits for that view to be parsed. A view the project defines but
  has nothing to read for (it loops back to a view being expanded, or its own references can't be
  resolved) is never read from the views parsed so far either. A view waiting on a reference is
  retried once per model it is used in, with the SQL, project, model and explore of that use, so no
  model's view is built from another's. The views waiting are ordered by `(model, view)`, so two
  models whose same-named views read each other the other way round (`main.a` waits on `main.b`,
  `sandbox.b` waits on `sandbox.a`) are two chains, not a loop that no view can be retried out of.
  Views that do read each other in a loop stay waiting; they don't stop any other view being retried.
- The `extends` parents of an `extends`-only parent are emitted for the model as well, so a chain
  `child -> middle -> orders` creates every view that model needs when only another model explores
  `orders`.
- An `extends` parent gets its table and `extends` lineage once for every explore that reaches it
  through a child, read in that explore (its `sql_table_name` may branch on `_explore._name`), also
  when another explore emitted the parent first. A parent's data model so reads the same tables
  whichever of its explores is processed first, and never the table of no explore at all.
- Under the bare view name, `extends` lineage accepts only the model's own `<model>_<parent>_view`
  data model, never another model's data model that happens to carry the same name as the view.
