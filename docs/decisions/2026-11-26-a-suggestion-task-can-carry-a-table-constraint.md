# A suggestion task can carry a table constraint, and approving it adds the constraint as the approver

- **Status:** Accepted
- **Revisions:** v1 2026-11-26 (initial); v2 2026-11-27 (a resolution keeps the suggestion type; the whole constraint set is validated before approving); v3 2026-11-27 (only a suggestion task adds a constraint; the type check is exact); v4 2026-11-27 (no task form changes what approving a constraint needs or does); v5 2026-11-27 (a constraint suggestion's payload holds only the keys of the suggestion payload schema)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `TableConstraintSuggestionTest` (what approving does under any form, the type check on a resolution and its exact comparison, the gate on the task type, the validation before approving, the equal-constraint and referred-column rules, the rethrow on a failed apply), `SuggestionTypeRoutingTest`, `TaskRepositoryConstraintPermissionTest` (the right asked for under a form that names a narrower one), `TaskTableConstraintSuggestionIT` (the right and the effect under forms bound to the task's category; the keys refused when filing, patching, replacing and resolving; a task that carries every declared key)
- **Related:** ADR:2026-11-18-suggestion-task-form-schemas-resolve-by-stamped-id-then-suggestion-type

## Context

A suggestion task proposed a description, tags, an owner, a tier, a domain or a custom property. A
table's primary, unique and foreign keys were editable only by a person with write access, with no
way for a connector, an agent or a colleague to propose one and have it reviewed. A proposal needs
the reviewer's rights and a record, so a client does not propose the same key again after it was
declined.

## Decision

- `SuggestionPayload.suggestionType` has the value `TableConstraint`. Its `fieldPath` is
  `tableConstraints`, and its `suggestedValue` is one `tableConstraint` of `table.json` written as
  JSON: `constraintType`, `columns`, and for a foreign key `referredColumns` (full column names)
  and `relationshipType`. A seeded task form `TableConstraintSuggestion` (task type `Suggestion`,
  category `MetadataUpdate`) carries it, and `TaskFormSchemaRepository` maps the type to that form.
- Filing the task is refused with a 400 unless the task is about a table, the value parses as one
  `tableConstraint`, its type is `PRIMARY_KEY`, `UNIQUE` or `FOREIGN_KEY` (`SORT_KEY`, `DIST_KEY`
  and `CLUSTER_KEY` are refused), its columns are columns of the table, and each referred column
  is a column of an existing table. A foreign key has one referred column for each column, and
  another type has none. Approving repeats these checks on the payload the approver resolved with.
- Approving needs `EditAll` on the table. A PATCH of `tableConstraints` maps to no narrower
  operation in `ResourceRegistry`, so `TaskRepository#getOperationForTask` returns `EDIT_ALL` for a
  constraint suggestion, before it reads any task form, and the task's own authorization check
  runs before anything is written.
- No task form changes what approving a constraint suggestion needs or does. Approving needs
  `EditAll` on the table and adds the constraint, whatever form the task's category matches.
  A form's permission, handler and actions apply to other tasks as before.
- A constraint suggestion's payload holds only the keys of the suggestion payload schema, so no
  other key decides what approving it needs or does. Filing, replacing or patching a task, and a
  resolution whose payload adds a key, are refused with a 400 that names each key the schema does
  not declare, and approving repeats the check on the merged payload. Keys are compared exactly.
  The names come from the generated `SuggestionPayload`, so the rule follows the schema.
- Applying patches the table as the approver through the table repository, so its own validation
  runs. A constraint equal to one already on the table (same type, columns and referred columns)
  writes nothing and the task still resolves. A second primary key is refused with a 400 naming
  the existing one, before anything is written, and the task stays open. A failure while applying
  a constraint is raised to the caller, unlike the other suggestion types, so a task is never
  `Approved` for a constraint that was not added.
- A resolution cannot change a suggestion task's type to or from `TableConstraint`. Approving is
  authorized for the type the task was filed with, so a resolution payload that names another type
  would add a constraint on the right to edit something narrower. Such a resolution is refused with
  a 400 before the workflow moves, and a change between the other types is as it was.
- Before the workflow moves, approving runs the table repository's own validation on the table's
  constraints with the new one added, so a constraint set the write would refuse (for example a
  foreign key to a table that was deleted) is refused with a 400 while the task is still open and
  can still be rejected.
- Only a task of type `Suggestion` adds a table constraint. A task of another type whose payload
  names one is handled as before this change and adds nothing, whatever form it is bound to.
- The suggestion type is compared exactly. A resolution that spells `TableConstraint` with another
  case or with a space around it is refused like any other change of type.
- Rejecting leaves the table unchanged and the task `Rejected`.
- A timer that an administrator adds to a workflow can close a task without applying it, as for
  every task type.
- A client finds the suggestions already made for a table, and the ones declined, by listing the
  tasks about that table with type `Suggestion` and a status, and reading `payload.suggestionType`
  and `payload.suggestedValue`. No list filter was added for it.
- The change summary covers `description`, `owners` and `columns.description` only, so an agent's
  constraint suggestion is not recorded in it.

## Consequences

- A client that sees a `suggestionType` it does not know must skip it or show the raw value. A
  server that predates this value rejects the payload as an unknown enum value.
- Replacing a primary key takes two steps: remove the old one, then approve the new suggestion.
- Revisit the `EditAll` requirement if a narrower operation for table structure is added.
