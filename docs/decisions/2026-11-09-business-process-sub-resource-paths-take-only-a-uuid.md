# The draft, links and document paths of a business process take only a UUID

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial)
- **Deciders:** Harsha. A default chosen during implementation and reported for review. Harsha did not make this call.
- **Guard:** `BusinessProcessResourceIT.aNameThatIsAlsoASubPath_isReadByName` (names `draft`, `links` and `document`)
- **Related:** ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall

## Context
A business process name is any XML name (`^[A-Za-z_][A-Za-z0-9_.-]*$`), so `draft`, `links` and
`document` are valid names. JAX-RS prefers the template with more literal characters. With a plain
`{id}`, `GET /v1/businessProcesses/name/draft` matched `GET /{id}/draft` with `id` = `name`, and
answered 404 for a process that exists. A probe before the fix found the same for `links` and
`document`. `publish`, `followers` and `vote` were read by name, because their methods are not `GET`.

## Decision
The `id` of `GET` and `PUT /{id}/draft`, `GET /{id}/document` and `GET` and `PATCH /{id}/links` is
`{id:[0-9a-fA-F\-]{36}}`, the idiom `PersonaResource` uses. `/{id}/publish` keeps a plain `{id}`,
because it is a `PUT` and no `PUT /name/{fqn}/...` path exists.

## Consequences
`GET /name/{fqn}` reads a process named `draft`, `links` or `document`. A request to one of the three paths with
something other than a UUID answers 404 instead of 400. `GET /{id}/versions`, declared the way every entity
resource declares it, still shadows a process named `versions`, as it does for other entity types. A new
`GET` sub-path on this resource takes the same UUID template.
