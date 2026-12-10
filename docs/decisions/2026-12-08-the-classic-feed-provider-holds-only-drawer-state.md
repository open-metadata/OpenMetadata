# The classic feed provider holds only the selection and the drawer

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Harsh Vador
- **Guard:** `ActivityFeedProvider.test.tsx`: "a selection-only consumer does not re-render when the
  replies load or a reply is posted" (a React `<Profiler>` render count), and the rest of that file
- **Related:** openmetadata-collate#9243 (step 4 of 4)

## Context

`ActivityFeedProvider` is the context of the classic activity feed: the entity Activity tab, the
thread panels and the drawer. It used to hold the task, conversation and activity lists, the
incident history, the open thread's replies and their loading flag, and every write. Its one context
value changed whenever any of them did, so every component that read only which item is selected or
whether the drawer is open re-rendered on each reply posted and each replies read. Steps 1 to 3 moved
the lists into React Query (`useFeedLists.ts`) and the incident history into `useIncidentHistory`.
Measured on the step-3 code, a component reading only the selection rendered 4 times where it
needed 2: once more when the replies arrived, and once more when a reply was posted.

## Decision

- **The provider's context is the selection and the drawer only**: `selectedThread`,
  `selectedTask`, `selectedActivity`, `isDrawerOpen`, `userId`, `threadVersion`, their setters and
  the drawer's open and close. Its value is memoized and changes only when one of them does.
- **Lists, replies and incident history live in React Query.** The open conversation's or
  activity's replies are `useFeedReplies` (`feedReplies` key, the thread id and `threadVersion`),
  read with every page by `listAllThreadReplies`. `threadVersion` is bumped each time a thread or
  activity is opened, so each opening reads its replies once, afresh. A conversation whose list row
  already holds `replyCount` replies, or at most `POST_FEED_PAGE_COUNT`, is not read again.
- **A replies read is never retried and never goes stale** (`retry: false`, `staleTime: Infinity`).
  A failed read keeps the row's replies, and `isComplete` stays false, until the thread is next
  opened. Until `isComplete`, the open card's footer shows the server's `replyCount`, not the
  number of replies it holds.
- **Writes go through `useFeedActions`**, whose callbacks are stable. Each writes the cached lists
  (`updateCached*`) and the cached replies, and replaces the selection only when the change is about
  the selected item, through `updateSelectedThread`, `updateSelectedTask` and
  `updateSelectedActivity`. A posted or edited reply never touches the selection.
- Only an open card (side panel or drawer) reads replies; list cards do not.

## Consequences

- A component that reads only the selection or the drawer re-renders only when they change.
- New feed state that is not the selection or the drawer goes into React Query, not the provider.
  A new write goes into `useFeedActions`, and a component that writes uses that hook.
- Replies posted while their read is in flight are merged into what the read returns. A reply
  someone else posts while a thread stays open shows when the thread is next opened.
