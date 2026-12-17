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
import { mkdirSync, writeFileSync } from 'fs';
import path from 'path';
import type { Plugin } from 'vite';

const UI_ROOT = path.resolve(__dirname, '..');

export const BUNDLE_GRAPH_REPORT = path.join(
  UI_ROOT,
  'node_modules/.cache/bundle-graph.json'
);

/**
 * Vite plugin: capture hashed asset filenames at bundle time and inject
 * <link rel="preload"> tags into index.html so the browser discovers the
 * Inter variable font and the landing-page hero SVG before the JS bundle
 * executes.  `transformIndexHtml: { order: 'post' }` ensures this hook runs
 * after the existing `html-transform` plugin (which adds `${basePath}`
 * prefixes), so we write `${basePath}` directly into the href and let the
 * Java backend replace it at runtime — exactly the same mechanism used for
 * script/link/image tags elsewhere.
 */
export const injectCriticalPreloads = (): Plugin => {
  let fontPath = '';
  let heroPath = '';

  return {
    name: 'inject-critical-preloads',
    generateBundle(_opts, bundle) {
      for (const file of Object.values(bundle)) {
        if (file.type !== 'asset') {
          continue;
        }
        if (
          file.fileName?.includes('inter-latin-wght-normal') &&
          file.fileName.endsWith('.woff2')
        ) {
          fontPath = file.fileName;
        }
        if (
          file.fileName?.includes('landing-page-header-bg') &&
          file.fileName.endsWith('.svg')
        ) {
          heroPath = file.fileName;
        }
      }
    },
    transformIndexHtml: {
      order: 'post' as const,
      handler(html: string) {
        const tags: string[] = [];
        if (fontPath) {
          tags.push(
            `<link rel="preload" as="font" type="font/woff2" crossorigin href="\${basePath}${fontPath}">`
          );
        }
        if (heroPath) {
          tags.push(
            `<link rel="preload" as="image" fetchpriority="high" href="\${basePath}${heroPath}">`
          );
        }

        return tags.length
          ? html.replace('</head>', `  ${tags.join('\n    ')}\n  </head>`)
          : html;
      },
    },
  };
};

const TS_ENUM_IIFE = /\(function\([\w$]+\)\{return [^{}]*\}\)\(\{\}\)/g;

/**
 * Fails the build when a chunk holds nothing but TS enum objects. That means an
 * enum module escaped the `app-enums` group: it imports something, or it does
 * not follow the *.enum.ts / *.interface.ts / types.ts / src/enums convention.
 * Fix the module; do not add an allowlist.
 */
export const noEnumOnlyChunks = (): Plugin => ({
  name: 'no-enum-only-chunks',
  generateBundle(_opts, bundle) {
    const offenders = Object.values(bundle).flatMap((chunk) => {
      if (chunk.type !== 'chunk' || !chunk.code.match(TS_ENUM_IIFE)) {
        return [];
      }
      const rest = chunk.code
        .replace(/\/\/# sourceMappingURL=.*$/m, '')
        .replace(/import(\{[^}]*\}from)?"[^"]+";/g, '')
        .replace(/export\{[^}]*\}(from"[^"]+")?;?/g, '')
        .replace(TS_ENUM_IIFE, '')
        .replace(/(let|var|const)\s|[\w$]+=|[,;\s]/g, '');

      return rest
        ? []
        : [
            `${chunk.fileName} <- ${chunk.moduleIds
              .map((id) => path.relative(UI_ROOT, id))
              .join(', ')}`,
          ];
    });

    if (offenders.length) {
      this.error(
        `Enum-only chunks emitted; make the enum module import-free and name it *.enum.ts / *.interface.ts / types.ts:\n  ${offenders.join(
          '\n  '
        )}`
      );
    }
  },
});

const SERVICE_ICON = /^service-icon-/;

/**
 * Emits service logos as files. Vite inlines assets under 4 KiB as base64, so
 * every route reaching the service icon map would carry every small logo.
 */
export const serviceIconsAsFiles = (): Plugin => ({
  name: 'service-icons-as-files',
  config: () => ({
    build: {
      assetsInlineLimit: (filePath: string) =>
        SERVICE_ICON.test(path.basename(filePath)) ? false : undefined,
    },
  }),
});

