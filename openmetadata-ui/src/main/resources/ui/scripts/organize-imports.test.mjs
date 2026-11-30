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
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { toAbsoluteArgs } from './organize-imports.mjs';

const cwd = mkdtempSync(path.join(tmpdir(), 'organize-imports-'));
mkdirSync(path.join(cwd, 'src'));
writeFileSync(path.join(cwd, 'src/a.ts'), '');
writeFileSync(path.join(cwd, 'src/b.ts'), '');

it('resolves existing files and directories against cwd', () => {
  assert.deepEqual(toAbsoluteArgs(['src/a.ts', 'src'], cwd), [
    path.join(cwd, 'src/a.ts'),
    path.join(cwd, 'src'),
  ]);
});

it('expands globs to absolute matches', () => {
  assert.deepEqual(toAbsoluteArgs(['src/*.ts'], cwd).sort(), [
    path.join(cwd, 'src/a.ts'),
    path.join(cwd, 'src/b.ts'),
  ]);
});

it('keeps flags and unmatched patterns as given', () => {
  assert.deepEqual(toAbsoluteArgs(['--list-different', 'nope/*.ts'], cwd), [
    '--list-different',
    'nope/*.ts',
  ]);
});

// Regression for #39250: relative paths crashed organize-imports-cli 1.x when
// the files pull in the linked ui-core-components icons.
it('organizes relative files that import core icons without crashing', () => {
  const uiRoot = path.resolve(
    path.dirname(fileURLToPath(import.meta.url)),
    '..'
  );
  const output = execFileSync(
    process.execPath,
    [
      'scripts/organize-imports.mjs',
      '--list-different',
      'src/components/BlockEditor/Extensions/image/ImageClassBase.ts',
      'src/utils/StringUtils.ts',
    ],
    { cwd: uiRoot, encoding: 'utf8', stdio: 'pipe' }
  );

  assert.doesNotMatch(output, /sourceFile/);
});
