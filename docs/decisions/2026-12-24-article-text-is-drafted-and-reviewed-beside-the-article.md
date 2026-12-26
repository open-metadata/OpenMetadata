# Article text is drafted and reviewed beside the article, not inside it

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial) · v2 2026-12-25 (publishing needs Create; status is not set by publishing; whole blocks are suggested) · v3 2026-12-25 (readers are not told what the draft says; publishing answers with the draft; 409 for a decided item; comments on the whole text) · v4 2026-12-25 (an approved draft is settled; an agent without a change comments) · v5 2026-12-25 (the open count matches the list; a held publish says so) · v6 2026-12-25 (limits; a sent suggestion cannot be typed on; undo puts back what stood there) · v7 2026-12-25 (an agent's answer to a draft published meanwhile) · v8 2026-12-26 (only owners decide on suggestions; `Comment` and `Suggest` are permissions)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `KnowledgePageDraftIT`, `KnowledgePageReviewIT`, `KnowledgePageAgentIT`, `ChangeRequestArticleDraftIT`, `CollaborationPolicyMigrationIT`, `CompiledRuleTest`, `ContentDraftServiceTest`, `AgentEditorTest`, `ArticleStatus.browser.test.tsx`, `SuggestedBlocks.browser.test.tsx`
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

## Amendment (v3, 2026-12-25)
The quoted words of a comment, and the text around them, repeat what the text says, so they follow the
same rule as the draft: only a person who can edit the text gets them.
- **A place in the draft is stored apart**, in `draftAnchor`. A save that moves a comment never touches
  `anchor`, its place in the published text. The server answers with the one of the text its reader sees
  and never sends `draftAnchor`.
- **A comment or suggestion about words that only the draft has is `onDraft`.** Someone who cannot edit
  the text does not get it, and a reply to it answers as if it were not there. It is `onDraft` when its
  author can edit, a draft exists, and its words with the text around them are not in the published text
  (white space aside). When in doubt it is hidden. What an agent suggests after reading the draft always is.
- **Publishing** makes every `draftAnchor` the `anchor`, and shows readers what is in the new text.
  **Discarding** the draft drops every `draftAnchor`.
- **The open count includes hidden ones**, so a reader can see a higher count than the list explains.
- **Publishing answers with the state of the draft**, not with the entity, which can name things the
  publisher may not view. The change event still records the entity.
- **409 means the item was already decided; 412 means the text was changed by someone else.** The client
  reloads the comments for the first and compares texts for the second.
- **A comment with an empty `quote`, `prefix` and `suffix` is about the whole text.** Every reader gets it
  and a draft never moves it. Given to the agent, it is answered with up to 10 comments and suggestions,
  stored together. The server places each by the words the agent quotes; one whose words are missing or
  repeated becomes a comment on the whole text, so that no remark is put in the wrong place or lost. If the
  agent read a draft, its answers are `onDraft`, those on the whole text too.
- **Two edits are compared once more if the other one changes meanwhile.** Choosing a version saves it over
  the one that was shown. When someone saved again since, the page shows that newer text and asks again.
- **A suggestion the server does not have yet waits on the device with its own card.** It is sent when the
  connection is back, on the next visit, or before it is accepted. One the server refuses for good stays on
  the page until it is left, so its words can be copied, and is not sent again by itself.

## Amendment (v4, 2026-12-25)
- **A draft that a workflow holds for approval stays a draft**, and is settled when its text becomes the
  published text, whoever writes it. What is typed while it waits is not part of the request, so approving
  that shows the two texts to choose from.
- **An agent that has nothing to change answers with a comment** on the words it was asked about, with its
  reason. A model that fails or answers with something unusable is a 503, whose message does not repeat what
  the provider said.

## Amendment (v5, 2026-12-25)
- **The open count matches what the reader's list shows.** It leaves out what is about words only the
  draft has, for a reader who cannot edit, so it does not tell them that a draft exists. This replaces
  v3, which counted those too.
- **A publish that an approval holds is announced as waiting**, never as published: the draft the
  answer carries still has the revision that was sent.

## Amendment (v6, 2026-12-25)
- **Limits:** a comment, reason or reply has at most 10,000 characters, a thread at most 500 replies, and a
  Word file at most 50 MB once unpacked. A thread is one row and an article is read with all of its threads;
  a Word file is held in memory while it is read.
- **A suggestion cannot change once it is sent.** What is typed on beside it while it is on its way is a
  suggestion of its own, and one suggestion stays within one line of the text.
- **Undoing an accepted suggestion puts back what stood there**, with its formats, links and images. The
  `quote` holds only words, so it stands in for them only after the text was loaded again.
- **Changing the words around a comment or suggestion in the Markdown is not a new one**: it stays as its
  author wrote it.

## Amendment (v7, 2026-12-25)
- **An agent's answer to a draft is `onDraft` unless readers have that same text by the time it is stored.**
  The model takes a while, and the draft can be published or discarded meanwhile. Only a text equal to the
  published one counts as published: a draft that is merely gone may have been thrown away.

## Amendment (v8, 2026-12-26)
- **Only an owner decides on a suggestion**: accepts it, rejects it or reopens it. An owner is a person the
  entity names, or a member of a team it names, and also needs `EditDescription`. Nobody else decides, not
  even an admin, who can become an owner first; with no owner, suggestions wait until there is one. This
  replaces "Deciding needs `EditDescription`", which let every Data Consumer accept, even their own.
- **It is a rule in code, not a policy operation**, so a role cannot grant it to someone else.
- **It covers suggestions, not the text.** Someone else with `EditDescription` can still type the same words
  into the draft.
- **Commenting and suggesting are policy operations of their own**, `Comment` and `Suggest`, in the group
  `CollaborateAll`, which covers both as `EditAll` covers the edits. Neither `EditAll` nor `ViewAll` covers
  them. This replaces "reading is enough". Reading is still needed first, so no grant reaches past the
  domain rule. `Comment` covers a comment and a reply. Giving a comment to the agent needs both,
  because the agent answers with suggestions.
- **Resolving a comment needs neither**: people who can edit the text, or its author, still do that.
- **Seeded policies grant `CollaborateAll` on all resources** to Data Consumers, which everyone is through
  the Organization team and other bots through their default role, to Data Stewards and to application
  bots, so nobody loses anything. All resources, because the review of other entities' text is meant to
  use the same operations. An installed catalog gets the same rule once from the 2.2.0 step
  `collaboration-policy-rules`, unless its policy already names one of the three operations.
