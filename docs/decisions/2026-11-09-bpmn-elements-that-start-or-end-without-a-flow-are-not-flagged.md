# BPMN elements that start or end without a sequence flow are not flagged by business process validation

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial)
- **Deciders:** Harsha. A default chosen during implementation (commit `1ba8b15eaf4`) and reported for review. It extends the Business Process Designer spec v0.1 AC-8.2 and AC-8.3, and Harsha did not make this call.
- **Guard:** `BpmnValidatorTest` (`theMiwgDocumentsWithExemptElementsHaveNoErrors`, `startAndBoundaryEventsNeedNoIncomingFlowAndEndEventsNoOutgoingFlow`, `aLinkCatchEventNeedsNoIncomingFlowButAPlainCatchEventDoes`, `aLinkThrowEventNeedsNoOutgoingFlowButAPlainThrowEventDoes`, `anEventSubProcessNeedsNoFlowButASubProcessDoes`, `aCompensationActivityNeedsNoFlowButAnotherTaskDoes`, `aChildOfAnAdHocSubProcessNeedsNoFlowButAChildOfAnotherSubProcessDoes`)
- **Related:** ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall, ADR:2026-11-09-the-process-designer-is-an-in-house-canvas-over-the-bpmn-dom

## Context
The spec makes "a non-start element with no incoming flow" an error that blocks publishing (AC-8.2,
AC-8.5) and "a non-end element with no outgoing flow" a warning (AC-8.3). BPMN 2.0 starts and ends
some elements without a sequence flow. Read literally, the error rule left three of the 15 MIWG
reference models unpublishable with no repair the user could make. B.2.0 has one link catch event,
C.6.0 one event sub-process and two compensation tasks, and C.9.0 two event sub-processes (measured
with the validator on the fixtures before the change).

## Decision
`BpmnValidator.issues` returns `{severity, code, elementId, message}` per issue, errors first.
`noStartEvent` and `noIncomingFlow` are errors and block a publish (400 that lists up to 20). The
others are warnings: `noEndEvent`, `noOutgoingFlow`, `missingCondition` (an exclusive gateway with
two or more outgoing flows whose non-default flows lack a condition), `deletedAsset` and
`danglingLink`. Flows are sequence flows. A message flow counts for neither rule.

`needsIncomingFlow` is false for a start event, a boundary event, a link catch event, an event
sub-process (`triggeredByEvent`), a compensation activity (`isForCompensation`) and a child of an
ad-hoc sub-process. `needsOutgoingFlow` is false for an end event, a link throw event and the last
three cases above. Lanes, participants and data elements are not flow nodes, so neither rule sees
them (AC-8.4).

## Consequences
The three models validate with no error (`theMiwgDocumentsWithExemptElementsHaveNoErrors`). The
other 12 had none before the change. The validator does not check that an event sub-process or a
compensation activity has a trigger, so such an element publishes even when nothing can start it. The
designer's connection rules while drawing (AC-4.4) stay in the UI. Text annotations are not modelled by the reader, so they never reach either
rule.
