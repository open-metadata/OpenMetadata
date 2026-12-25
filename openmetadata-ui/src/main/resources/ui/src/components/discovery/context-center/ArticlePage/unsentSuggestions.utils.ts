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

import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import { storeLocally } from './localTextStore.utils';

const STORAGE_KEY_PREFIX = 'om-article-suggestions-';
const UNSENT_ID_PREFIX = 'unsent-';
/** Refusals that say nothing about the suggestion itself: signed out, too slow or too many. */
const PASSING_REFUSALS = new Set([401, 408, 429]);

/** The id of a suggestion that waits to be sent, which the server does not know. */
export const createUnsentId = (index: number) => `${UNSENT_ID_PREFIX}${index}`;

export const isUnsent = (id: string) => id.startsWith(UNSENT_ID_PREFIX);

/** Whether the server answered in a way that sending the same again would not change. */
export const isRefusedForGood = (status?: number): boolean =>
  status !== undefined &&
  status >= 400 &&
  status < 500 &&
  !PASSING_REFUSALS.has(status);

interface UnsentSuggestions {
  /** The one being typed. */
  typing?: CreateInlineReview;
  /** The new block being written. */
  block?: CreateInlineReview;
  /** Finished ones the server has not confirmed. */
  finished: CreateInlineReview[];
}

const isSame = (left: CreateInlineReview, right: CreateInlineReview) =>
  JSON.stringify(left) === JSON.stringify(right);

/** Suggestions that only this browser has, for one article and person. */
export const createUnsentSuggestions = (userId: string, articleId: string) => {
  const key = `${STORAGE_KEY_PREFIX}${userId}-${articleId}`;

  const read = (): UnsentSuggestions => {
    const stored = localStorage.getItem(key);

    return stored
      ? (JSON.parse(stored) as UnsentSuggestions)
      : { finished: [] };
  };

  const write = (suggestions: UnsentSuggestions) => {
    const { typing, block, finished } = suggestions;
    if (typing || block || finished.length > 0) {
      storeLocally(key, JSON.stringify(suggestions));
    } else {
      localStorage.removeItem(key);
    }
  };

  const remove = (request: CreateInlineReview) => {
    const stored = read();
    write({
      ...stored,
      finished: stored.finished.filter((other) => !isSame(other, request)),
    });
  };

  return {
    getFinished: () => read().finished,
    setTyping: (typing?: CreateInlineReview) => write({ ...read(), typing }),
    setBlock: (block?: CreateInlineReview) => write({ ...read(), block }),
    finish: (request: CreateInlineReview) => {
      const { block, finished } = read();
      write({ block, finished: [...finished, request] });
    },
    /** What was being written when the page closed counts as finished. */
    finishWriting: () => {
      const { typing, block, finished } = read();
      write({ finished: [...finished, typing ?? [], block ?? []].flat() });
    },
    remove,
  };
};
