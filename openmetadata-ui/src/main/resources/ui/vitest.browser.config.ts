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
import {
  BaseSequencer,
  type BrowserCommand,
  type TestSpecification,
} from 'vitest/node';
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

// Vitest's own --shard splits by file count in hash order, which gave one CI
// runner 3,100 s of tests and another 1,770 s. This packs files by their last
// measured duration instead (longest first, onto the least-loaded shard); a file
// with no figure yet counts as the median. Every shard computes the same plan.
class DurationSequencer extends BaseSequencer {
  async shard(files: TestSpecification[]) {
    const { root, shard } = this.ctx.config;
    const { index, count } = shard ?? { index: 1, count: 1 };
    const seconds: Record<string, number> = JSON.parse(
      readFileSync(
        join(__dirname, 'scripts/browser-test-durations.json'),
        'utf8'
      )
    );
    const known = Object.values(seconds).sort((a, b) => a - b);
    const fallback = known[Math.floor(known.length / 2)] ?? 1;
    const load = new Array<number>(count).fill(0);
    const mine: TestSpecification[] = [];

    files
      .map((spec) => {
        const path = relative(root, spec.moduleId);

        return { spec, path, weight: seconds[path] ?? fallback };
      })
      .sort((a, b) => b.weight - a.weight || (a.path < b.path ? -1 : 1))
      .forEach(({ spec, weight }) => {
        const target = load.indexOf(Math.min(...load));
        load[target] += weight;
        if (target === index - 1) {
          mine.push(spec);
        }
      });

    return mine;
  }
}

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
        sequence: { sequencer: DurationSequencer },
        browser: {
          enabled: true,
          headless,
          provider: playwright({
            // A click whose element never becomes actionable otherwise waits
            // for the test's own limit (300 s under coverage) and reports only
            // "Test timed out". This fails it with Playwright's call log, which
            // names the locator and what it was waiting for. Cold page loads
            // are awaited with expect.element first, so 60 s is generous.
            // ADR:2026-12-04-browser-test-actions-fail-after-60-seconds
            actionTimeout:
              (process.argv.includes('--coverage') ? 2 : 1) * 60_000,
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
