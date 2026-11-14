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

import { isAppleDevice } from '@react-aria/utils';
import { TFunction } from 'i18next';

export type ShortcutAction = 'undo' | 'redo' | 'delete';

const SHORTCUTS: Record<ShortcutAction, { apple: string; other: string }> = {
  undo: { apple: '⌘Z', other: 'Ctrl+Z' },
  redo: { apple: '⇧⌘Z', other: 'Ctrl+Shift+Z' },
  delete: { apple: '⌫', other: 'Del' },
};

/** "Undo (⌘Z)": the tooltip text of a control the keyboard also reaches, in the platform's own keys. */
export const withShortcut = (
  t: TFunction,
  label: string,
  action: ShortcutAction
) =>
  t('label.with-shortcut', {
    label,
    shortcut: SHORTCUTS[action][isAppleDevice() ? 'apple' : 'other'],
  });
