# The AI-mode intro video opens five seconds into a user's first AI-mode visit

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** shrabantipaul-collate
- **Guard:** `AiModeIntroVideo.test.tsx` (nothing opens before 5 s, it opens at 5 s, leaving early
  leaves it unseen, close and Escape mark it seen, a seen user and a missing user get nothing);
  `AppModeShell.browser.test.tsx` › "AI app mode › intro video" (the shell renders first, then the
  modal opens over it)
- **Related:** #40398, #40401

## Context

Users moving from Classic mode to AI mode need to find where their pages went. A short video,
"Classic to AI Mode: Where Everything Moved", shows them. It plays in the Learning resource player
modal, which makes the rest of the page inert. Opening it as the AI shell loaded hid the layout the
video explains and read as intrusive.

## Decision

- **When it opens:** `AiModeIntroVideo`, mounted in `AppShell`, opens the modal
  `AI_MODE_INTRO_VIDEO_DELAY_MS` (5000 ms) after the AI shell mounts. That happens only when a
  user is signed in and has not seen the video yet. Moving between AI-mode pages does not restart
  the wait, because the shell stays mounted.
- **Leaving early:** if the user leaves AI mode before the wait ends, the timer is cancelled and
  nothing is recorded. The video opens on their next AI-mode visit.
- **Dismissal:** closing the video by the close button, Escape or a click outside sets
  `hasSeenAiModeIntroVideo` in that user's on-device preferences (`user-preferences-store`, keyed
  by user name). It never opens again on that browser. The flag is not synced to the server, so a
  new browser or device shows the video once more.
- **Where the video lives:** the URL is a UI constant (`AI_MODE_INTRO_VIDEO_URL`), and its text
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
- Admins cannot change or turn off the video without a release. Installs with no internet access
  show a player that cannot load; its close button still dismisses it for good.
- Revisit the on-device flag if the video must not repeat across devices; that needs a server-side
  user preference. Revisit the constant if admins need to manage the video; that needs a setting,
  not a Learning Resource.
