# A Fuseki without the policy filter is reported to administrators, and scoped graph reads fail closed with 503

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial); v2 2026-12-17 (a dataset without the extension is logged at startup too); v3 2026-12-17 (the Health page entry replaces the startup check and the RDF status field)
- **Deciders:** Felipe Maciel Cardoso
- **Guard:** `JenaFusekiDatasetAdminTest`, `KnowledgeGraphAccessTest`, `SystemRepositoryKnowledgeGraphPolicyFilterStatusTest`, `SystemRepositoryCreateNewSettingTest`, `RbacPreferencesResourceTest`, `RdfResourcePolicyPushdownTest`, `AgentSparqlTransportTest`, `AgentSparqlToolErrorsTest`, `SparqlQueryToolPolicyPushdownTest`, `RdfResourceIT#systemStatusReportsThePolicyFilterOfThePinnedFusekiImage`
- **Related:** Issue #40589, PR #40777, PR #40598, ADR:2026-12-01-rdf-sparql-reads-enforce-policy-ast-pushdown-on-fuseki, ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface, ADR:2026-09-16-agent-sparql-execution, ADR:2026-10-14-fuseki-image-of-record

## Context

ADR:2026-12-01-rdf-sparql-reads-enforce-policy-ast-pushdown-on-fuseki makes a scoped (non-admin)
graph read send the caller's policy to Fuseki in the `X-OpenMetadata-Policy-Ast` header, and fail
closed when the dataset does not advertise that header. An older `openmetadata/fuseki` image does
not. Against such an image the refusal surfaced as a generic storage failure (HTTP 500
`RDF_BACKEND_FAILURE`), and nothing told the administrator before a user hit it. A scoped read has
two ways to go wrong here: an unfiltered answer, or an error that does not say what to do.

## Decision

- **Detection.** The storage reports `supportsPolicyAst()`, read from the dataset capabilities it
  already probes and refreshes (`FusekiWriteCapabilities.policyAstSupported`, from the
  `X-OpenMetadata-Policy-Ast` header on the dataset `OPTIONS` answer). There is no separate cache.
- **Health page.** When RDF is enabled, `GET /v1/system/status` (the OpenMetadata Health page, with
  its Refresh button) carries a "Knowledge Graph Policy Filter" step next to the other deployment
  checks. It passes when the serving store advertises the filter. It fails with what to install when
  the store answers without it, including a dataset that lacks the OpenMetadata extension
  altogether, and fails with "could not confirm" when the store does not answer. Each read of the
  status probes the store again, through the same re-probe lock and check as the enforcement
  toggle, so Refresh shows the current state. There is no startup job, no startup log and no field
  on `GET /v1/rdf/status`: the checks of the deployment are in one place.
- **The Knowledge Graph enforcement toggle is saved, never refused.** On the off-to-on transition of
  `policyEnforcement.knowledgeGraph` the serving store is probed again, through the same re-probe
  lock as every read. If the filter is missing, or the store cannot be reached to confirm it, the
  setting is stored and the administrator gets a warning that says what to install. `PUT` and
  `PATCH /v1/rbac/preferences` answer `RbacPreferencesUpdate` (`policyEnforcement` plus an optional
  `warnings` list, absent when empty); the same text is logged on every settings write path,
  including the generic settings endpoints. `GET` is unchanged. Other preference changes, and a
  toggle that is already on, do not probe.
- **Reads fail closed.** While enforcement is on and the store does not advertise the filter, a
  scoped read (an ordinary user, a bot, an impersonated user) is refused before anything is sent to
  the store, so no unfiltered answer is produced. The refusal is `RdfPolicyFilterUnavailableException`:
  - agent SPARQL: HTTP 503 with the new `AgentSparqlErrorCode.POLICY_FILTER_UNAVAILABLE`;
  - other scoped RDF reads: HTTP 503 through the generic REST mapper, same message;
  - MCP: a validation error (status 400) with no retry hint, because retrying cannot help.
  The message the caller sees says that access control is not available on this deployment and to
  contact an administrator. The image and header are named only in the log, the administrator's
  warning and the Health page step. Administrator and system reads are unchanged.
- The check applies to any RDF store type; a store other than Fuseki gets a warning that does not
  name the Fuseki image.

## Consequences

- An administrator on an older image sees the warning when switching enforcement on and the failed
  step on the Health page, and has to upgrade the image. Until then ordinary users get 503 on
  scoped graph reads; saving the toggle sooner never leaves the graph unfiltered.
- The error code set of ADR:2026-09-16-agent-sparql-execution grows by one: a missing filter is
  `POLICY_FILTER_UNAVAILABLE` (503) and no longer `RDF_BACKEND_FAILURE` (500). Clients that match
  codes need to know the new value. That record's other codes and mappings are unchanged.
- The Health page renders every key of the status answer, so the step needs no UI change and the
  Access Control follow-up is not needed to find the problem. The Access Control page still does
  not show the toggle's `warnings`; they reach API callers and the log.
- Nothing is logged at startup. A deployment that never opens the Health page or switches the toggle
  on learns of a missing filter when a scoped read answers 503.
- A probe that fails for a transient reason also saves and warns rather than blocking the toggle;
  the Health page and a later read report the real state.
- Revisit if a store other than Fuseki gains its own filter, in which case it reports
  `supportsPolicyAst()` through `RdfStorageInterface` and this rule applies unchanged.
