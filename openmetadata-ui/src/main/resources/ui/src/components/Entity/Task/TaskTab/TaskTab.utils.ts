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
import { diffWords } from 'diff';

/**
 * A word diff only helps while most of the text survives; a rewrite interleaves old and new
 * words into something nobody can read, so it is shown as the whole old and new text instead.
 */
export const isMostlyRewritten = (oldText: string, newText: string) => {
  const longest = Math.max(oldText.length, newText.length);
  const kept = diffWords(oldText, newText)
    .filter((part) => !part.added && !part.removed)
    .reduce((total, part) => total + part.value.length, 0);

  return longest > 0 && kept / longest < 0.5;
};
