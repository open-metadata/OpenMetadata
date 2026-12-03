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

import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { brotliCompressSync, constants as zlibConstants } from 'node:zlib';
import {
  checkBannedReach,
  checkRouteBudgets,
  staticClosure,
} from './bundle-route-budget.mjs';

// Ratchets, not knife-edges: each carries a little headroom so one new dynamic import does not
// fail an unrelated PR, while still catching the fragmentation this budget exists to prevent.
//
// Rolldown emits at every dynamic-import boundary and does NOT run Rollup's
// `experimentalMinChunkSize` merger, so the natural chunk count is higher
// than Rollup's post-merge count. After narrowing the `import.meta.glob`
// patterns in ApplicationsClassBase and useImage — which had been over-matching
// hundreds of assets via bare `import(`../assets/...${var}`)` — the reference
// build sits at 1341 emitted / 1164 small (ui-core now ships one module per
// file, so its lazy-only components split per route). Headroom of ~15 % lets a few new
// lazy routes ship without a churn PR; a big regression still fails the gate.
// Main has since grown to 1390; removing the `antd` package and its
// `vendor-antd` chunk brought it back to 1335 emitted / 1154 small.
const MAX_EMITTED_JS_FILES = 1450;
const MAX_SMALL_JS_FILES = 1250;
// Bumped 8 → 9 because sharing `oidcTokenStorage` between `silentCallbackEntry.ts`
// and the main app graph (see the silent-callback iframe fix on this PR) splits
// its subtree — plus `swTokenStorage` and `SwTokenStorageUtils` — into a shared
// chunk that both HTML entries reference via `<link modulepreload>`. That new
// chunk is <1 KB and byte-neutral; only the count went up by one.
const MAX_HTML_BOOTSTRAP_JS_FILES = 9;
// A ratchet, about 2 % above the reference build (902929 bytes). The old
// 1150 KiB ceiling sat ~120 KiB above the real size, which let an ~14 KiB
// regression (every icon moving onto the entry graph) through unnoticed. Lower
// it when the bootstrap shrinks; raising it means something new loads on every
// page, which scripts/bundle-boot-packages.json will also have flagged.
const MAX_HTML_BOOTSTRAP_JS_BROTLI_BYTES = 900 * 1024;
// The /silent-callback iframe runs on every token refresh and should load only
// oidc-client and the token storage it shares with the app (292290 bytes in the
// reference build). A chunk-group change that lets the app shell capture those
// shared modules pulls the whole shell into the iframe; this catches it.
// ADR:2026-11-02-ui-bundle-groups-the-entry-graph-and-isolates-silent-callback
const MAX_SILENT_CALLBACK_JS_BYTES = 320 * 1024;
const MAX_SINGLE_JS_BYTES = 1.75 * 1024 * 1024;
const SMALL_JS_BYTES = 20 * 1024;
// First view of a route: the index.html bootstrap plus the route chunk and its
// static imports, Brotli. The two routes every session hits first.
const ROUTE_FIRST_VIEW_BROTLI_BYTES = {
  'src/pages/LoginPage/SignInPage.tsx': 930 * 1024,
  'src/pages/MyDataPage/MyDataPage.component.tsx': 1040 * 1024,
};
// What opening a key route costs beyond the startup bundle: minified bytes of
// the page chunk's static closure minus the bootstrap's. Ratchets about 7 %
// above the reference build (bytes in each comment), rounded up to 10 KiB.
// Lower one when its route shrinks; a breach lists the route's largest chunks
// and the import chain that reaches each.
// ADR:2026-12-02-ui-routes-carry-a-byte-budget-and-heavy-libraries-a-reach-allowlist
const ROUTE_BEYOND_BOOT_BYTES = {
  // 462117 bytes, 25 chunks.
  'src/pages/MyDataPage/MyDataPage.component.tsx': 490 * 1024,
  // 1982169 bytes, 154 chunks.
  'src/pages/ExplorePage/ExplorePageV1.component.tsx': 2080 * 1024,
  // 1988245 bytes, 220 chunks.
  'src/pages/TableDetailsPageV1/TableDetailsPageV1.tsx': 2080 * 1024,
  // 2232300 bytes, 222 chunks.
  'src/pages/DatabaseDetailsPage/DatabaseDetailsPage.tsx': 2340 * 1024,
  // 3523910 bytes, 293 chunks.
  'src/pages/ServiceDetailsPage/ServiceDetailsPage.tsx': 3690 * 1024,
  // 2679021 bytes, 221 chunks.
  'src/pages/Glossary/GlossaryPage/GlossaryPage.component.tsx': 2800 * 1024,
  // 1572472 bytes, 183 chunks.
  'src/pages/UserPage/UserPage.component.tsx': 1650 * 1024,
  // AI mode. 5359319 bytes, 403 chunks.
  'src/components/discovery/personal-space/PersonalSpaceModal/PersonalSpaceModal.tsx':
    5610 * 1024,
  // AI mode. 3361958 bytes, 259 chunks.
  'src/components/integration/ConnectionServiceDetailsPage/index.tsx':
    3520 * 1024,
  // AI mode. 1070846 bytes, 95 chunks.
  'src/components/integration/ConnectionsPage/ConnectionsPage.tsx': 1120 * 1024,
  // AI mode. 404569 bytes, 41 chunks.
  'src/components/discovery/entity/EntityDetailPage.tsx': 430 * 1024,
};
// Libraries too heavy for any route that does not need them up front: of the
// route chunks (the lazy page chunks under src/pages/ plus the lazy routes
// AI-mode `*.module.tsx` files and the ai-shell mount), only those listed may
// load them through static imports; every other route must reach them behind
// React.lazy / import(). Other lazy components are not checked: many are the
// lazy boundary around the library itself. Measured, so an entry that stops
// matching fails too and the list only shrinks. Entries marked #39560 are
// eagerly imported secondary tabs that it makes lazy; that PR must drop them.
const BANNED_STATIC_REACH = {
  'the rich-text editor (tiptap)': {
    match: 'node_modules/@tiptap/',
    allowed: [
      'src/pages/ContextCenterPage/ContextCenterArticlesPage/ContextCenterArticlesPage.tsx',
    ],
  },
  katex: {
    match: 'node_modules/katex/',
    allowed: [
      'src/pages/ContextCenterPage/ContextCenterArticlesPage/ContextCenterArticlesPage.tsx',
    ],
  },
  'the query builder (@react-awesome-query-builder)': {
    match: 'node_modules/@react-awesome-query-builder/',
    allowed: [
      'src/pages/Configuration/DataAssetRules/DataAssetRulesPage.tsx',
      'src/pages/ContextCenterPage/ContextCenterAIContextPage/ContextCenterAIContextDetailPage.tsx',
      'src/pages/ContextCenterPage/ContextCenterAIContextPage/ContextCenterAIContextPage.tsx',
      'src/pages/CustomizablePage/CustomizablePage.tsx',
      'src/pages/CustomizeDetailsPage/CustomizeDetailsPage.tsx',
      'src/pages/DataInsightPage/DataInsightPage.component.tsx',
      'src/pages/ExplorePage/ExplorePageV1.component.tsx',
      'src/pages/platform/persona/PersonaAppLayoutPage/PersonaAppLayoutPage.tsx',
      'src/pages/WorkflowDefinitions/WorkflowBuilder/WorkflowBuilder.tsx',
      // #39560: the Data asset rules panel of the profile.
      'src/components/discovery/personal-space/PersonalSpaceModal/PersonalSpaceModal.tsx',
    ],
  },
  echarts: {
    match: 'node_modules/echarts/',
    allowed: [
      'src/pages/DataInsightPage/DataInsightPage.component.tsx',
      'src/pages/DataQuality/DataQualityPage.tsx',
      'src/components/observability/IncidentManager/IncidentManagerPage.tsx',
    ],
  },
  'the log viewer (@melloware/react-logviewer)': {
    match: 'node_modules/@melloware/react-logviewer/',
    allowed: [
      // The ingestion-run log modal of the health page.
      'src/pages/OmHealth/OmHealthPage.tsx',
      // Eager secondary tabs: the pipeline tab's ingestion-run log modal.
      // Make that tab lazy in a follow-up.
      'src/pages/TestSuiteDetailsPage/TestSuiteDetailsPage.component.tsx',
      'src/components/observability/TestSuiteDetail/TestSuiteDetail.tsx',
      // #39560: the Agents and Pipelines tabs.
      'src/pages/ServiceDetailsPage/ServiceDetailsPage.tsx',
      'src/pages/ServicesPage/ServicesPage.tsx',
      // #39560: the Agents tab.
      'src/components/integration/ConnectionServiceDetailsPage/index.tsx',
      // #39560: the Applications panel of the profile.
      'src/components/discovery/personal-space/PersonalSpaceModal/PersonalSpaceModal.tsx',
    ],
  },
  // Not bundled at all: the shortcode map is generated into the source tree.
  'emojibase-data': { match: 'node_modules/emojibase-data/', allowed: [] },
};
const scriptDirectory = path.dirname(fileURLToPath(import.meta.url));
// Written by the `bundle-graph-report` plugin (vite/plugins.ts) during `yarn build`.
const bundleGraphPath = path.resolve(
  scriptDirectory,
  '../node_modules/.cache/bundle-graph.json'
);
// Every npm package the index.html bootstrap may contain. Generated from a
// build, then edited by hand: adding a package means it now loads on every
// page, so the reviewer should see why.
const bootPackagesPath = path.join(
  scriptDirectory,
  'bundle-boot-packages.json'
);
const distDirectory = path.resolve(scriptDirectory, '../dist');
const assetsDirectory = path.join(distDirectory, 'assets');
const indexPath = path.join(distDirectory, 'index.html');

