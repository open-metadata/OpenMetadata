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
import test from 'node:test';
import {
  checkBannedReach,
  checkRouteBudgets,
  formatChain,
  importChain,
  largestImportCycle,
  routeChunks,
  routeCost,
} from './bundle-route-budget.mjs';

const EDITOR = 'node_modules/@tiptap/core/dist/index.js';
const EDITOR_DEP = 'node_modules/@tiptap/core/dist/schema.js';

// entry.js → shell.js is the startup bundle. Both pages import the shell; the
// article page also imports the editor chunk, through a barrel.
const graph = {
  bootFiles: ['assets/entry.js', 'assets/shell.js'],
  pages: [
    { module: 'src/pages/ArticlePage.tsx', file: 'assets/article.js' },
    { module: 'src/pages/UserPage.tsx', file: 'assets/user.js' },
  ],
  chunks: {
    'assets/entry.js': {
      bytes: 1000,
      imports: ['assets/shell.js'],
      modules: ['index.html'],
    },
    'assets/shell.js': { bytes: 500, imports: [], modules: ['src/App.tsx'] },
    'assets/article.js': {
      bytes: 100,
      imports: ['assets/shell.js', 'assets/editor.js'],
      modules: ['src/pages/ArticlePage.tsx', 'src/components/index.ts'],
    },
    'assets/editor.js': {
      bytes: 3000,
      imports: [],
      modules: ['src/components/Editor.tsx', EDITOR, EDITOR_DEP],
    },
    'assets/user.js': {
      bytes: 50,
      imports: ['assets/shell.js'],
      modules: ['src/pages/UserPage.tsx'],
    },
  },
  modules: {
    'src/pages/ArticlePage.tsx': ['src/App.tsx', 'src/components/index.ts'],
    'src/components/index.ts': ['src/components/Editor.tsx'],
    'src/components/Editor.tsx': [EDITOR],
    [EDITOR]: [EDITOR_DEP],
    'src/pages/UserPage.tsx': ['src/App.tsx'],
  },
};

// The user page starts importing the article page's barrel.
const regressed = {
  ...graph,
  chunks: {
    ...graph.chunks,
    'assets/user.js': {
      ...graph.chunks['assets/user.js'],
      imports: ['assets/shell.js', 'assets/editor.js'],
    },
  },
  modules: {
    ...graph.modules,
    'src/pages/UserPage.tsx': ['src/App.tsx', 'src/components/index.ts'],
  },
};

const EDITOR_RULE = {
  editor: {
    match: 'node_modules/@tiptap/',
    allowed: ['src/pages/ArticlePage.tsx'],
  },
};

test('a route costs its static chunk closure minus the startup bundle', () => {
  assert.deepEqual(routeCost(graph, 'assets/article.js'), {
    files: ['assets/article.js', 'assets/editor.js'],
    bytes: 3100,
  });
  assert.deepEqual(routeCost(graph, 'assets/user.js'), {
    files: ['assets/user.js'],
    bytes: 50,
  });
});

test('an import of a chunk that was never written counts nothing', () => {
  // A CSS-only chunk Vite removed after the import list was taken.
  const withDroppedChunk = {
    ...graph,
    chunks: {
      ...graph.chunks,
      'assets/user.js': {
        ...graph.chunks['assets/user.js'],
        imports: ['assets/shell.js', 'assets/user-styles.js'],
      },
    },
  };

  assert.deepEqual(routeCost(withDroppedChunk, 'assets/user.js'), {
    files: ['assets/user.js'],
    bytes: 50,
  });
});

test('the import chain is the shortest static path, or undefined', () => {
  const modules = {
    a: ['b', 'c'],
    b: ['d'],
    d: ['target'],
    c: ['target'],
  };

  assert.deepEqual(
    importChain(modules, 'a', (id) => id === 'target'),
    ['a', 'c', 'target']
  );
  assert.equal(
    importChain(modules, 'b', (id) => id === 'c'),
    undefined
  );
});

test('a route within its budget passes and is reported', () => {
  const { report, failures } = checkRouteBudgets(graph, {
    'src/pages/UserPage.tsx': 50,
  });

  assert.deepEqual(failures, []);
  assert.match(report[0], /UserPage.tsx: 1 chunks, 50 bytes .* \(budget 50\)/);
});

test('a route over budget names the chunk and the chain that pulled it in', () => {
  const { failures } = checkRouteBudgets(regressed, {
    'src/pages/UserPage.tsx': 50,
    'src/pages/GonePage.tsx': 1,
  });

  assert.equal(failures.length, 2);
  assert.match(failures[0], /UserPage.tsx loads 3050 bytes .*maximum 50/);
  assert.match(
    failures[0],
    /assets\/editor.js \(3 KiB\), via\n\s+src\/pages\/UserPage.tsx\n\s+→ src\/components\/index.ts\n\s+→ src\/components\/Editor.tsx$/m
  );
  assert.match(failures[1], /GonePage.tsx is no longer a lazy route chunk/);
});

