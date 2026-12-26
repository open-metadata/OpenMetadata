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
 * Comment on, or suggest a change to, words in the text of an entity.
 */
export interface CreateInlineReview {
    anchor: Anchor;
    /**
     * What an agent based its suggestion on.
     */
    evidence?: string;
    kind:      Kind;
    /**
     * The comment, or the reason for the suggestion.
     */
    message?: string;
    /**
     * What a suggestion puts in place of the quoted words, or the blocks it adds.
     */
    replacement?:     string;
    replacementType?: ReplacementType;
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
