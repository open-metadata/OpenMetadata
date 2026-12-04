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
import classNames from 'classnames';
import { FC } from 'react';

/** A key glyph: symbol keys (⌘, ⌥) are icons, letters and named keys are text. */
export type ShortcutKey = string | FC<{ size?: number }>;

interface ShortcutKeysProps {
  keys: ShortcutKey[];
  className?: string;
}

// Browsers render <kbd> in a monospace font; font-body keeps the letters in the
// app font so they match the icons beside them. Hidden from assistive tech: the
// glyphs read badly ("ctrlaltA"), so the caller names the shortcut in text.
const ShortcutKeys = ({ keys, className }: ShortcutKeysProps) => (
  <kbd
    aria-hidden
    className={classNames(
      'tw:flex tw:items-center tw:gap-0.5 tw:font-body tw:text-[10px] tw:font-medium tw:leading-4 tw:text-fg-quaternary',
      className
    )}>
    {keys.map((Key) =>
      typeof Key === 'string' ? (
        <span key={Key}>{Key}</span>
      ) : (
        <Key key={Key.displayName} size={12} />
      )
    )}
  </kbd>
);

export default ShortcutKeys;
