# OMJob status carries only the fields the chart's CRD declares, and fabric8 and JOSDK move together

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial) · v2 2026-11-30 (the CRD now lives in the operator module) · 2.1 line 2026-12-01 (JOSDK 4 and its PUT stay)
- **Deciders:** Adrià Manero
- **Guard:** `WireFormatTest.modelsSerializeExactlyTheFieldsTheCrdsDeclare`
  (openmetadata-k8s-operator)
- **Related:** #38752

## Context

The k8s operator is built on the Java Operator SDK (JOSDK), and each JOSDK release is built on
one fabric8 major: 4.9 on fabric8 6, 5.7 on fabric8 8. A fabric8 major bump on its own stops the
operator compiling (#38752 removed `CustomResourceList`), and the JOSDK it leaves behind calls
fabric8 methods that no longer exist.

The OMJob and CronOMJob CRDs live in the Helm chart (openmetadata-helm-charts,
`charts/openmetadata/templates/omjob-crd.yaml` and `cronomjob-crd.yaml`), and an operator image can
run with an older chart. JOSDK 5 writes status with server-side apply, which rejects a field the
CRD does not declare. The status class used to serialize four undeclared fields: two computed
getters and two fields nothing read. The PUT that JOSDK 4 used let the API server drop them, so
none of them was ever stored; with apply, every status write failed and every OMJob stayed in
`Running`.

## Decision

- The operator's status classes serialize exactly the fields the chart's CRD declares, and the
  operator keeps JOSDK's default server-side apply for status.
- A new status field is added to the chart's CRD, and that chart released, before the operator
  writes it.
- `fabric8.version` (root pom) and `java-operator-sdk.version` (operator pom) move in one change.
  Dependabot groups `io.fabric8:*` and `io.javaoperatorsdk:*` into one pull request.

## Consequences

- Every chart released so far declares the fields the operator writes, so an operator image runs
  with any of them.
- A status field missing from the chart fails the guard test instead of disappearing silently.
- The guard holds a copy of the chart's field list, because the chart is in another repository;
  the CRD files under `openmetadata-k8s-operator/src/main/resources/crds` are not the deployed
  ones. Giving the CRD a single source would let the guard read it.
- A fabric8 bump without a JOSDK release built on it waits; Dependabot cannot do that migration.

## Amendment

v2: the CRD this record means is now the one in `openmetadata-k8s-operator/src/main/resources/crds`,
which the chart installs (ADR:2026-11-30-the-omjob-crds-live-in-the-operator-module). The guard
reads that file instead of a copied field list, and covers spec fields as well as status. A new
status field is added to that CRD, and the chart release that carries it ships, before the operator
writes it.

2.1 line: the 2.1 branch keeps JOSDK 4.9 and fabric8 6. Its operator writes status with a PUT, so
the API server drops an undeclared status field instead of rejecting the write, and its Dependabot
config has no fabric8 and JOSDK group. Here the status classes still serialize only the declared
fields, and the guard alone enforces it. The server-side apply and Dependabot parts of this record
apply from the release that moves to JOSDK 5.
