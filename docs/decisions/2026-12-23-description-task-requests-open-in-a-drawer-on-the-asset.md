# Description task requests open in a drawer on the asset, and their routes are removed

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Product and design (2.2 release), UI maintainers
- **Guard:** `Description.test.tsx` and `EntityTasks.test.tsx` (entry points open the drawer);
  `TaskCreation.browser.test.tsx` and `DescriptionTasks.browser.test.tsx` (the drawer files the task)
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
