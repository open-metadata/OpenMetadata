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

import { LocalText, LocalTextStore } from './draftSync.types';

const STORAGE_KEY_PREFIX = 'om-article-text-';

/** Stores a text in this browser. Its room is limited, and a failure must not stop the save. */
export const storeLocally = (key: string, value: string): boolean => {
  try {
    localStorage.setItem(key, value);

    return true;
  } catch {
    return false;
  }
};

/**
 * Unsent article text in this browser, one entry per article and person. It is apart from the
 * store the classic article page uses, which writes its text straight to the published article.
 */
export const createLocalTextStore = (userId: string): LocalTextStore => {
  const getKey = (entityId: string) =>
    `${STORAGE_KEY_PREFIX}${userId}-${entityId}`;

  return {
    read: (entityId) => {
      const stored = localStorage.getItem(getKey(entityId));

      return stored ? (JSON.parse(stored) as LocalText) : undefined;
    },
    write: (entityId, text) =>
      storeLocally(getKey(entityId), JSON.stringify(text)),
    remove: (entityId) => localStorage.removeItem(getKey(entityId)),
  };
};
