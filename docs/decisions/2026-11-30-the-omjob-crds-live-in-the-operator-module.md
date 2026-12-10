# The OMJob and CronOMJob CRDs live in the operator module, and the Helm chart installs that copy

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `WireFormatTest.modelsSerializeExactlyTheFieldsTheCrdsDeclare`
  (openmetadata-k8s-operator)
- **Related:** ADR:2026-11-30-omjob-status-carries-only-the-fields-the-chart-crd-declares

## Context

The OMJob and CronOMJob CRDs existed in two hand-edited copies: the Helm chart's
(openmetadata-helm-charts, `charts/openmetadata/templates/omjob-crd.yaml` and
`cronomjob-crd.yaml`), which customers install, and the operator module's
(`openmetadata-k8s-operator/src/main/resources/crds`), which the tests read. About 200 lines of
each pair had drifted apart, including validation rules. The operator's tests checked a schema no
cluster runs, and a field had to be changed in two repositories in the right order. The operator
writing status fields the installed CRD did not declare is how that drift surfaced.

## Decision

- The CRDs in `openmetadata-k8s-operator/src/main/resources/crds` are the only ones edited by hand.
  Their content is what the chart installed on 2026-11-30, so no installed schema changes.
- The Helm chart installs a copy of these files. Its `scripts/sync-omjob-crds.sh` follows the
  OpenMetadata release line the chart's `appVersion` names: the release tag when it exists,
  otherwise that line's branch (`2.1` for `2.1.2`), never `main`. Chart releases of an older line
  are cut from the chart's `main`, so following `main` would ship CRDs from a later release to
  them. The chart's release workflow copies from the tag only, and keeps the chart's copy until
  OpenMetadata tags the release. Its CI runs the script's check, which fails when the copy differs.
  OpenMetadata refs without this record predate the move and carry an older copy, so the chart
  keeps its own for them; the script recognises them by this file's absence.
- The operator's tests read these files: every field the operator's models serialize, in spec and
  status, is the set the CRD declares at that place.

## Consequences

- A CRD change and the operator change that needs it land in one OpenMetadata pull request, and the
  same CI checks them together.
- A model field without a CRD field, or the reverse, fails the guard.
- The chart still carries a copy, because Helm reads only files inside the chart; a tool writes it,
  and the chart's CI checks it. A CRD change reaches customers with the chart release that takes
  the OpenMetadata release carrying it.
