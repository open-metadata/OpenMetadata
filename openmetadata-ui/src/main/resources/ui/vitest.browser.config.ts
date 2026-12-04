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

/**
 * POC: UI integration tests (Vitest Browser Mode + MSW).
 *
 * - Runs `*.browser.test.tsx` files in a real Chromium via Playwright.
 * - Reuses the app's own Vite config (aliases, svgr, tailwind, react-swc) so
 *   components render exactly as they do in the product.
 * - No backend: the network is mocked with MSW (see src/test/browser/msw.ts).
 *
 *   yarn test:ui            # headless run
 *   yarn test:ui --ui       # Vitest UI: watch tests + see the rendered page live
 *   yarn test:ui:coverage   # istanbul coverage, merged with Jest's in CI
 */
import { playwright } from '@vitest/browser-playwright';
import { appendFileSync, mkdirSync, readFileSync } from 'fs';
import { join, relative } from 'path';
import type { BrowserCommand } from 'vitest/node';
import { defineConfig, mergeConfig, type Plugin } from 'vitest/config';
import appViteConfig from './vite.config';

/** Serve MSW's service worker at the site root without adding it to `public/`. */
const mswServiceWorker = (): Plugin => {
  const workerPath = require.resolve('msw/mockServiceWorker.js', {
    paths: [__dirname],
  });

  return {
    name: 'om-msw-service-worker',
    configureServer(server) {
      server.middlewares.use('/mockServiceWorker.js', (_req, res) => {
        res.setHeader('Content-Type', 'application/javascript');
        res.end(readFileSync(workerPath));
      });
    },
  };
};

const headless = process.env.HEADED !== 'true';

// Set on a full run (the merge queue's feeds PRs): each test file records the source files it executed
// (src/test/browser/impact.ts). PRs select tests from the merged map
// (scripts/select-browser-tests.mjs).
const impactDir = process.env.BROWSER_IMPACT_DIR;

const recordImpact: BrowserCommand<[used: string[]]> = (ctx, used) => {
  if (!impactDir || !ctx.testPath) {
    return;
  }
  mkdirSync(impactDir, { recursive: true });
  const test = relative(__dirname, ctx.testPath);
  const files = used.map((path) => relative(__dirname, path));
  appendFileSync(
    join(impactDir, `${process.pid}.jsonl`),
    `${JSON.stringify({ test, used: files })}\n`
  );
};

/**
 * Console output that is library noise in tests, not a signal about them.
 * Counts are from one CI shard.
 */
const CONSOLE_NOISE = [
  // React Aria accessibility hints (~35,800): labels and headings the
  // components get from context the tests do not render.
  /If you do not provide a visible label, you must specify an aria-label/,
  /If a Dialog does not contain a <Heading slot="title">/,
  /A dialog must have a title for accessibility/,
  /<Focusable> child must have an interactive ARIA role/,
  /Draggable items in a Table must contain a <Button slot="drag">/,
  // tiptap registers its core nodes once per editor instance (~700).
  /\[tiptap warn\]: Duplicate extension names found/,
  // Display text used as a translation key (~2,000).
  /i18next: key not found/,
  // The docs side panel resolves markdown URLs against the test runner.
  /Error while fetching markdown file, using default baseURL/,
];

export default defineConfig(async (env) => {
  const base =
    typeof appViteConfig === 'function'
      ? await appViteConfig({ ...env, mode: 'test' })
      : appViteConfig;

  return mergeConfig(
    {
      ...base,
      // The app server's proxy/HTML transforms are irrelevant under test.
      server: { fs: { strict: false } },
      build: undefined,
    },
    {
      plugins: [mswServiceWorker()],
      // Read by src/test/browser/timeouts.ts: a suite's own time limit
      // doubles under --coverage, as the CLI --testTimeout does.
      define: {
        __BROWSER_TEST_TIME_SCALE__: JSON.stringify(
          process.argv.includes('--coverage') ? 2 : 1
        ),
        __BROWSER_IMPACT__: JSON.stringify(Boolean(impactDir)),
      },
      optimizeDeps: {
        include: [
          // Bundled together so msw and msw/browser share one copy of msw's
          // core: a `ws.link` handler from a second copy fails the worker's
          // symbol checks.
          'msw',
          'msw/browser',
          'vite-plugin-node-polyfills/shims/process',
          'vite-plugin-node-polyfills/shims/buffer',
          'vitest-browser-react',
          'react',
          'react-dom',
          'react-dom/client',
          'antd',
          'lodash-es',
        ],
      },
      test: {
        name: 'ui-integration',
        include: ['src/**/*.browser.test.{ts,tsx}'],
        setupFiles: ['src/test/browser/setup.ts'],
        // With isolate:false the first test to open a page in a worker loads
        // that page's module graph; on a busy CI runner that alone has taken
        // >15 s. test:ui:coverage raises this to 45 s for istanbul's overhead.
        testTimeout: 30_000,
        // Drop library warnings that say nothing about the test (tens of
        // thousands of lines per CI shard); everything else, including a
        // test's own logs and React's real warnings, still prints.
        onConsoleLog: (log) => !CONSOLE_NOISE.some((noise) => noise.test(log)),
        // expect.poll / expect.element default to 1 s, which a page's write
        // round trip can exceed on a busy runner; a condition that never comes
        // true still fails, just not early.
        expect: { poll: { timeout: 10_000 } },
        // Reuse each worker's page across files: the app's module graph loads
        // once per worker instead of once per file (~10 s each). Tests stay
        // independent through setup.ts (unmount, handler reset, URL and
        // localStorage reset); CI's shuffled stability runs guard against
        // order-dependent leaks.
        isolate: false,
        browser: {
          enabled: true,
          headless,
          provider: playwright({
            launchOptions: process.env.PW_CHROMIUM_PATH
              ? { executablePath: process.env.PW_CHROMIUM_PATH }
              : {},
          }),
          instances: [{ browser: 'chromium' }],
          commands: { recordImpact },
          viewport: { width: 1440, height: 900 },
          screenshotFailures: true,
          // Visual regression: baselines live next to the test file.
          expect: {
            toMatchScreenshot: {
              comparatorName: 'pixelmatch',
              comparatorOptions: { allowedMismatchedPixelRatio: 0.01 },
            },
          },
        },
        coverage: {
          provider: 'istanbul',
          // A failing test must not drop the whole report.
          reportOnFailure: true,
          // Report only files the browser actually loaded. The nightly
          // SonarCloud scan reads lcov.info alongside Jest's.
          exclude: [
            'src/**/*.test.*',
            'src/test/**',
            'src/**/*.mock.*',
            'src/**/mocks/**',
            'src/generated/**',
            'src/@types/**',
            'src/interface/**',
            'src/enums/**',
          ],
          reporter: ['text-summary', 'json', 'json-summary', 'lcov'],
          reportsDirectory: 'src/test/browser/coverage',
        },
      },
    }
  );
});
