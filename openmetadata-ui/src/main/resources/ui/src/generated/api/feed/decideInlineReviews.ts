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
 * Resolve, accept, reject or reopen comments and suggestions.
 */
export interface DecideInlineReviews {
    /**
     * The text after the decision. Needed when accepting a suggestion, or undoing that, because
     * both change the text.
     */
    draft?: SaveContentDraft;
    /**
     * The comments and suggestions to decide.
     */
    ids:    string[];
    status: Status;
}

/**
 * The text after the decision. Needed when accepting a suggestion, or undoing that, because
 * both change the text.
 *
 * Save the unpublished text of an entity.
 */
export interface SaveContentDraft {
    /**
     * The published text this text was edited from.
     */
    base: string;
    /**
     * The whole working text.
     */
    content: string;
    /**
     * Open comments and suggestions whose words changed with this edit.
     */
    movedReviews?: MovedReview[];
    /**
     * The state this text was edited from. Absent when nothing was drafted yet.
     */
    revision?: string;
}

/**
 * Where the words of an open comment or suggestion are after an edit.
 */
export interface MovedReview {
    anchor: Anchor;
    /**
     * The comment or suggestion.
     */
    id: string;
}

/**
 * The words a comment or suggestion is about, with the text around them to find them again
 * after an edit.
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
 * Open until someone decides. A Comment ends Resolved; a Suggestion ends Accepted or
 * Rejected.
 */
export enum Status {
    Accepted = "Accepted",
    Open = "Open",
    Rejected = "Rejected",
    Resolved = "Resolved",
}
