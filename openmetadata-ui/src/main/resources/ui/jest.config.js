/*
 *  Copyright 2022 Collate.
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

module.exports = {
  // Project name
  displayName: '@openmetadata',

  // Performance optimizations
  maxWorkers: '50%', // Use half of available CPU cores
  cache: true,
  cacheDirectory: './node_modules/.cache/jest',

  // Removed globals for Jest 29+ compatibility

  // Working directory
  roots: ['<rootDir>/src'],

  // Test files
  testMatch: ['<rootDir>/src/**/*.test.{ts,tsx,js,jsx}'], // All test files in subdirectories under /src
  // UI integration tests run in a real browser under Vitest (vitest.browser.config.ts).
  testPathIgnorePatterns: [
    '/node_modules/',
    '\\.browser\\.test\\.',
    '<rootDir>/src/test/browser/',
  ],

  // Test coverage
  coverageDirectory: '<rootDir>/src/test/unit/coverage',
  collectCoverageFrom: [
    '<rootDir>/src/**/*.{ts,tsx,js,jsx}', // All files in subdirectories under src/app
    '!<rootDir>/src/*', // Exclude files directly under src/app
  ],
  coveragePathIgnorePatterns: [
    '<rootDir>/src/@types/*',
    '<rootDir>/src/interface/*',
    '<rootDir>/src/generated/*',
    '<rootDir>/src/enums/*',
  ],

  // SWC only transpiles TS/TSX, as ts-jest already did under tsconfig's
  // isolatedModules, but faster. Jest never type-checks: `yarn tsc:check` does.
  transform: {
    '^.+\\.(ts|tsx)$': [
      '@swc/jest',
      {
        jsc: {
          parser: { syntax: 'typescript', tsx: true },
          target: 'es2020',
          transform: {
            react: { runtime: 'automatic' },
            // tsconfig targets es6, where TypeScript assigns class fields in
            // the constructor; keep that so *ClassBase overrides behave as
            // they do in the app.
            useDefineForClassFields: false,
          },
        },
        module: { type: 'commonjs' },
      },
    ],
    '^.+\\.(js|jsx)$': 'babel-jest',
  },

  setupFilesAfterEnv: ['./src/setupTests.js'],
  clearMocks: true,
  moduleNameMapper: {
    // Mock `*.assets.ts` wrappers around `import.meta.glob(...)` — Vite-only
    // syntax the CJS Jest transform cannot parse. The stub returns `{}` for empty-map
    // consumers; `applicationSchemaLoaders` gets real loaders backed by
    // `require()` so ApplicationsClassBase tests see the on-disk JSON.
    '\\.assets$': '<rootDir>/src/test/unit/mocks/glob.mock.js',
    // Test shim for `loadConnectionSchema` — the real impl uses `fetch()`,
    // unavailable in jsdom. This mock reads from `public/jsons/...` on disk
    // synchronously via `require()` so tests get identical schema payloads
    // without network calls.
    '/loadConnectionSchema$':
      '<rootDir>/src/test/unit/mocks/loadConnectionSchema.mock.js',
    // ui-core-components keeps its own react-aria copy under a link: install,
    // so a bare import resolves differently inside the package than it does in
    // the app. Vite already dedupes these for the build; without the same
    // mapping here, jest loads two copies and context lookups across the
    // boundary miss — column resizing throws "Wrap your <Table> in a
    // <ResizableTableContainer>" even though the container is right there.
    '^(react-aria-components|react-aria|react-stately|@react-aria/utils|@react-stately/utils)$':
      '<rootDir>/node_modules/$1',
    // The charts entry loads ESM echarts/core; app tests use a props-capturing
    // stand-in instead (see the mock for how to read the props).
    '^@openmetadata/ui-core-components/charts$':
      '<rootDir>/src/test/unit/mocks/coreCharts.mock.tsx',
    '\\.svg': '<rootDir>/src/test/unit/mocks/svg.mock.js', // Mock SVG imports
    '\\.(scss)$': 'identity-obj-proxy', // Mock style imports
    '\\.(jpg|JPG|gif|GIF|png|PNG|webp|WEBP|mp4|MP4|webm|WEBM|less|LESS|css|CSS)$':
      '<rootDir>/src/test/unit/mocks/file.mock.js',
    // fix vendors.map error
    '^<rootDir>/src/.*\\.json$': '<rootDir>/src/test/unit/mocks/json.mock.js',
    '@github/g-emoji-element': '<rootDir>/src/test/unit/mocks/gemoji.mock.js',
    'quilljs-markdown': '<rootDir>/src/test/unit/mocks/gemoji.mock.js',
    '@azure/msal-browser':
      '<rootDir>/node_modules/@azure/msal-browser/lib/msal-browser.cjs',
    '@azure/msal-react':
      '<rootDir>/node_modules/@azure/msal-react/dist/index.js',
    '^axios$': '<rootDir>/node_modules/axios/dist/node/axios.cjs',
    '@melloware/react-logviewer':
      '<rootDir>/node_modules/@melloware/react-logviewer/dist/cjs/index.js',
    // Vite builds `?worker` imports; jsdom has no Worker, so ELKWorker falls
    // back to elkjs's in-thread worker there.
    '/ELKLayout\\.worker\\?worker$':
      '<rootDir>/src/test/unit/mocks/elkLayoutWorker.mock.js',
    '^.*/Lineage/Layout/ELKUtil/ELKUtil$':
      '<rootDir>/src/test/unit/mocks/elkLayout.mock.js',
    '^.*/AppRouter/withSuspenseFallback$':
      '<rootDir>/src/test/unit/mocks/withSuspenseFallback.mock.tsx',
    // `src/utils/isPlaywrightBuild.ts` reads `import.meta.env.PW_E2E_BUILD`,
    // which the CJS Jest transform cannot parse. Redirect
    // every consumer through the stub so the syntax stays out of the tree
    // Jest walks. See the stub for how to flip the flag per-test.
    '^.*/utils/isPlaywrightBuild$':
      '<rootDir>/src/test/unit/mocks/isPlaywrightBuild.mock.ts',
    // Force every `require('react')` / `require('react-dom')` to resolve to the consumer's
    // copy. The `openmetadata-ui-core-components` package has its own `node_modules/react`
    // (for its own dev/test) — without these mappings the CJS bundle loaded from
    // `dist/*.cjs.js` resolves React from the core-components tree, producing a second React
    // instance with a null hooks dispatcher and the classic "Invalid hook call ... reading
    // 'useContext'" TypeError.
    '^react$': '<rootDir>/node_modules/react',
    '^react-dom$': '<rootDir>/node_modules/react-dom',
    '^react/(.*)$': '<rootDir>/node_modules/react/$1',
    '^react-dom/(.*)$': '<rootDir>/node_modules/react-dom/$1',
  },
  transformIgnorePatterns: [
    'node_modules/(?!(@azure/msal-react|react-dnd|react-dnd-html5-backend|dnd-core|@react-dnd/invariant|@react-dnd/asap|@react-dnd/shallowequal|@melloware/react-logviewer|@openmetadata/ui-core-components|nanoid|@rjsf/core|@rjsf/utils|@rjsf/validator-ajv8|uuid|elkjs|react-markdown|remark-.*|rehype-.*|unified|unist-util-.*|vfile.*|mdast-util-.*|micromark.*|hast-util-.*|property-information|space-separated-tokens|comma-separated-tokens|style-to-.*|html-url-attributes|decode-named-character-reference|character-entities.*|bail|is-plain-obj|trough|devlop|trim-lines|ccount|longest-streak|zwitch|markdown-table|escape-string-regexp|estree-util-is-identifier-name|htmlparser2|domhandler|domelementtype|domutils|dom-serializer|entities|fetch-sse-kit))',
  ],

  // Test Environment
  testEnvironment: 'jsdom',

  // use fake timers
  fakeTimers: {
    enableGlobally: true,
  },

  moduleDirectories: ['node_modules', 'src'],

  reporters: [
    'default',
    [
      'jest-junit',
      {
        outputDirectory: '../../../../target/test-reports',
        outputName: 'jest-junit.xml',
        classNameTemplate: '{classname}',
        titleTemplate: '{title}',
        ancestorSeparator: ' › ',
        usePathForSuiteName: 'true',
      },
    ],
  ],
};
