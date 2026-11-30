# The OMJob operator writes status without server-side apply, and moves fabric8 and JOSDK together

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial)
- **Deciders:** Adrià Manero
- **Guard:** reviewer. `WireFormatTest` (openmetadata-k8s-operator) pins the status JSON,
  including the fields the CRD does not declare.
- **Related:** #38752

## Context

The k8s operator is built on the Java Operator SDK (JOSDK), and each JOSDK release is built on
one fabric8 major: 4.9 on fabric8 6, 5.7 on fabric8 8. A fabric8 major bump on its own stops the
operator compiling (#38752 removed `CustomResourceList`), and the JOSDK it leaves behind calls
fabric8 methods that no longer exist.

JOSDK 5 writes the primary resource's status with server-side apply by default. Apply rejects a
field the CRD schema does not declare. The operator's status JSON carries four such fields
(`completed`, `durationSeconds`, `lastTransitionTime`, `observedGeneration`) that the CRD in the
Helm chart does not declare. With apply, every status write fails and every OMJob stays in
`Running`. The PUT that JOSDK 4 used let the API server drop those fields instead.

## Decision

- The operator writes status with a plain patch (`withUseSSAToPatchPrimaryResource(false)` in
  `OMJobOperatorApplication`), so the API server drops undeclared fields as it did before JOSDK 5.
- `fabric8.version` (root pom) and `java-operator-sdk.version` (operator pom) move in one change.
  Dependabot groups `io.fabric8:*` and `io.javaoperatorsdk:*` into one pull request.

## Consequences

- An operator image runs against any chart version: it never depends on a status field the
  installed CRD may not have.
- Turning server-side apply on first needs the chart's CRD to declare every field the status
  serializes, released before the operator that relies on it, or the derived getters kept out of
  the JSON.
- A fabric8 bump without a JOSDK release built on it waits; Dependabot cannot do that migration.
