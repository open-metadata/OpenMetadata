# Feed comments are written with one composer and edited with one form

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** UI team (open-metadata/openmetadata-collate#9236, decision 3)
- **Guard:** `ActivityFeedEditorNew.test.tsx` ("reads the text typed since its own last render"); `CommentCard` and `FeedCardBodyNew` tests; the Playwright helpers that click `comments-input-field`
- **Related:** open-metadata/openmetadata-collate#9242, open-metadata/OpenMetadata#39831

## Context
The activity feed had two near-identical editors (`ActivityFeedEditor`, `ActivityFeedEditorNew`)
and two edit forms, so the classic and AI-mode feeds wrote and edited comments differently. While
merging them, `ActivityFeedEditorNew` exposed a ref handle that copied `FeedEditor`'s methods once;
those copies went stale after the first keystroke and posted only the first character.

## Decision
- Activity feed, thread panel and task tab comments are **written** only through
  `CommentComposer` and **edited** only through `CommentEditForm`, in both classic and AI mode.
  No other feed editor is added.
- `ActivityFeedEditorNew` is only the input inside them. Its `useImperativeHandle` reads
  `editorRef.current` **on every call**; it never stores `FeedEditor`'s methods.
- The read-only `comments-input-field` that reveals the composer stays. Playwright helpers click
  it to open the composer.

## Consequences
- A feed surface that needs a comment box reuses these two components instead of forking an editor.
- Copying a child's handle methods into a forwarded handle is forbidden here: the copy keeps the
  state of the render that made it.
- Removing `comments-input-field` means updating every Playwright helper that clicks it first.
