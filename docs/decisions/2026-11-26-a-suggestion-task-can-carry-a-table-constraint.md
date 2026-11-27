# A suggestion task can carry a table constraint, and approving it adds the constraint as the approver

- **Status:** Accepted
- **Revisions:** v1 2026-11-26 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `TableConstraintSuggestionTest`, `SuggestionTypeRoutingTest`, `TaskTableConstraintSuggestionIT`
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
  operation in `ResourceRegistry`, so `TaskRepository#getOperationForSuggestion` returns `EDIT_ALL`
  and the task's own authorization check runs before anything is written.
- Applying patches the table as the approver through the table repository, so its own validation
  runs. A constraint equal to one already on the table (same type, columns and referred columns)
  writes nothing and the task still resolves. A second primary key is refused with a 400 naming
  the existing one, before anything is written, and the task stays open. A failure while applying
  a constraint is raised to the caller, unlike the other suggestion types, so a task is never
  `Approved` for a constraint that was not added.
- Rejecting leaves the table unchanged and the task `Rejected`.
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