test('an allowlisted page may reach a banned library', () => {
  assert.deepEqual(checkBannedReach(graph, EDITOR_RULE), []);
});

test('any other page reaching it fails with the chain, collapsed per package', () => {
  const failures = checkBannedReach(regressed, EDITOR_RULE);

  assert.equal(failures.length, 1);
  assert.match(
    failures[0],
    /^src\/pages\/UserPage.tsx statically loads editor/
  );
  assert.ok(
    failures[0].endsWith(
      'src/pages/UserPage.tsx\n      → src/components/index.ts\n      → src/components/Editor.tsx\n      → @tiptap/core'
    ),
    failures[0]
  );
});

test('an allowlist entry that no longer reaches the library fails', () => {
  const failures = checkBannedReach(graph, {
    editor: {
      match: 'node_modules/@tiptap/',
      allowed: ['src/pages/ArticlePage.tsx', 'src/pages/UserPage.tsx'],
    },
  });

  assert.deepEqual(failures, [
    'src/pages/UserPage.tsx no longer statically loads editor; remove it from that allowlist so it cannot come back unnoticed',
  ]);
});

test('a banned library in the startup bundle fails once, for the bundle', () => {
  const failures = checkBannedReach(graph, {
    app: { match: 'src/App.tsx', allowed: [] },
  });

  assert.deepEqual(failures, ['app (src/App.tsx) is in the startup bundle']);
});

test('a chunk reached only through chunk grouping says so instead of a chain', () => {
  assert.match(
    formatChain(undefined),
    /^\(no static import path: chunk grouping placed it in a chunk the page imports/
  );
});

// AI mode: lazy chunks mounted by a `*.module.tsx` file or the ai-shell count
// as routes; other lazy components, and pages already listed, do not add one.
const withAppMode = {
  ...regressed,
  pages: [graph.pages[0]],
  lazyEntries: [
    {
      module: 'src/components/discovery/Space.tsx',
      file: 'assets/user.js',
      importers: ['src/components/platform/ai-shell/AppShell.tsx'],
    },
    {
      module: 'src/components/integration/Connections.tsx',
      file: 'assets/shell.js',
      importers: [
        'src/components/AppRouter/AuthenticatedAppRouter.tsx',
        'src/components/integration/connections.module.tsx',
      ],
    },
    {
      module: 'src/components/Editor.tsx',
      file: 'assets/editor.js',
      importers: ['src/components/index.ts'],
    },
    {
      module: 'src/pages/ArticlePage.tsx',
      file: 'assets/article.js',
      importers: ['src/components/discovery/context.module.tsx'],
    },
  ],
};

test('AI-mode module and ai-shell lazy chunks are route chunks', () => {
  assert.deepEqual(
    routeChunks(withAppMode).map(({ module }) => module),
    [
      'src/pages/ArticlePage.tsx',
      'src/components/discovery/Space.tsx',
      'src/components/integration/Connections.tsx',
    ]
  );
});

test('both checks cover an AI-mode route chunk', () => {
  const reach = checkBannedReach(withAppMode, EDITOR_RULE);
  const { failures } = checkRouteBudgets(withAppMode, {
    'src/components/discovery/Space.tsx': 50,
  });

  assert.equal(reach.length, 1);
  assert.match(
    reach[0],
    /^src\/components\/discovery\/Space.tsx statically loads editor/
  );
  assert.match(failures[0], /Space.tsx loads 3050 bytes .*maximum 50/);
});

test('the largest import cycle counts lazy edges as well as static ones', () => {
  const graph = {
    modules: {
      'src/a.ts': ['src/b.ts'],
      'src/b.ts': ['src/c.ts'],
      'src/d.ts': ['src/e.ts'],
      'src/e.ts': ['src/d.ts'],
    },
    // c lazily imports a, closing a three-module cycle larger than d <-> e.
    lazyModules: { 'src/c.ts': ['src/a.ts'] },
  };

  assert.deepEqual(largestImportCycle(graph), [
    'src/a.ts',
    'src/b.ts',
    'src/c.ts',
  ]);
});

test('the import cycle ignores packages and is empty without one', () => {
  const graph = {
    modules: {
      'src/a.ts': ['node_modules/lib/index.js'],
      'node_modules/lib/index.js': ['src/a.ts'],
      'src/b.ts': ['src/c.ts'],
    },
  };

  assert.deepEqual(largestImportCycle(graph), []);
});

test('a graph written before lazy edges were recorded counts static cycles', () => {
  const graph = {
    modules: { 'src/a.ts': ['src/b.ts'], 'src/b.ts': ['src/a.ts'] },
  };

  assert.deepEqual(largestImportCycle(graph), ['src/a.ts', 'src/b.ts']);
});

test('a long import chain does not overflow the stack', () => {
  const size = 50000;
  const modules = {};
  for (let i = 0; i < size; i++) {
    modules[`src/m${i}.ts`] = [`src/m${(i + 1) % size}.ts`];
  }

  assert.equal(largestImportCycle({ modules }).length, size);
});