export const htmlBasePathTransform = (): Plugin => ({
  name: 'html-transform',
  transformIndexHtml(html: string) {
    // Don't replace ${basePath} placeholder - it will be replaced at runtime by Java backend
    // Add ${basePath} prefix to asset paths (with or without leading slash)
    return html
      .replaceAll(
        /(<script[^>]*src=["'])(\.\/)?assets\//g,
        '$1${basePath}assets/'
      )
      .replaceAll(
        /(<link[^>]*href=["'])(\.\/)?assets\//g,
        '$1${basePath}assets/'
      )
      .replaceAll(/(<img[^>]*src=["'])(\.\/)?assets\//g, '$1${basePath}assets/')
      .replaceAll(
        /(<img[^>]*src=["'])(\.\/)?images\//g,
        '$1${basePath}images/'
      );
  },
});

const packageOf = (id: string) => {
  const nodeModulesPath = id.split('/node_modules/').slice(1).pop();
  if (!nodeModulesPath) {
    return undefined;
  }
  const [scopeOrName, scopedName] = nodeModulesPath.split('/');

  return scopeOrName.startsWith('@')
    ? `${scopeOrName}/${scopedName}`
    : scopeOrName;
};

const relativeId = (root: string, id: string) => {
  const pkg = packageOf(id);

  return pkg ?? path.relative(root, id);
};

const moduleKey = (root: string, id: string) =>
  id.startsWith('\0') ? id : path.relative(root, id.split('?')[0]);

export interface BundleGraphReportOptions {
  /** Module ids in the report are relative to this directory. Defaults to this UI's root. */
  root?: string;
  /** Where the report is written. Defaults to {@link BUNDLE_GRAPH_REPORT}. */
  output?: string;
}

/**
 * Writes what the index.html entry loads at startup (files, and every npm
 * package in them with the import chain that brought it in), each page chunk,
 * and the chunk and module graphs (static imports only) for
 * `yarn bundle:check` and `yarn bundle:runtime`. Kept outside dist so it never
 * ships. Runs in `writeBundle`, after Vite has dropped CSS-only chunks and
 * injected preload lists, so every chunk and byte count matches dist.
 */
export const bundleGraphReport = ({
  root = UI_ROOT,
  output = BUNDLE_GRAPH_REPORT,
}: BundleGraphReportOptions = {}): Plugin => ({
  name: 'bundle-graph-report',
  writeBundle(_opts, bundle) {
    const key = (id: string) => moduleKey(root, id);
    const chunks = Object.values(bundle).flatMap((file) =>
      file.type === 'chunk' ? [file] : []
    );
    const byFileName = new Map(chunks.map((chunk) => [chunk.fileName, chunk]));
    const entry = chunks.find(
      (chunk) => chunk.isEntry && chunk.facadeModuleId?.endsWith('/index.html')
    );
    if (!entry?.facadeModuleId) {
      this.error('bundle-graph-report: no chunk for the index.html entry');
    }
    const entryId = entry.facadeModuleId;

    const bootFiles = new Set<string>();
    const pending = [entry.fileName];
    while (pending.length) {
      const fileName = pending.pop() as string;
      if (!bootFiles.has(fileName)) {
        bootFiles.add(fileName);
        pending.push(...(byFileName.get(fileName)?.imports ?? []));
      }
    }

    // Shortest chain of static imports from the entry to `id`, collapsed to
    // one step per package so the reader sees which app file pulled it in.
    const importChain = (id: string) => {
      const parent = new Map<string, string>([[id, '']]);
      const queue = [id];
      while (queue.length && !parent.has(entryId)) {
        const current = queue.shift() as string;
        for (const importer of this.getModuleInfo(current)?.importers ?? []) {
          if (!parent.has(importer)) {
            parent.set(importer, current);
            queue.push(importer);
          }
        }
      }
      const chain: string[] = [];
      for (let node = entryId; node; node = parent.get(node) ?? '') {
        const step = relativeId(root, node);
        if (chain[chain.length - 1] !== step) {
          chain.push(step);
        }
        if (node === id) {
          break;
        }
      }

      return chain;
    };

    const bootPackages: Record<string, string[]> = {};
    for (const fileName of bootFiles) {
      for (const id of byFileName.get(fileName)?.moduleIds ?? []) {
        const pkg = id.startsWith('\0') ? undefined : packageOf(id);
        if (pkg && !bootPackages[pkg]) {
          bootPackages[pkg] = importChain(id);
        }
      }
    }

    const pages = chunks
      .filter(
        (chunk) =>
          chunk.isDynamicEntry && chunk.facadeModuleId?.includes('/src/pages/')
      )
      .map((chunk) => ({
        module: relativeId(root, chunk.facadeModuleId as string),
        file: chunk.fileName,
      }))
      .sort((a, b) => a.module.localeCompare(b.module));

    // Per-route budgets and banned static reach (scripts/bundle-route-budget.mjs)
    // walk these: chunk → its static chunk imports, size and modules, and module
    // → its static imports, which explains why a page reaches a chunk.
    const chunkGraph = Object.fromEntries(
      chunks.map((chunk) => [
        chunk.fileName,
        {
          bytes: Buffer.byteLength(chunk.code),
          imports: chunk.imports,
          modules: chunk.moduleIds.map(key),
        },
      ])
    );
    const moduleGraph: Record<string, string[]> = {};
    // Lazy `import()` edges, kept apart from the static ones every budget walks,
    // so the import-cycle metric (#7947) can count both.
    const lazyModuleGraph: Record<string, string[]> = {};
    for (const id of this.getModuleIds()) {
      const info = this.getModuleInfo(id);
      const imported = info?.importedIds ?? [];
      if (imported.length) {
        moduleGraph[key(id)] = imported.map(key);
      }
      const lazilyImported = info?.dynamicallyImportedIds ?? [];
      if (lazilyImported.length) {
        lazyModuleGraph[key(id)] = lazilyImported.map(key);
      }
    }

    // Every lazy chunk with the modules that import it lazily, so the checks
    // can select route chunks that do not live under src/pages/.
    const lazyEntries = chunks
      .filter((chunk) => chunk.isDynamicEntry && chunk.facadeModuleId)
      .map((chunk) => ({
        module: key(chunk.facadeModuleId as string),
        file: chunk.fileName,
        importers: (
          this.getModuleInfo(chunk.facadeModuleId as string)
            ?.dynamicImporters ?? []
        ).map(key),
      }))
      .sort((a, b) => a.module.localeCompare(b.module));

    mkdirSync(path.dirname(output), { recursive: true });
    writeFileSync(
      output,
      JSON.stringify(
        {
          entry: entry.fileName,
          bootFiles: [...bootFiles],
          bootPackages,
          pages,
          chunks: chunkGraph,
          modules: moduleGraph,
          lazyModules: lazyModuleGraph,
          lazyEntries,
        },
        null,
        2
      )
    );
  },
});
