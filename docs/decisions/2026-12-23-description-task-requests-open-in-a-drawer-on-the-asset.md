# Description task requests open in a drawer on the asset, and their routes are removed

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial) · v2 2026-12-23 (tag requests move to the drawer) · v3 2027-01-01 (description draft extension point)
- **Deciders:** Product and design (2.2 release), UI maintainers
- **Guard:** `Description.test.tsx`, `TagsContainerV2.test.tsx` and `EntityTasks.test.tsx` (entry
  points open the drawer); `TaskRequestDrawer.utils.test.ts` (the tag payload);
  `TaskCreation.browser.test.tsx` and `DescriptionTasks.browser.test.tsx` (the drawer files the task);
  `TaskRequestDrawer.test.tsx` and `ModalWithMarkdownEditor.test.tsx` (the draft extension point)
- **Related:** #41533

## Context
Requesting or updating a description went to a full page at `/request-description/...` or
`/update-description/...`, which took the user off the asset. Design replaced the four task request
flows (description and tags, request and update) with one common drawer that opens over the asset.
Tags move to the drawer in a follow-up.

## Decision
Every request or update description entry point opens `TaskRequestDrawer` through
`useTaskRequestDrawer` and stays on the asset page:
- the asset's description card;
- a schema row's description cell (`EntityTasks`);
- the glossary and glossary term pages.

`ROUTES.REQUEST_DESCRIPTION` and `ROUTES.UPDATE_DESCRIPTION` are removed, along with their pages,
path builders and lazy routes. Nothing redirects them. The drawer is the only way to file these
tasks from the UI.

A task about a schema row targets the field container the row sits in. An API endpoint field
targets `requestSchema.schemaFields` or `responseSchema.schemaFields`, never `requestSchema` with
the schema name left in the field name (`getEntityTaskTarget`).

## Consequences
A bookmarked or shared `/request-description/...` or `/update-description/...` link now lands on
the not-found page. No server email or notification builds these links.

A new place that requests a description adds a drawer entry point, not a route. The tag routes
(`/request-tags`, `/update-tags`) stay until the tags flow moves to the drawer, and that change
supersedes or amends this record.

## Amendment
v2 2026-12-23. Tag requests follow the same decision. The asset's Tags card
(`request-entity-tags` in `TagsContainerV2`) and a schema row's tags cell (`EntityTasks`) open
`TaskRequestDrawer` for tags. `ROUTES.REQUEST_TAGS` and `ROUTES.UPDATE_TAGS` are removed with their
pages, path builders and lazy routes, and nothing redirects them.

The `TagUpdate` payload keeps the shape the removed pages sent, because the inbox reads it
(`taskStatTiles.utils.ts`):
- a request sends `currentTags: []`, the picked tags as `tagsToAdd`, no `tagsToRemove`, and
  `operation: 'Add'`;
- an update sends the field's whole current tag set as `currentTags`, the difference from the
  proposed set as `tagsToAdd` and `tagsToRemove`, and `operation: 'Replace'`.

The picker offers classification tags only, and never a tier or certification tag: each of those
has its own control, and glossary terms have their own picker. Those tags stay on the proposed set
untouched, so an update never removes them.

A bookmarked `/request-tags/...` or `/update-tags/...` link now lands on the not-found page, as the
description links do. No server email or notification builds these links either.

v3 2027-01-01. The AI draft the design puts in the description input is a plugin's, not core's. Core
adds the `DESCRIPTION_DRAFT_ACTIONS` extension point (`description.draft-actions`), which no
OpenMetadata code contributes to. A contribution is a component taking `DescriptionDraftActionProps`:
- `target`: `entityType` and `entityFqn` of the asset, and `fieldFqn` when the description belongs to
  one of its columns or fields;
- `currentDescription`: the saved description;
- `onDraft(markdown)`: writes a draft into the editor, where the user edits it before sending or
  saving.

The drawer renders the contributions in the description field's header. The description edit
modal, where a user who may edit saves directly, renders them in its header when its caller passes a
`draftTarget`. Every caller that edits an asset or a field with an FQN passes one. The CSV import
grid and the metric semantics list pass none, because neither edits something with an FQN.
