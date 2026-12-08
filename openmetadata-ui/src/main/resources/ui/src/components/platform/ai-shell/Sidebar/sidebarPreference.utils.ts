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

import { SIDEBAR_COLLAPSED_STORAGE_KEY } from './appModeSidebar.constants';

const readPersisted = (key: string): boolean | null => {
  try {
    const stored = localStorage.getItem(key);

    return stored === null ? null : stored === 'true';
  } catch {
    return null;
  }
};

export const persistSidebarPreference = (key: string, value: boolean): void => {
  try {
    localStorage.setItem(key, String(value));
  } catch {
    // ignore storage errors (e.g. private mode quota)
  }
};

/**
 * Whether the top-level main nav was last left collapsed (saved by its
 * collapse button). Defaults to expanded.
 */
export const readMainCollapsedPreference = (): boolean =>
  readPersisted(SIDEBAR_COLLAPSED_STORAGE_KEY) ?? false;
