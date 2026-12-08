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

// Per-route bundle cost and banned static reach, computed from the graph the
// `bundle-graph-report` plugin (vite/plugins.ts) writes during `yarn build`.
// Pure functions over that JSON, so another build of these sources can run the
// same rules against its own graph and budgets.
// ADR:2026-12-02-ui-routes-carry-a-byte-budget-and-heavy-libraries-a-reach-allowlist

const PACKAGE_PATH = /(?:^|\/)node_modules\/((?:@[^/]+\/)?[^/]+)/;

const isSourceModule = (id) => !id.startsWith('\0') && !PACKAGE_PATH.test(id);

/**
 * The largest import cycle among the app's own modules, counting static and lazy
 * `import()` edges (#7947): every module in it reaches every other, so a change to
 * any of them can affect all of them. Graphs written before `lazyModules` existed
 * count static edges only. Iterative Tarjan, so a deep graph cannot overflow the stack.
 */
export const largestImportCycle = (graph) => {
  const edges = (id) =>
    [...(graph.modules[id] ?? []), ...(graph.lazyModules?.[id] ?? [])].filter(
      isSourceModule
    );
  const nodes = [
    ...new Set([
      ...Object.keys(graph.modules),
      ...Object.keys(graph.lazyModules ?? {}),
    ]),
  ].filter(isSourceModule);
  const index = new Map();
  const low = new Map();
  const onStack = new Set();
  const stack = [];
  let next = 0;
  let largest = [];
  for (const start of nodes) {
    if (index.has(start)) {
      continue;
    }
    const frames = [{ id: start, targets: edges(start), at: 0 }];
    index.set(start, next);
    low.set(start, next++);
    stack.push(start);
    onStack.add(start);
    while (frames.length) {
      const frame = frames[frames.length - 1];
      if (frame.at < frame.targets.length) {
        const target = frame.targets[frame.at++];
        if (!index.has(target)) {
          index.set(target, next);
          low.set(target, next++);
          stack.push(target);
          onStack.add(target);
          frames.push({ id: target, targets: edges(target), at: 0 });
        } else if (onStack.has(target)) {
          low.set(frame.id, Math.min(low.get(frame.id), index.get(target)));
        }
        continue;
      }
      frames.pop();
      const parent = frames[frames.length - 1];
      if (parent) {
        low.set(parent.id, Math.min(low.get(parent.id), low.get(frame.id)));
      }
      if (low.get(frame.id) === index.get(frame.id)) {
        const component = [];
        let member;
        do {
          member = stack.pop();
          onStack.delete(member);
          component.push(member);
        } while (member !== frame.id);
        if (component.length > largest.length) {
          largest = component;
        }
      }
    }
  }

  return largest.length > 1 ? largest.sort() : [];
};

/** Every chunk loaded, through static imports, once `roots` load. */
export const staticClosure = (chunks, roots) => {
  const seen = new Set();
  const pending = [...roots];
  while (pending.length) {
    const fileName = pending.pop();
    if (!seen.has(fileName) && chunks[fileName]) {
      seen.add(fileName);
      pending.push(...chunks[fileName].imports);
    }
  }

  return seen;
};

/** What opening a page costs beyond the startup bundle. */
export const routeCost = (graph, pageFile) => {
  const boot = new Set(graph.bootFiles);
  const files = [...staticClosure(graph.chunks, [pageFile])].filter(
    (fileName) => !boot.has(fileName)
  );

  return {
    files,
    bytes: files.reduce((total, file) => total + graph.chunks[file].bytes, 0),
  };
};

/**
 * Shortest chain of static imports from module `from` to any module `isTarget`
 * accepts, or undefined when only chunk grouping (not an import) put it there.
 */
export const importChain = (modules, from, isTarget) => {
  const parent = new Map([[from, undefined]]);
  const queue = [from];
  for (let index = 0; index < queue.length; index++) {
    const current = queue[index];
    if (isTarget(current)) {
      const chain = [];
      for (let node = current; node !== undefined; node = parent.get(node)) {
        chain.unshift(node);
      }

      return chain;
    }
    for (const imported of modules[current] ?? []) {
      if (!parent.has(imported)) {
        parent.set(imported, current);
        queue.push(imported);
      }
    }
  }

  return undefined;
};

