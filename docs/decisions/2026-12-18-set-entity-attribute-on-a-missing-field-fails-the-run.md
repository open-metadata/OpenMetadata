# Set Entity Attribute on a field the entity lacks fails the run

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Governance workflows team
- **Guard:** `WorkflowDefinitionResourceIT.test_setEntityAttributeWithAnUnknownFieldFailsTheRun`, `EntityFieldUtilsTest.setEntityFieldRejectsAFieldTheEntityDoesNotHave`
- **Related:** #40982, #40985

## Context
`EntityFieldUtils.setEntityField` handles named fields in their own branches and sets any other
text field by reflection. When the entity had no such field, the reflective set failed quietly, so
a Set Entity Attribute step with a misspelled or unsupported field finished the run as FINISHED
and left the entity unchanged.

## Decision
A Set Entity Attribute step naming a field the entity does not have fails with
`Entity type '<type>' has no text field '<field>' to set`, so the run ends in EXCEPTION.
`setSimpleStringField`, which legacy status writes (`setLegacyStatus`) use on entities that may lack
the field, still ignores a missing field.

## Consequences
A misconfigured step shows as a failed run instead of a silent success. Custom task forms that
apply a bound field through `TaskWorkflowHandler.applyPatchEntityFieldAction` catch the error and
log it, so a form bound to a missing field is now logged rather than ignored.
