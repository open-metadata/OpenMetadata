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

// Colour only: the global `.diff-added` / `.diff-removed` classes also set a 14px regular font,
// which grows the text inside small badges and drops the weight of bold SLA values.
export const DIFF_TEXT_CLASS = {
  added: 'tw:text-utility-success-700',
  removed: 'tw:text-utility-error-700 tw:line-through',
} as const;
