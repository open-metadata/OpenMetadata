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
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);

/**
 * Resolves emojibase's GitHub shortcodes to the emoji they render, using the
 * fully qualified sequence so text-default characters render as emoji.
 */
export const buildEmojiShortcodeMap = () => {
  const shortcodes = require('emojibase-data/en/shortcodes/github.json');
  const variants = require('emojibase-data/meta/hexcodes.json');
  const map = {};

  for (const [hexcode, names] of Object.entries(shortcodes)) {
    const fullyQualified = Object.entries(variants[hexcode] ?? {}).find(
      ([, qualification]) => qualification === 0
    )?.[0];
    const emoji = String.fromCodePoint(
      ...(fullyQualified ?? hexcode)
        .split('-')
        .map((value) => parseInt(value, 16))
    );
    for (const name of typeof names === 'string' ? [names] : names) {
      map[name] = emoji;
    }
  }

  return map;
};
