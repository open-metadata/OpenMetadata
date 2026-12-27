# Policy resources list only the operations they support, and may be internal

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** Policy and access control maintainers
- **Guard:** `PolicyResourceIT`, `ResourceRegistryTaskOperationsTest`,
  `AccessControlSettings.browser.test.tsx`
- **Related:** `GET /v1/policies/resources`, `resourceDescriptor.json`

## Context

`GET /v1/policies/resources` feeds the resource picker of the policy rule form. Every registered
resource got the operations common to stored entities, so the audit log and RDF offered Create and
Delete although only `AuditLogs` and `ExecuteSparqlQuery` are ever checked. The list also offered
resources that only the system uses, such as Collate's agent strategy templates.

## Decision

- A resource that is not a stored entity is registered with `ResourceRegistry.addNonEntityResource`
  and lists exactly the operations its endpoints authorize.
- A resource that administrators have no reason to write a rule for is marked with
  `ResourceRegistry.markInternal`. Its descriptor stays in the response with `internal: true`; the
  policy editor does not offer it for a new rule and still shows it in a rule that names it.
- `internal` never changes authorization. Rules that name an internal resource are accepted and
  enforced like any other.

## Consequences

An endpoint that starts to authorize another operation on a non-entity resource must add that
operation to the registration, or it will be missing from the editor and from the permissions API.
Downstream distributions mark their own resources. The flag is advice to editors, not a way to
protect a resource.
