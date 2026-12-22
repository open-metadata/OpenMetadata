#!/usr/bin/env node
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
// Writes the GitHub-shortcode → emoji map the markdown renderer uses. emojibase
// ships it as two files (~250 KiB) that every page rendering a description
// would otherwise load; the resolved map is ~36 KiB. Re-run after bumping
// emojibase-data (`yarn emoji:generate`); scripts/emoji-shortcodes.test.mjs fails while
// the committed map is stale.
import { writeFileSync } from 'node:fs';
import { buildEmojiShortcodeMap } from './emoji-shortcodes.mjs';

writeFileSync(
  new URL('../src/constants/common/emojiShortcodes.json', import.meta.url),
  `${JSON.stringify(buildEmojiShortcodeMap(), null, 2)}\n`
);
