# The AI-mode intro video opens five seconds into a user's first AI-mode visit

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** shrabantipaul-collate
- **Guard:** `AiModeIntroVideo.test.tsx` (nothing opens before 5 s, it opens at 5 s, leaving early
  leaves it unseen, close and Escape save it to the server, a seen user and a missing user get
  nothing); `useCurrentUserStore.test.ts` (a server value wins on a new device, an on-device value is
  uploaded); `AppModeShell.browser.test.tsx` › "AI app mode › intro video" (the shell renders first,
  then the modal opens and Escape sends the PUT); `UserPreferencesIT` (the `aiModeIntroVideo` type
  persists beside `appMode` and rejects another type's config)
- **Related:** #40398, #40401

## Context

Users moving from Classic mode to AI mode need to find where their pages went. A short video,
"Classic to AI Mode: Where Everything Moved", shows them. It plays in a modal, which makes the rest of the
page inert. Opening it as the AI shell loaded hid the layout the
video explains and read as intrusive.

## Decision

- **When it opens:** `AiModeIntroVideo`, lazy-loaded by `AppShell`, opens the modal
  `AI_MODE_INTRO_VIDEO_DELAY_MS` (5000 ms) after the AI shell mounts. That happens only when a
  user is signed in and has not seen the video yet. Moving between AI-mode pages does not restart
  the wait, because the shell stays mounted.
- **Leaving early:** if the user leaves AI mode before the wait ends, the timer is cancelled and
  nothing is recorded. The video opens on their next AI-mode visit.
- **Dismissal:** closing the video by the close button, Escape or a click outside sets the user's
  `hasSeenAiModeIntroVideo` preference. It is a backend-synced key (`BACKEND_SYNCED_KEYS`), stored
  on the server as the `aiModeIntroVideo` user preference (`{ seen: true }`), so the video stays
  dismissed on every browser and device. Sign-in loads the server value; if the shell is already up,
  the five-second wait covers that request, and the timer is cancelled once the value arrives. A
  value held only on the device is uploaded.
- **The modal:** `AiModeIntroVideoModal` is its own component, built from core `Dialog`
  components and a YouTube embed iframe. It matches the Learning resource player's look, but it
  does not reuse or change the Learning player, which stays specific to Learning resources.
- **Where the video lives:** the URL is a UI constant (`AI_MODE_INTRO_VIDEO_EMBED_URL`), and its text
  comes from translated locale keys. It is not a seeded Learning Resource, because:
  - its badges and chips do not fit that model's fixed categories or page contexts;
  - seeded resources are English-only;
  - a changed seed file overwrites an admin's edits on the next upgrade, so a seeded resource would
    not give admins lasting control either.
- **Badge key:** the "All Users" badge uses `label.all-user-plural`. Collate overrides
  `label.all-users` with sentence-case billing copy.
- **Test harnesses:** they mark the video as seen, so it does not block AI-mode tests.
  `renderApp` does this unless a test passes `isFirstAiModeVisit`; Playwright does it through
  `suppressAiModeIntroVideo` in `signInViaApi` and `UserClass.login`.

## Consequences

- A first-time user sees the AI layout for five seconds before the video explains it. A user who
  only glances at AI mode is not interrupted, and still gets the video on a later visit.
- An accidental click outside the modal counts as a dismissal; the video does not come back.
- If saving the dismissal fails, the store rolls the flag back and shows an error. The modal stays
  closed for the rest of that visit and opens again on the user's next visit to AI mode.
- Admins cannot change or turn off the video without a release. Installs with no internet access
  show a player that cannot load; its close button still dismisses it for good.
- A new preference type needs a schema under `api/teams/preferences/`, an entry in
  `UserResource.PREFERENCE_TYPES`, and branches in the store's wire mapping.
- Revisit the constant if admins need to manage the video; that needs a setting, not a Learning
  Resource.
