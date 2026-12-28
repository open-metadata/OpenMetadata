# A user's default persona falls back to their team persona

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `TeamDefaultPersonaIT` (`test_memberWithoutOwnDefaultDefaultsToTeamPersona`,
  `test_teamsThatShareAPersonaGiveItAsDefault`, `test_teamsWithDifferentPersonasGiveNoTeamDefault`,
  `test_sendingBackTheTeamDefaultDoesNotStoreIt`, `test_choosingOneOfSeveralTeamPersonasIsStored`,
  `test_softDeletedTeamGivesNoDefaultOnSingleOrListRead`,
  `test_teamChangeResponseCarriesTheNewTeamDefault`,
  `test_sessionEditsAfterATeamChangeDoNotStoreTheTeamDefault`,
  `test_sessionEditsAcrossATeamPersonaChangeKeepFollowingTheTeam`,
  `test_sessionClearOfOwnDefaultFallsBackToTheTeam`,
  `test_userDefaultPersonaIndependentOfTeamPersona`); `TeamPersonaOrgDefaultIT`
- **Related:** #23101, #26052, #27895, #30278, #34352, ADR:2026-11-03-only-admins-assign-personas,
  ADR:2026-11-02-persona-layouts-are-readable-through-persona-assignment

## Context
A Group's `defaultPersona` (#26052) reached its members only as `inheritedPersonas`. A member with
no default of their own still resolved to the organization default persona, or to none, so the
persona an admin set on the team never became the experience its members landed in: they had to
find the persona switcher and pick it themselves. The original spec (#23101) said the team persona
is set on the user; the behavior that shipped did not. #34352 proposed applying it and was closed,
and #27895 with it, because a member of several teams with different personas has no clear winner
and picking one (for example alphabetically) would confuse users and admins.

## Decision
- `User.defaultPersona` resolves in this order: the user's own choice (the stored `DEFAULTS_TO`
  relationship); else the persona of their teams, when their direct Group teams carry exactly one
  distinct non-deleted persona; else the organization default persona; else none.
- Teams that carry different personas give no team default: none of them is preferred, so the
  member falls through to the organization default until they choose. This keeps the reason
  #34352 was closed and narrows the change to the case with no ambiguity, a single persona.
- A team default is returned marked `inherited: true`. It is computed on read and never stored.
- An update that sends back the fallback the user already reads (team or organization persona)
  while they have no choice of their own is not a choice and stores nothing, so leaving the team
  or changing its persona still moves the member. Edits the server consolidates within a session
  replay an older version, so the value is compared with the fallback of both the earlier and the
  new teams and with the team default the request read, and a team default replayed from that
  version keeps the `inherited: true` mark it was read with. A request body loses the mark, so a
  client cannot use it to skip a choice. Any other value is stored as their own. The response's
  persona fields are resolved only after the update, so the updater never sees them.
- Single reads, list reads and user PATCH responses resolve the same way.
- The team persona beats the organization default. A member of a single-persona Group no longer
  reads the organization default. The persona picker lists only their own and inherited personas,
  so to land in it again an admin assigns it to them (or sets it as their default) and it is
  stored as their own choice.
- The organization default persona's user count includes only the users who resolve to it, so it
  no longer counts members whose Groups give them a persona.

## Consequences
An admin sets a team's persona once and every member without their own default lands in it, and
follows it when it changes. A member's own choice always wins and stays theirs across team
changes. A member who picks the very persona their team already gives them stores nothing, so
they follow the team; they pick a different persona to pin one. A member of a single-persona
Group who relied on the organization default moves to the team persona on upgrade, and so does
everything that reads the default persona: the app mode chosen at login and the AI search scope.
Such a member also stops reading the organization default persona's layout and AI context through
their default (ADR:2026-11-02-persona-layouts-are-readable-through-persona-assignment), unless it
is assigned to them.
Revisit if teams need a precedence order, for example a member of several Groups that should
prefer one Group's persona.
