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

// Eight colours shared by people and agents, each a 100 background with 700 text. In dark mode
// the tint needs an edge to read as a circle, as in the core Avatar palette.
const USER_COLORS = [
  'tw:bg-utility-orange-100 tw:text-utility-orange-700 tw:dark:border tw:dark:border-utility-orange-200',
  'tw:bg-utility-pink-100 tw:text-utility-pink-700 tw:dark:border tw:dark:border-utility-pink-200',
  'tw:bg-utility-indigo-100 tw:text-utility-indigo-700 tw:dark:border tw:dark:border-utility-indigo-200',
  'tw:bg-utility-blue-100 tw:text-utility-blue-700 tw:dark:border tw:dark:border-utility-blue-200',
  'tw:bg-utility-blue-light-100 tw:text-utility-blue-light-700 tw:dark:border tw:dark:border-utility-blue-light-200',
  'tw:bg-utility-purple-100 tw:text-utility-purple-700 tw:dark:border tw:dark:border-utility-purple-200',
  'tw:bg-utility-success-100 tw:text-utility-success-700 tw:dark:border tw:dark:border-utility-success-200',
  'tw:bg-utility-gray-blue-100 tw:text-utility-gray-blue-700 tw:dark:border tw:dark:border-utility-gray-blue-200',
];

// Reserved for deactivated accounts, so they never share a colour with an active user.
export const DEACTIVATED_USER_COLOR =
  'tw:bg-utility-gray-100 tw:text-utility-gray-600 tw:dark:border tw:dark:border-secondary';

/** At most two capitals: the first letters of the first and last word ("Pere Miquel Brull" → "PB"). */
export const getUserInitials = (name: string): string => {
  const words = name.trim().split(/\s+/).filter(Boolean);
  const first = words[0]?.charAt(0) ?? '';
  const last = words.length > 1 ? words[words.length - 1].charAt(0) : '';

  return (first + last).toUpperCase();
};

/** The colour classes for a key, so the same user keeps one colour everywhere. */
export const getUserColorClasses = (key: string): string => {
  let hash = 0;
  for (let i = 0; i < key.length; i++) {
    hash = (hash * 31 + key.charCodeAt(i)) | 0;
  }

  return USER_COLORS[Math.abs(hash) % USER_COLORS.length];
};
