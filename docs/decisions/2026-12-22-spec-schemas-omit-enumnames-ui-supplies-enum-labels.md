# Spec JSON Schemas carry no `enumNames`; RJSF enum labels are supplied in the UI uiSchema via `ui:enumNames`

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Rohit0301
- **Guard:** reviewer
- **Related:** #40819, PR #41377

## Context
`enumNames` is not part of the JSON Schema standard — it was an RJSF extension that newer RJSF
treats as deprecated and that the browser-test run flags. The spec schemas in `openmetadata-spec`
are the single source of truth from which Java POJOs, Pydantic models and TS types are generated;
none of that codegen reads `enumNames`, so the keyword only ever served to give RJSF-rendered forms
human-readable labels for enum values. Two schemas carried it: `authenticationConfiguration`
(Client Type: Public/Confidential) and `setEntityCertificationTask` (None/Gold/Silver/Bronze),
each duplicated in the `openmetadata-ui/src/main/resources/ui/src/jsons/` copies.

## Decision
Spec JSON Schemas must not carry the non-standard `enumNames` keyword. Human-readable enum labels
for RJSF-rendered forms are supplied in the UI uiSchema via `ui:enumNames` (RJSF's supported
location), co-located with the other field metadata — for Client Type, in
`src/constants/SSO.constant.ts`. A schema whose enum has no live labelled consumer (e.g. the
certification enum, which `SchemaBasedNodeForm` renders as a raw disabled input) gets no
replacement.

## Consequences
The spec stays valid JSON Schema and free of the deprecation warning, and codegen is unaffected
since it never read the keyword. Labels for a form enum now live beside the form's other uiSchema
metadata rather than in the shared schema, so adding or relabelling an RJSF enum is a UI-only
change. The cost: a reviewer must catch any new `enumNames` added to a spec schema and redirect it
to `ui:enumNames` (there is no automated guard). Revisiting this would require RJSF to re-support
schema-level `enumNames` as non-deprecated and a reason to prefer it over the uiSchema.
