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
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { buildEmojiShortcodeMap } from './emoji-shortcodes.mjs';

test('the committed emoji shortcode map matches emojibase-data', () => {
  const committed = JSON.parse(
    readFileSync(
      new URL('../src/constants/common/emojiShortcodes.json', import.meta.url),
      'utf8'
    )
  );

  assert.deepEqual(
    committed,
    buildEmojiShortcodeMap(),
    'Stale map: run `yarn emoji:generate` after bumping emojibase-data.'
  );
});

test('text-default characters resolve to their emoji presentation', () => {
  const map = buildEmojiShortcodeMap();

  // U+2764 renders as text without the U+FE0F variation selector.
  assert.equal(map.heart, '❤️');
  assert.equal(map['+1'], '\u{1F44D}');
});
