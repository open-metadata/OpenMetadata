/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
/**
 * Comments and suggestions after a decision, with the text it left.
 */
export interface InlineReviewDecision {
    /**
     * The saved text, when the decision changed it.
     */
    draft?: ContentDraft;
    /**
     * The decided comments and suggestions.
     */
    reviews: InlineReview[];
}

/**
 * The saved text, when the decision changed it.
 *
 * Unpublished text of an entity. Readers and agents keep getting the published text until
 * the draft is published.
 */
export interface ContentDraft {
    /**
     * Names the published text the draft was started from.
     */
    base: string;
    /**
     * The working text. The published text when nothing was drafted yet.
     */
    content?: string;
    /**
     * Entity the text belongs to.
     */
    entityId: string;
    /**
     * Names the text that is published now. It differs from `base` when the entity was changed
     * after the draft was started.
     */
    publishedBase: string;
    /**
     * Names one saved state of the draft. It changes with every save, so a writer that sends an
     * old one is refused instead of overwriting newer text. Absent when nothing was drafted yet.
     */
    revision?: string;
    /**
     * When the draft was started.
     */
    startedAt?: number;
    /**
     * When the draft was last saved.
     */
    updatedAt?: number;
    /**
     * Who last saved the draft.
     */
    updatedBy?: EntityReference;
}

/**
 * Who last saved the draft.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * Who wrote it. A bot is an agent.
 *
 * Who resolved, accepted or rejected it.
 *
 * Who replied.
 */
export interface EntityReference {
    /**
     * If true the entity referred to has been soft-deleted.
     */
    deleted?: boolean;
    /**
     * Optional description of entity.
     */
    description?: string;
    /**
     * Display Name that identifies this entity.
     */
    displayName?: string;
    /**
     * Fully qualified name of the entity instance. For entities such as tables, databases
     * fullyQualifiedName is returned in this field. For entities that don't have name hierarchy
     * such as `user` and `team` this will be same as the `name` field.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the entity resource.
     */
    href?: string;
    /**
     * Unique identifier that identifies an entity instance.
     */
    id: string;
    /**
     * If true the relationship indicated by this entity reference is inherited from the parent
     * entity.
     */
    inherited?: boolean;
    /**
     * Name of the entity instance.
     */
    name?: string;
    /**
     * Entity type/class name - Examples: `database`, `table`, `metrics`, `databaseService`,
     * `dashboardService`...
     */
    type: string;
}

/**
 * A comment on, or a suggested change to, words in the text of an entity.
 */
export interface InlineReview {
    anchor: Anchor;
    /**
     * Who wrote it. A bot is an agent.
     */
    author: EntityReference;
    /**
     * Whether an agent wrote it.
     */
    byAgent?: boolean;
    /**
     * When it was written.
     */
    createdAt: number;
    /**
     * When it was resolved, accepted or rejected.
     */
    decidedAt?: number;
    /**
     * Who resolved, accepted or rejected it.
     */
    decidedBy?: EntityReference;
    /**
     * Where the words are in the unpublished draft, once an edit moved them. Only stored: an
     * answer gives the anchor of the text its reader sees.
     */
    draftAnchor?: Anchor;
    /**
     * Entity whose text this is about.
     */
    entityId: string;
    /**
     * What an agent based its suggestion on.
     */
    evidence?: string;
    /**
     * Unique identifier of the comment or suggestion.
     */
    id:   string;
    kind: Kind;
    /**
     * The comment, or the reason for the suggestion.
     */
    message?: string;
    /**
     * Whether this is about words that only the unpublished draft has. Only people who can edit
     * the text get it.
     */
    onDraft?: boolean;
    /**
     * What a suggestion puts in place of the quoted words. Empty when it removes them. Absent
     * on a comment.
     */
    replacement?:     string;
    replacementType?: ReplacementType;
    /**
     * Replies, oldest first.
     */
    replies?: Reply[];
    status:   Status;
}

/**
 * The words a comment or suggestion is about, with the text around them to find them again
 * after an edit.
 *
 * Where the words are in the unpublished draft, once an edit moved them. Only stored: an
 * answer gives the anchor of the text its reader sees.
 */
export interface Anchor {
    /**
     * Text just before the words.
     */
    prefix?: string;
    /**
     * The words themselves. Empty for a suggestion that only adds text. A comment with no
     * words, and no text before or after them, is about the whole text: everyone who can read
     * the text gets it, and a draft never moves it.
     */
    quote: string;
    /**
     * Text just after the words.
     */
    suffix?: string;
}

/**
 * A Comment talks about the text. A Suggestion proposes a change to it.
 */
export enum Kind {
    Comment = "Comment",
    Suggestion = "Suggestion",
}

/**
 * What a suggestion's replacement is. Words take the place of the quoted ones. Blocks are
 * content in the format of the entity's text, and go after the block the anchor is in.
 */
export enum ReplacementType {
    Blocks = "Blocks",
    Words = "Words",
}

/**
 * A reply in the thread.
 */
export interface Reply {
    /**
     * Who replied.
     */
    author: EntityReference;
    /**
     * When the reply was written.
     */
    createdAt: number;
    /**
     * Unique identifier of the reply.
     */
    id: string;
    /**
     * The reply.
     */
    message: string;
}

/**
 * Open until someone decides. A Comment ends Resolved; a Suggestion ends Accepted or
 * Rejected.
 */
export enum Status {
    Accepted = "Accepted",
    Open = "Open",
    Rejected = "Rejected",
    Resolved = "Resolved",
}
