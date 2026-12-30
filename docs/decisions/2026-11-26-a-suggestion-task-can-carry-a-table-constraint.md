# A suggestion task can carry a table constraint, and approving it adds the constraint as the approver

- **Status:** Accepted
- **Revisions:** v1 2026-11-26 (initial); v2 2026-11-27 (a resolution keeps the suggestion type; the whole constraint set is validated before approving); v3 2026-11-27 (only a suggestion task adds a constraint; the type check is exact); v4 2026-11-27 (no task form changes what approving a constraint needs or does); v5 2026-11-27 (a constraint suggestion's payload holds only the keys of the suggestion payload schema); v6 2026-11-28 (a resolution of any type cannot write a key outside that schema; approving is authorized for the task's current type); v7 2026-11-30 (the key rule names the keys a configured workflow writes; the resolution's payload holds the constraint added; an approval's comment names that constraint; the task tab sends only declared keys; the suggestion lists skip types they cannot show); v8 2026-11-30 (the comment is posted after the change is applied; the constraint added is read from the resolution's payload only when it carries one; the lists leave out a constraint suggestion only on the pages they fetched); v9 2026-11-30 (the record says what a failed apply does for each task type, and the order of the comment and the resolution); v10 2026-12-01 (a description update task is named among the task types whose failed apply still resolves with its comment); v11 2026-12-06 (the task list takes a `suggestionType` filter, and the suggestion lists use it instead of adjusting the total)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `TableConstraintSuggestionTest` (what approving does under any form, the type check on a resolution and its exact comparison, the gate on the task type, the validation before approving, the equal-constraint and referred-column rules, the rethrow on a failed apply, a new value under a value field outside the schema, a stored key that does not stop a rejection, the comment an approval leaves), `SuggestionTypeRoutingTest`, `TaskRepositoryConstraintPermissionTest` (the right asked for under a form that names a narrower one), `TaskTableConstraintSuggestionIT` (the right and the effect under forms bound to the task's category; the keys refused when filing by POST or PUT, patching, resolving and voting, a vote refused without storing its key, a patch that changes the type of a task; a task that carries every declared key; the comment of an approval whose payload carries another constraint; an approval whose apply fails leaves no comment; the `suggestionType` filter counts and pages only the types asked for)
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
- Apart from a key that a configured workflow writes (the next bullet), a constraint suggestion's
  payload holds only the keys of the suggestion payload schema, so no other key decides what
  approving it needs or does. Filing by POST or PUT, patching, and a
  resolution of any type whose payload or new value would add a key are refused with a 400 that
  names each key the schema does not declare, before anything is recorded or stored. A new value
  adds the key that the task form names as its value field, so it is refused when that key is
  not declared. The seeded suggestion forms name no value field. A key the task already stores
  does not refuse a rejection that adds none, and approving checks the merged payload. Keys are
  compared exactly. The names come from the generated `SuggestionPayload`, so the rule follows
  the schema.
- A workflow that an administrator configures to write a key into a task's payload, such as a
  lifecycle move, makes a constraint suggestion bound to it impossible to approve, because
  approving checks the merged payload. The suggestion can still be rejected, and the table stays
  unchanged.
- The constraint that approving adds is the one in the merged payload: the task's payload with the
  resolution's payload laid over it. When the resolution's payload carries a
  `suggestedValue`, that is the constraint added, and the task's payload keeps the filed one;
  otherwise the task's payload holds it. An approver who resolves with another valid
  `suggestedValue` therefore adds that one. A new value never changes the constraint, because the
  merge never overwrites a key the payload already has, and `suggestedValue` is always there. The
  comment that an approval leaves on the task names the constraint that was added (its type, its
  columns and, for a foreign key, its referred columns), or says the table already had it; it never
  repeats a new value, and a rejection leaves none. The text is decided on the table as it was
  before the change, and the comment is posted only after the change returns, and before the task
  is resolved. A change that throws therefore leaves no comment and the task stays open. That
  covers a table constraint suggestion whose apply fails, and a memory conflict decision or a
  metadata completion check that refuses. A suggestion of another type, or another task type such
  as a description update, logs a failed apply and resolves with its comment, as before. Another
  user can change the table between the read and the
  apply, and then the comment can say "Added" for a constraint the other user added, or "already
  has" for one this approval added. A comment that cannot be written does not fail a resolution
  that was applied.
- The task tab of the UI sends a constraint suggestion's resolution with the approver's comment as
  the resolution's own comment, and with a payload of only the keys the form of that transition
  declares, or none when the form declares none, because the form's data can hold a key the schema
  does not declare. The suggestion lists of the UI leave out a suggestion whose type they have no
  card for, so a constraint suggestion shows neither as a description nor as a tag, and it is
  not counted in the pages the lists have fetched. A constraint suggestion on a page not yet
  fetched stays in the server's total until that page is fetched.
- Applying patches the table as the approver through the table repository, so its own validation
  runs. A constraint equal to one already on the table (same type, columns and referred columns)
  writes nothing and the task still resolves. A second primary key is refused with a 400 naming
  the existing one, before anything is written, and the task stays open. A failure while applying
  a constraint is raised to the caller, unlike the other suggestion types, so a task is never
  `Approved` for a constraint that was not added.
- A resolution cannot change a suggestion task's type to or from `TableConstraint`. Approving is
  authorized for the task's current type, which a PATCH of an open task can change, so a resolution
  payload that names another type would add a constraint on the right to edit something
  narrower. Such a resolution is refused with a 400 before the workflow moves, and a change
  between the other types is as it was.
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
  and `payload.suggestedValue`. The amendment below adds a filter on the type.
- The change summary covers `description`, `owners` and `columns.description` only, so an agent's
  constraint suggestion is not recorded in it.

## Consequences

- A client that sees a `suggestionType` it does not know must skip it or show the raw value. A
  server that predates this value rejects the payload as an unknown enum value.
- Replacing a primary key takes two steps: remove the old one, then approve the new suggestion.
- Revisit the `EditAll` requirement if a narrower operation for table structure is added.

## Amendment: the task list filters on the suggestion type (2026-12-06)

`GET /v1/tasks` takes `suggestionType`, a comma-separated list of suggestion types such as
`Description,Tag`. It keeps the tasks whose `payload.suggestionType` is one of them, and a value
outside the schema's enum is a 400. The filter reads the stored task JSON on MySQL and PostgreSQL, as
the ontology review filter does, so no column or migration was added.

The suggestion lists of the UI send `Description,Tag`, the types that have a card. The server's
`paging.total` then counts only those tasks. The lists no longer subtract the tasks they leave out
of a page: that subtraction fed the next `limit` and the pending count a window that still held the
left-out tasks, so with two constraint tasks ahead of eight description suggestions the refetch
returned six of the eight and the pending count never reached zero.
