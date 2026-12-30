# Deleting a feed conversation or reply follows the conversation Delete policy, in both feeds

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** harsh-vador
- **Guard:** `src/components/ActivityFeed/Shared/ActivityFeedActions.test.tsx`, `ActivityFeedcardNew.utils.test.ts` and `InboxPage/components/ActivityThread.test.tsx` (openmetadata-ui)
- **Related:** #39657, open-metadata/openmetadata-collate#9236; amends the Delete rule of
  ADR:2026-10-27-feed-post-actions-sit-in-a-menu-of-edit-and-delete (v2)

## Context
The classic activity feed showed Delete to the author or an admin and never checked policy. AI mode
showed it by the `conversation` resource's Delete permission. The same user could see Delete on a
comment in one mode and not the other (#39657). The server authorizes the delete through the
conversation Delete policy either way, so classic both hid an allowed action and offered one the
server could refuse.

## Decision
`canDeleteFeedPost` in `utils/FeedUtilsPure.ts` is the one rule for showing Delete on a feed
conversation or reply, in both feeds. Delete is shown to:
- an admin;
- anyone whose evaluated `conversation` Delete access is `Allow`;
- the author, when that access is `ConditionalAllow` (the default `isOwner()` rule).

The access comes from `useFeedDeleteAccess`, cached for the session. Edit keeps the author-or-admin
rule (`canManageFeedPost`). Task comments keep their own rules (`resolveCommentPermissions`).

## Consequences
A role that grants Delete on conversations now shows Delete on other users' posts in classic too.
Under the default organization policy, authors keep Delete through the owner rule. A deployment
without that rule removes Delete from authors in both feeds alike. Showing Delete to every author
regardless of policy would need this record superseded and the server's authorization changed with
it.
