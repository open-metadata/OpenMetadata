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
import { FC, SVGProps } from 'react';

/** A key glyph from the core keyboard icon set (KeyboardCommand, KeyboardK, …). */
export type ShortcutKey = FC<SVGProps<SVGSVGElement>>;

interface ShortcutKeysProps {
  keys: ShortcutKey[];
  className?: string;
}

// Every key glyph is drawn on a 20-unit-wide canvas at one scale; the word keys
// (Ctrl, Alt) are just shorter canvases. A fixed width keeps that scale, so all
// letters come out the same size; a fixed height would enlarge the words.
// Hidden from assistive tech; the caller names the shortcut in text.
const ShortcutKeys = ({ keys, className }: ShortcutKeysProps) => (
  <kbd
    aria-hidden
    className={classNames(
      'tw:flex tw:items-center tw:gap-0.5 tw:text-fg-quaternary',
      className
    )}>
    {keys.map((Key) => (
      <Key height={undefined} key={Key.displayName} width={12} />
    ))}
  </kbd>
);

export default ShortcutKeys;