if (process.env.PW_E2E_BUNDLE === 'true') {
  console.log(
    'Bundle budget skipped for the separately measured coarse Playwright bundle.'
  );
  process.exit(0);
}

if (!existsSync(assetsDirectory) || !existsSync(indexPath)) {
  throw new Error('Bundle assets are missing. Run `yarn build` first.');
}

const assetNames = readdirSync(assetsDirectory);
const jsFiles = assetNames.filter((fileName) => fileName.endsWith('.js'));
const jsFileSizes = jsFiles.map((fileName) => ({
  fileName,
  size: statSync(path.join(assetsDirectory, fileName)).size,
}));
const smallJsFiles = jsFileSizes.filter(({ size }) => size < SMALL_JS_BYTES);
const largestJsFile = jsFileSizes.reduce((largestFile, currentFile) =>
  currentFile.size > largestFile.size ? currentFile : largestFile
);
const htmlJsFiles = (html) => [
  ...new Set(
    [...html.matchAll(/assets\/([^"']+\.js)/g)].map(([, fileName]) => fileName)
  ),
];
const htmlBootstrapJsFiles = htmlJsFiles(readFileSync(indexPath, 'utf8'));
const silentCallbackPath = path.join(distDirectory, 'silent-callback.html');
const silentCallbackJsBytes = existsSync(silentCallbackPath)
  ? htmlJsFiles(readFileSync(silentCallbackPath, 'utf8')).reduce(
      (totalBytes, fileName) =>
        totalBytes + statSync(path.join(assetsDirectory, fileName)).size,
      0
    )
  : 0;
// Brotli-compress the ~8 bootstrap JS files in-memory rather than reading `.br`
// artifacts. The Vite build no longer runs brotli over every chunk (it added
// 1-3 minutes to every production build); the deployed server/CDN handles
// content-encoding at request time. This script still enforces the bootstrap
// budget because that number gates first-paint size.
const brotliBootstrapOptions = {
  params: {
    [zlibConstants.BROTLI_PARAM_QUALITY]: zlibConstants.BROTLI_MAX_QUALITY,
  },
};
const htmlBootstrapJsBrotliBytes = htmlBootstrapJsFiles.reduce(
  (totalBytes, fileName) => {
    const filePath = path.join(assetsDirectory, fileName);
    if (!existsSync(filePath)) {
      throw new Error(
        `Bundle budget cannot be checked because bootstrap file is missing: ${fileName}. Run \`yarn build\` to regenerate assets.`
      );
    }

    return (
      totalBytes +
      brotliCompressSync(readFileSync(filePath), brotliBootstrapOptions).length
    );
  },
  0
);

const failures = [];

if (jsFiles.length > MAX_EMITTED_JS_FILES) {
  failures.push(
    `emitted ${jsFiles.length} JavaScript files (maximum ${MAX_EMITTED_JS_FILES})`
  );
}
if (smallJsFiles.length > MAX_SMALL_JS_FILES) {
  failures.push(
    `emitted ${smallJsFiles.length} JavaScript files below 20 KiB (maximum ${MAX_SMALL_JS_FILES})`
  );
}
if (htmlBootstrapJsFiles.length > MAX_HTML_BOOTSTRAP_JS_FILES) {
  failures.push(
    `index.html references ${htmlBootstrapJsFiles.length} JavaScript files (maximum ${MAX_HTML_BOOTSTRAP_JS_FILES})`
  );
}
if (silentCallbackJsBytes > MAX_SILENT_CALLBACK_JS_BYTES) {
  failures.push(
    `silent-callback.html JavaScript is ${silentCallbackJsBytes} bytes (maximum ${MAX_SILENT_CALLBACK_JS_BYTES})`
  );
}
if (htmlBootstrapJsBrotliBytes > MAX_HTML_BOOTSTRAP_JS_BROTLI_BYTES) {
  failures.push(
    `index.html JavaScript is ${htmlBootstrapJsBrotliBytes} Brotli bytes (maximum ${MAX_HTML_BOOTSTRAP_JS_BROTLI_BYTES})`
  );
}
if (largestJsFile.size > MAX_SINGLE_JS_BYTES) {
  failures.push(
    `${largestJsFile.fileName} is ${largestJsFile.size} bytes (maximum ${MAX_SINGLE_JS_BYTES})`
  );
}

if (!existsSync(bundleGraphPath)) {
  throw new Error(
    `Bundle graph report is missing (${bundleGraphPath}). Run \`yarn build\` first.`
  );
}
const bundleGraph = JSON.parse(readFileSync(bundleGraphPath, 'utf8'));
// The report lives in node_modules/.cache and outlives checkouts, so one
// written by an older build can lack the graphs these checks read.
const missingGraphKeys = ['chunks', 'modules', 'lazyEntries'].filter(
  (key) => bundleGraph[key] === undefined
);
if (missingGraphKeys.length > 0) {
  throw new Error(
    `Bundle graph report predates the ${missingGraphKeys.join(
      ', '
    )} graph(s). Run \`yarn build\` to regenerate it.`
  );
}
const staleChunks = Object.keys(bundleGraph.chunks).filter(
  (fileName) => !existsSync(path.join(distDirectory, fileName))
);
if (staleChunks.length > 0) {
  throw new Error(
    `Bundle graph report lists chunks missing from dist (${staleChunks
      .slice(0, 3)
      .join(', ')}). Run \`yarn build\` to regenerate both.`
  );
}
const allowedBootPackages = new Set(
  JSON.parse(readFileSync(bootPackagesPath, 'utf8'))
);
const bootPackages = Object.keys(bundleGraph.bootPackages);
for (const pkg of bootPackages.filter((p) => !allowedBootPackages.has(p))) {
  failures.push(
    `${pkg} is now loaded on every page, via ${bundleGraph.bootPackages[
      pkg
    ].join(
      ' → '
    )}. Import it from a lazy route instead, or add it to scripts/bundle-boot-packages.json if it belongs in the shell`
  );
}
for (const pkg of [...allowedBootPackages].filter(
  (p) => !bundleGraph.bootPackages[p]
)) {
  failures.push(
    `${pkg} is no longer in the bootstrap; remove it from scripts/bundle-boot-packages.json so it cannot come back unnoticed`
  );
}

const brotliCache = new Map();
const brotliSizeOf = (fileName) => {
  if (!brotliCache.has(fileName)) {
    brotliCache.set(
      fileName,
      brotliCompressSync(
        readFileSync(path.join(distDirectory, fileName)),
        brotliBootstrapOptions
      ).length
    );
  }

  return brotliCache.get(fileName);
};
const bootFiles = new Set(bundleGraph.bootFiles);
for (const [route, budget] of Object.entries(ROUTE_FIRST_VIEW_BROTLI_BYTES)) {
  const page = bundleGraph.pages.find(({ module }) => module === route);
  if (!page) {
    failures.push(
      `${route} is no longer a lazy route chunk; update ROUTE_FIRST_VIEW_BROTLI_BYTES`
    );
    continue;
  }
  const files = new Set([
    ...bootFiles,
    ...staticClosure(bundleGraph.chunks, [page.file]),
  ]);
  const bytes = [...files].reduce(
    (total, file) => total + brotliSizeOf(file),
    0
  );
  console.log(
    `First view of ${route}: ${bytes} Brotli bytes (budget ${budget}).`
  );
  if (bytes > budget) {
    failures.push(
      `first view of ${route} is ${bytes} Brotli bytes (maximum ${budget})`
    );
  }
}

const routeBudgets = checkRouteBudgets(bundleGraph, ROUTE_BEYOND_BOOT_BYTES);
console.log(routeBudgets.report.join('\n'));
// Banned reach first: its chain names the exact import to make lazy.
failures.push(
  ...checkBannedReach(bundleGraph, BANNED_STATIC_REACH),
  ...routeBudgets.failures
);

if (failures.length > 0) {
  throw new Error(`Bundle budget exceeded: ${failures.join(';\n  ')}.`);
}

console.log(
  `Bundle budget passed: ${jsFiles.length} emitted JS files, ${smallJsFiles.length} below 20 KiB, ${htmlBootstrapJsFiles.length} referenced by index.html, ${htmlBootstrapJsBrotliBytes} bootstrap Brotli bytes, largest chunk ${largestJsFile.fileName} at ${largestJsFile.size} bytes.`
);
console.log(
  'Authenticated runtime requests remain enforced by the Playwright request summarizer.'
);
