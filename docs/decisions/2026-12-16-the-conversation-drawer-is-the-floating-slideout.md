# One conversation drawer, `ConversationDrawer`, on the floating SlideoutMenu with no tabs

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Rohit0301
- **Guard:** `ConversationDrawer.test.tsx` (floating variant, title, no tablist); `reviewer` for the one-drawer rule
- **Related:** open-metadata/openmetadata-collate#9696, open-metadata/openmetadata-collate#8891, ADR:2026-12-04-creation-drawers-are-slideout-menu-guide-variants, ADR:2026-10-24-conversation-drawers-are-40vw-wide-with-a-480px-floor

## Context
Two drawers showed conversations, and they looked different:
- `ActivityFeedDrawer`, opened by a feed card's Replies button, was titled "Conversation" and had no tabs.
- `ActivityThreadPanel`, opened by field thread icons and article conversations, was titled "Activity Feed", had Tasks/Conversations tabs, and repeated "Conversation" above its Back link.

A page that mounts both providers (Glossary, Domain) could open either one.

## Decision
- **`components/activity-feed/ConversationDrawer` is the only drawer that shows conversations.** `GenericProvider`, `KnowledgePageDetailComponent` and `ActivityFeedProvider` (for conversations and activities) mount it.
  - Opened on a link, it lists that link's conversations and opens one in place.
  - Opened on a conversation or activity, it shows just that.
- **It has no tabs and never shows tasks.** A task opens in the task drawer.
- **The body is the Replies drawer's** (`FeedItemDetail`).
- **The shell is `SlideoutMenu variant="floating"`**, laid out like the Floating stories:
  - the header holds a gray `FeaturedIcon`, the title "Conversation", the `FeedFieldPath` subtitle, and, in list mode, the "Create" action (start a new conversation) before the close button;
  - there is no footer.
- **This amends ADR:2026-12-04-creation-drawers-are-slideout-menu-guide-variants for conversations:** `default` stays the panel for previews and filters, but the conversation drawer is `floating`.
  - Like a form drawer, it ignores scrim clicks, so an unsent comment survives a stray click. Esc, the close button and navigation close it.
- **The width stays `FEED_DRAWER_WIDTH`** (ADR:2026-10-24-conversation-drawers-are-40vw-wide-with-a-480px-floor), applied by `floating` from 768px up.

## Consequences
- **Removed:** the per-field task list (the old Tasks tab) and its Closed-tasks toggle. Field tasks remain reachable from the field's task icons and the entity's Activity → Tasks tab.
- **A new conversation surface reuses `ConversationDrawer`** rather than composing its own `SlideoutMenu`.
- **Revisit** if the Activity tabs and the drawer move to one conversation card, or if tasks need a list inside the same drawer again.