/** One step per package, so the reader sees which app file pulled it in. */
export const formatChain = (chain) =>
  chain
    ? chain
        .map((id) => id.match(PACKAGE_PATH)?.[1] ?? id)
        .filter((step, index, steps) => step !== steps[index - 1])
        .join('\n      → ')
    : '(no static import path: chunk grouping placed it in a chunk the page imports; see vite/chunks.ts)';

// AI mode mounts its routes from `*.module.tsx` files and the ai-shell, and
// most of those route components live under src/components/.
const APP_MODE_ROUTE_IMPORTER =
  /\.module\.tsx$|\/components\/platform\/ai-shell\//;

/**
 * The route chunks both checks cover: the lazy page chunks under src/pages/,
 * plus every lazy chunk an AI-mode module or the ai-shell imports.
 */
export const routeChunks = (graph) => {
  const pageFiles = new Set(graph.pages.map((page) => page.file));
  const appModeRoutes = (graph.lazyEntries ?? []).filter(
    ({ file, importers }) =>
      !pageFiles.has(file) &&
      importers.some((importer) => APP_MODE_ROUTE_IMPORTER.test(importer))
  );

  return [
    ...graph.pages,
    ...appModeRoutes.map(({ module, file }) => ({ module, file })),
  ];
};

const pageFor = (graph, module) =>
  routeChunks(graph).find((page) => page.module === module);

const kib = (bytes) => `${(bytes / 1024).toFixed(0)} KiB`;

/**
 * Checks each route against its byte budget. A route over budget names its
 * largest chunks beyond startup and the import chain that reaches each one.
 */
export const checkRouteBudgets = (graph, budgets) => {
  const report = [];
  const failures = [];
  for (const [module, budget] of Object.entries(budgets)) {
    const page = pageFor(graph, module);
    if (!page) {
      failures.push(
        `${module} is no longer a lazy route chunk; update the route budgets`
      );
      continue;
    }
    const { files, bytes } = routeCost(graph, page.file);
    report.push(
      `Route ${module}: ${files.length} chunks, ${bytes} bytes (${kib(
        bytes
      )}) beyond startup (budget ${budget}).`
    );
    if (bytes > budget) {
      const largest = files
        .sort((a, b) => graph.chunks[b].bytes - graph.chunks[a].bytes)
        .slice(0, 5)
        .map((file) => {
          const inChunk = new Set(graph.chunks[file].modules);

          return `    ${file} (${kib(
            graph.chunks[file].bytes
          )}), via\n      ${formatChain(
            importChain(graph.modules, module, (id) => inChunk.has(id))
          )}`;
        });
      failures.push(
        `route ${module} loads ${bytes} bytes beyond startup (maximum ${budget}); its largest chunks:\n${largest.join(
          '\n'
        )}`
      );
    }
  }

  return { report, failures };
};

/**
 * Fails when a route chunk (see `routeChunks`) outside a library's allowlist
 * statically loads a chunk holding that library, and when an allowlisted one
 * no longer does (so the allowlist only shrinks). `banned` maps a library label to the module path
 * fragment that identifies it and the page modules allowed to reach it.
 */
export const checkBannedReach = (graph, banned) => {
  const failures = [];
  const boot = new Set(graph.bootFiles);
  const closures = routeChunks(graph).map((page) => ({
    page,
    files: staticClosure(graph.chunks, [page.file]),
  }));
  for (const [library, { match, allowed }] of Object.entries(banned)) {
    const isLibrary = (id) => id.includes(match);
    const holders = new Set(
      Object.entries(graph.chunks)
        .filter(([, chunk]) => chunk.modules.some(isLibrary))
        .map(([fileName]) => fileName)
    );
    if ([...holders].some((fileName) => boot.has(fileName))) {
      failures.push(`${library} (${match}) is in the startup bundle`);
      continue;
    }
    const reaching = closures
      .filter(({ files }) => [...files].some((file) => holders.has(file)))
      .map(({ page }) => page);
    for (const page of reaching.filter((p) => !allowed.includes(p.module))) {
      failures.push(
        `${page.module} statically loads ${library}, which only ${
          allowed.join(', ') || 'no page'
        } may. Import it behind React.lazy / import(). Chain:\n      ${formatChain(
          importChain(graph.modules, page.module, isLibrary)
        )}`
      );
    }
    const reachingModules = new Set(reaching.map((page) => page.module));
    for (const module of allowed.filter((m) => !reachingModules.has(m))) {
      failures.push(
        `${module} no longer statically loads ${library}; remove it from that allowlist so it cannot come back unnoticed`
      );
    }
  }

  return failures;
};
