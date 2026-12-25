# Article text is drafted and reviewed beside the article, not inside it

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial) · v2 2026-12-25 (publishing needs Create; status is not set by publishing; whole blocks are suggested)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `KnowledgePageDraftIT`, `KnowledgePageReviewIT`, `ArticleStatus.browser.test.tsx`, `SuggestedBlocks.browser.test.tsx`
- **Related:** ADR:2026-12-24-context-center-content-takes-its-containers-domain

## Context
Typing in an article saved straight to the article, so readers, search and agents saw half-written
text, and two people typing overwrote each other. Review needs comments and suggested changes in the
text. The task and workflow machinery can carry a suggestion, but it brings assignment, approval
steps and notifications that a word change in an article does not need.

## Decision
- **One shared draft per entity**, in `content_draft`. The entity keeps its published text until the
  draft is published, which always makes a new version.
- **A save names what it was edited from**: the `revision` of the draft and the `base`, a hash of the
  published text. The server answers 412 when either moved on, and never merges or overwrites. The
  client shows both texts.
- **Comments and suggestions are one record type**, `inlineReview`, in `inline_review`: the quoted
  words with the text around them, and for a suggestion the text that replaces them. They are never
  written into the text, so an unanswered suggestion cannot be published. No task is created.
- **Accepting a suggestion saves the draft and the decision in one transaction.** The client sends
  the text the decision leaves, because only the editor knows the structure of the text.
- **Reading is enough to comment and suggest. Deciding needs `EditDescription`**, except that the
  author of a comment can resolve it.
- **An agent only suggests.** A bot, or a bot acting for a person, cannot read or save a draft,
  publish, or decide a suggestion, whatever its policies allow.
- **Addressed by entity type and id** (`/v1/contentDrafts/{entityType}/{entityId}`,
  `/v1/inlineReviews/{entityType}/{entityId}`). Only `page` is accepted now; another type is added in
  `AuthoredEntity`.
- **Every writer locks the entity's row first**, then reads the draft or the reviews.

## Consequences
The title, owners, tags and other fields still save directly. A bot can still change the description
of an article through the entity API if its policies allow it, as ingestion needs. A type added later
must delete its drafts and reviews when it is hard-deleted, as `KnowledgePageRepository` does.
Revisit the 412 answer if people often type in the same article at once; that would call for
merging edits as they are typed.

## Amendment (v2, 2026-12-25)
- **Publishing needs `Create` on the entity type as well as `EditDescription`.** Whoever may create
  articles may publish one. Someone who only edits drafts, and sees no Publish button.
- **Publishing never sets the status.** A workflow that has stages for articles owns it. Where none
  does, as in OpenMetadata by default, a person with `EditAll` sets it on the page.
- **A suggestion can add whole blocks.** `replacementType` is `Words` or `Blocks`; with `Blocks` the
  `replacement` is HTML and the quoted words are empty, because blocks only go between two others.
  In the Markdown they stand between `{++` and `++}` on lines of their own.
