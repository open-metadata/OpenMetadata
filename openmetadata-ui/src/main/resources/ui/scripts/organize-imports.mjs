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

// organize-imports-cli 1.x reuses one TypeScript language service for every
// file and points its current directory at each file's dirname. A relative
// argument makes that directory relative, so TypeScript's document-registry
// keys for files outside this package (the linked ui-core-components dist)
// change from one file to the next, and releasing the previous program
// crashes with "Cannot read properties of undefined (reading 'sourceFile')".
// Handing the CLI absolute paths keeps the keys stable. See #39250.

import { existsSync, globSync } from 'node:fs';
import { createRequire } from 'node:module';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

export const toAbsoluteArgs = (args, cwd = process.cwd()) =>
  args.flatMap((arg) => {
    if (arg.startsWith('--')) {
      return [arg];
    }
    if (existsSync(path.resolve(cwd, arg))) {
      return [path.resolve(cwd, arg)];
    }
    const matches = globSync(arg, { cwd });

    // No match: pass the pattern through so the CLI reports it.
    return matches.length > 0
      ? matches.map((match) => path.resolve(cwd, match))
      : [arg];
  });

const isMain =
  process.argv[1] &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isMain) {
  const require = createRequire(import.meta.url);
  const cli = path.join(
    path.dirname(require.resolve('organize-imports-cli/package.json')),
    'cli.js'
  );
  process.argv = [
    process.argv[0],
    cli,
    ...toAbsoluteArgs(process.argv.slice(2)),
  ];
  await import(pathToFileURL(cli).href);
}
