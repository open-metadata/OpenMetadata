# A glossary move dialog polls the term when its socket event is lost

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial) · v2 2026-12-11 (Guard: deleted Playwright specs replaced by their browser tests)
- **Deciders:** anuj-kumary
- **Guard:** `ChangeParentHierarchy.test.tsx` (the "when the websocket completion event never
  arrives" cases); `src/test/browser/glossary/GlossaryTermHeaderActions.browser.test.tsx`
- **Related:** #39342; ADR:2026-10-30-a-glossary-term-move-is-authorized-and-held-as-the-patch-that-makes-it

## Context
`PUT /glossaryTerms/{id}/moveAsync` returns 202 with a `jobId` and reports the outcome only on
`moveGlossaryTermChannel`. That event is best-effort: it is dropped on a socket reconnect, or on a
pod whose user socket lives elsewhere and no relay is configured. The Change Parent dialog waited
on the event alone, so a lost event left Save spinning forever after the move had succeeded.

## Decision
- The dialog treats the socket event as best-effort. After a `jobId` it also reads the term every
  **3 s, for at most 20 reads (about a minute)**. The budget covers a move that rewrites a large
  subtree's FQNs while keeping the extra load to 20 reads per move.
- A move is complete when the term's parent — or its glossary, for a move to the root — is the
  chosen target. The dialog then opens the term at its new FQN.
- The socket event, when it arrives, ends the polling; a read that resolves after its run ended
  (event, unmount, resubmit) is ignored.
- If the budget runs out, the dialog closes with a refresh hint and **does not re-enable Save**:
  the move may still be running, and a second Save would start a second move of the same term.

## Consequences
A lost event costs the user at most one poll interval, not a stuck dialog. An unconfirmed move
ends without telling the user whether it succeeded; the refresh shows the truth. A persisted
move-job status endpoint keyed by `jobId` would report the real outcome and error and would replace
this polling; build it if moves need to surface failures that the socket also loses.

## Amendment: Guard moves to the replacement tests (2026-12-11)

`playwright/e2e/Features/Glossary/GlossaryTermMoveWithoutSocketEvent.spec.ts` was migrated in Governance wave 2a + 2b and deleted under #39985. The Guard now names the test that replaced it. The rule is unchanged.
