# A Fuseki without the policy filter is reported to administrators, and scoped graph reads fail closed with 503

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial); v2 2026-12-17 (a dataset without the extension is logged at startup too)
- **Deciders:** Felipe Maciel Cardoso
- **Guard:** `JenaFusekiDatasetAdminTest`, `RdfRepositoryPolicyFilterCheckTest`, `SystemRepositoryCreateNewSettingTest`, `RbacPreferencesResourceTest`, `RdfResourcePolicyPushdownTest`, `AgentSparqlTransportTest`, `AgentSparqlToolErrorsTest`, `SparqlQueryToolPolicyPushdownTest`, `RdfResourceIT#rdfStatusReportsTheConnectedStoresPolicyFilterCapability`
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
- **Startup.** A background check, off the startup path, probes the serving dataset. A dataset
  without the filter logs a warning naming the dataset and what to install, including a dataset that
  lacks the OpenMetadata extension altogether (once per serving dataset, not on each re-probe); a
  store that cannot be reached logs a warning that the capability could not be confirmed.
- **Status.** The authenticated `GET /v1/rdf/status` answer carries `policyAstSupported`
  (`rdfStatus.json`). It is `false` when RDF is disabled or the capability is unconfirmed.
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
  warning and `policyAstSupported`. Administrator and system reads are unchanged.
- The check applies to any RDF store type; a store other than Fuseki gets a warning that does not
  name the Fuseki image.

## Consequences

- An administrator on an older image sees the warning when switching enforcement on, in the startup
  log, and in the RDF status, and has to upgrade the image. Until then ordinary users get 503 on
  scoped graph reads; saving the toggle sooner never leaves the graph unfiltered.
- The error code set of ADR:2026-09-16-agent-sparql-execution grows by one: a missing filter is
  `POLICY_FILTER_UNAVAILABLE` (503) and no longer `RDF_BACKEND_FAILURE` (500). Clients that match
  codes need to know the new value. That record's other codes and mappings are unchanged.
- The Access Control page does not yet show `warnings`; a UI warning is a follow-up, so the text is
  visible today to API callers and in the log only.
- A probe that fails for a transient reason also saves and warns rather than blocking the toggle;
  the status field and a later read report the real state.
- Revisit if a store other than Fuseki gains its own filter, in which case it reports
  `supportsPolicyAst()` through `RdfStorageInterface` and this rule applies unchanged.
