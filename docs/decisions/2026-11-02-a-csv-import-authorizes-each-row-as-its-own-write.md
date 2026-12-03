# A CSV import authorizes each row as its own write

- **Status:** Accepted
- **Revisions:** v1 2026-11-02 (initial); v2 2026-11-03 (column rows as their PATCH, admin imports, parents); v3 2026-12-01 (user rows); v4 2026-12-03 (user rows keep roles and column-less fields);
  v5 2026-12-03 (a column row keeps its column's stored position)
- **Deciders:** Sonika Shah
- **Guard:** `DatabaseServiceResourceIT` (`test_recursiveImportCannotEditEntitiesOutsideCallerPermissions`,
  `test_recursiveImportByServiceOwnerCreatesAndUpdatesOwnHierarchy`,
  `test_recursiveImportChecksEachNewRowAgainstItsOwnType`,
  `test_recursiveImportCannotEditColumnsOfTableOutsideCallerPermissions`,
  `test_recursiveImportChecksChildOfNewDatabaseAgainstTheDatabaseOwners`,
  `test_recursiveImportChecksColumnRowsOfTableSharingStoredProcedureFqn`), `GlossaryResourceIT`,
  `TeamResourceIT`, `UserResourceIT` (`test_usersImportCannotEditUsersOutsideCallerPermissions`,
  `test_usersImportByNonAdminKeepsStoredRoles`, `test_usersImportKeepsPersonasAndDomains`),
  `TestCaseCsvDomainIsolationIT` (`test_importCsv_rowIsCheckedAgainstItsOwnTable`,
  `test_importCsv_explicitDenyOnTestCaseRefusesRowAllowedOnTable`), `EntityCsvTest` (column positions)
- **Related:** ADR:2026-10-09-bulk-edits-authorize-each-entity-as-its-patch,
  ADR:2026-10-30-a-test-case-write-is-authorized-as-a-create-or-an-update

## Context
The import endpoints authorize only the entity named in the path, but a row can name any entity by
its FQN, so an import could create or overwrite entities the importer may not write over REST.

## Decision
- Each row is authorized as the importing user, as the matching REST write: `EDIT_ALL` on the
  stored entity it updates, as a PUT is, and `CREATE` on the entity it creates, checked against its
  parent. A row that changes nothing still needs `EDIT_ALL`, as an unchanged PUT does.
- Column rows are written as one PATCH of their table, so they are checked as that PATCH, with the
  operations its paths map to over REST. An existing column keeps its stored position, so editing
  one column field needs only that field's operation; a new column goes after its siblings (see
  the 2026-12-03 amendment). Columns of a table the same file created are covered by that table's
  `CREATE`.
- Only a table the file created covers its column rows; another entity with the same FQN (e.g. a
  stored procedure) does not.
- A row creating an entity under a parent created earlier in the same file is checked against that
  parent as REST would read it once stored: its own owners, or its parent's where the type inherits
  owners (a schema does, a database does not), and the domains it inherits. A team is checked
  against all of its parents. A parent counts only once its own row has succeeded.
- The authorizer evaluates no policy for an admin, so an admin's import skips the per-row checks.
- Test case rows use the REST test-case write checks (`TestCaseWriteAuthRequests`).
- Those checks follow `AuthorizationLogic.ANY` as REST does: every request is checked, one must be
  allowed, and an explicit deny on any of them refuses the row.
- A refused row fails on its own and the rest of the import continues, in dry runs as well.
- User rows are checked the same way, as the PUT of the user each row names: the users endpoint
  checks `EDIT_ALL` on users as a type, which a conditional grant such as `hasDomain()` passes
  with no user to evaluate. The privileged-field and closed-team checks stay on top. As a non-admin
  PUT does, a non-admin's row keeps the stored roles; every row keeps the fields the user CSV has
  no column for (personas, default persona, domains), since a missing column is not a clear.

## Consequences
An import can no longer write what the importer could not write over REST, including a child type
an explicit deny covers. Importers that relied on the endpoint check alone see failed rows for
entities outside their permissions. A dry run and a real run reach the same decision for each row.

## Amendment — 2026-12-03: a column row keeps its column's stored position

v2 recorded that the recursive import set each column's `ordinalPosition` from its row. The row
number counts every row in the file (databases, schemas, tables, other tables' columns), and once
the DuckDB import planner passed only changed rows to `EntityCsv` it counted rows of that filtered
file, so an edited column took a position like 1101 and moved to the end of its table's columns.
The file has no position column and the planner skips a row that only moved, so it cannot express
a reorder.

- An existing column keeps its stored position, as the table-level CSV import already does. A
  description-only edit is therefore a PATCH of the description alone and needs `EditDescription`,
  not `EditAll`.
- A new column takes one past the highest position among its siblings (the table's columns, or its
  parent column's children), or 1 when it has none.
- Guard: `EntityCsvTest` (`test_updateColumnsFromCsvRecursiveKeepsStoredPositionOfEditedColumn`,
  `test_updateColumnsFromCsvRecursivePutsNewColumnAfterTableColumns`,
  `test_updateColumnsFromCsvRecursivePutsNewNestedColumnAfterParentChildren`).
