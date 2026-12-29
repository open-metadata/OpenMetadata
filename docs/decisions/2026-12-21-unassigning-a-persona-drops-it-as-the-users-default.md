# Unassigning a persona drops it as the user's default

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Chirag Madlani
- **Guard:** `TeamDefaultPersonaIT` (`test_unassigningTheOwnDefaultPersonaFallsBackToTheTeam`,
  `test_putWithoutTheOwnDefaultPersonaFallsBackToTheTeam`,
  `test_removingTheUserFromThePersonaFallsBackToTheTeam`,
  `test_removingTheUserFromAPersonaTheTeamStillGivesKeepsTheDefault`,
  `test_unassigningTheOwnDefaultAfterAnotherSessionEditKeepsTheTeamFallback`,
  `test_addingAnotherUserToThePersonaInTheSameSessionKeepsTheDefault`,
  `test_aDefaultChosenAfterAnUnassignmentSurvivesALaterUserEdit`,
  `test_unassigningTheOwnDefaultPersonaStaysDroppedAcrossSessionEdits`,
  `test_unassigningAPersonaTheTeamStillGivesKeepsTheDefault`,
  `test_unassigningAnotherPersonaKeepsTheOwnDefault`,
  `test_unassigningTheDefaultWhileChoosingANewOneKeepsTheChoice`); `UserPage.test.tsx`,
  `UserPage.utils.test.ts`
- **Related:** #32079, ADR:2026-11-03-only-admins-assign-personas,
  ADR:2026-12-17-a-users-default-persona-falls-back-to-their-team-persona,
  ADR:2026-11-02-persona-layouts-are-readable-through-persona-assignment

## Context
A user's own default persona is a separate relationship from their assigned `personas`, and
removing a persona from `personas` never touched it. An admin who took a persona away from a user
left it as their default. The profile showed "No persona assigned" next to that persona as the
default, and the user kept holding it: the default persona grants its layout and AI context
(ADR:2026-11-03-only-admins-assign-personas). Before #32079 the UI hid this by dropping an active
persona that was not in `personas`. #32079 made the active persona valid when it is the default,
so the stale default became visible and applied.

## Decision
- When an update removes a persona from a user's `personas`, and that persona is their own stored
  default, and none of their teams gives it, the stored default is removed in the same update and
  recorded as a `defaultPersona` change. The user then resolves to the team persona, else the
  organization default, else none (ADR:2026-12-17-a-users-default-persona-falls-back-to-their-team-persona).
- The same holds when the user is removed from the persona's `users` (the persona's Users tab):
  the persona update removes that user's stored default unless a team gives it. That change is on
  the persona, so the user gets no change record of their own, as with the assignment itself.
- Only a request's own diff unassigns. Session consolidation also replays the pre-session version
  and then compares from it; those passes repeat the session's earlier changes, so they neither drop
  a default nor compare the dropped one. A replayed older list is not an unassignment, a default
  chosen after an earlier unassignment in the session is kept, and the team fallback is never
  stored as a choice.
- A request that names a different `defaultPersona` alongside the removal keeps that choice.
- Removing any other persona leaves the default alone. A default an admin set without assigning
  the persona is not affected, because nothing was unassigned.
- The update response carries the resolved default, and the UI takes `defaultPersona` and
  `inheritedPersonas` from it after a personas change.

## Consequences
Taking a persona away from a user takes it away completely, and the profile, the active persona
and persona-scoped reads agree. A user whose admin removes their default persona moves to their
team or organization persona at the next read. Defaults that already became stale before this
change stay until the persona is reassigned and removed again or the default is changed. Revisit if
a default persona must be allowed to outlive its assignment.
