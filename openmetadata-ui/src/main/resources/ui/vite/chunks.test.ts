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
import { describe, it } from 'node:test';
import {
  createAppShellChunk,
  createChunkClassifier,
  type ModuleGraph,
} from './chunks.ts';

// index.html -> main.tsx -> App -> { shared, appOnly }; silent-callback.html ->
// silent.ts -> shared; App lazy-imports Route, which statically imports
// routeOnly. `importers` lists static importers only, as in Rolldown.
const MODULES: Record<string, { importers: string[]; isEntry: boolean }> = {
  '/ui/index.html': { importers: [], isEntry: true },
  '/ui/silent-callback.html': { importers: [], isEntry: true },
  '/ui/main.tsx': { importers: ['/ui/index.html'], isEntry: false },
  '/ui/silent.ts': { importers: ['/ui/silent-callback.html'], isEntry: false },
  '/ui/App.tsx': { importers: ['/ui/main.tsx'], isEntry: false },
  '/ui/appOnly.ts': { importers: ['/ui/App.tsx'], isEntry: false },
  '/ui/shared.ts': {
    importers: ['/ui/App.tsx', '/ui/silent.ts'],
    isEntry: false,
  },
  '/ui/Route.tsx': { importers: [], isEntry: false },
  '/ui/routeOnly.ts': { importers: ['/ui/Route.tsx'], isEntry: false },
};
const graph: ModuleGraph = {
  getModuleInfo: (id) =>
    MODULES[id] ? { ...MODULES[id], importedIds: [] } : null,
};

describe('createAppShellChunk', () => {
  const shell = createAppShellChunk();

  it('puts the main entry graph in app-shell', () => {
    assert.equal(shell('/ui/App.tsx', graph), 'app-shell');
    assert.equal(shell('/ui/appOnly.ts', graph), 'app-shell');
  });

  // The silent-refresh iframe must not download the whole shell.
  it('puts modules /silent-callback also reaches in app-auth-shared', () => {
    assert.equal(shell('/ui/shared.ts', graph), 'app-auth-shared');
  });

  // An entry chunk left empty is dropped, so entries and their direct
  // imports stay in the entry chunk.
  it('leaves entries and their direct imports out', () => {
    assert.equal(shell('/ui/index.html', graph), undefined);
    assert.equal(shell('/ui/main.tsx', graph), undefined);
    assert.equal(shell('/ui/silent.ts', graph), undefined);
  });

  it('leaves modules only a lazy route reaches out', () => {
    assert.equal(shell('/ui/Route.tsx', graph), undefined);
    assert.equal(shell('/ui/routeOnly.ts', graph), undefined);
  });
});

describe('createChunkClassifier', () => {
  it('uses the shell rule for app code', () => {
    const classify = createChunkClassifier({ isPlaywrightBundle: false });

    assert.equal(classify('/ui/App.tsx', graph), 'app-shell');
    assert.equal(classify('/ui/shared.ts', graph), 'app-auth-shared');
  });

  it('builds no shell chunk for the Playwright bundle', () => {
    const classify = createChunkClassifier({ isPlaywrightBundle: true });

    assert.equal(classify('/ui/App.tsx', graph), undefined);
  });
});
