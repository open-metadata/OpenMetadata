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

// Renders every .bpmn in --input with the production BpmnSvg component, rasterises each
// SVG and writes an index.html with our render beside the reference image.
//
//   node render_gallery.mjs --input <dir of .bpmn> --ref <dir of reference png> --out <dir>
//
// Inputs are data: they are parsed, never executed. Needs the UI's node_modules
// (esbuild, jsdom, playwright). Rasterising uses Playwright's Chromium when it is
// installed and macOS qlmanage otherwise.
import { execFileSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = Object.fromEntries(
  process.argv.slice(2).flatMap((a, i, all) => (a.startsWith('--') ? [[a.slice(2), all[i + 1]]] : []))
);
const input = path.resolve(args.input ?? '');
const refDir = args.ref ? path.resolve(args.ref) : undefined;
const out = path.resolve(args.out ?? 'gallery');
const uiRoot = path.resolve(args.ui ?? path.join(here, '../../../openmetadata-ui/src/main/resources/ui'));
if (!args.input || !existsSync(input)) {
  console.error('usage: node render_gallery.mjs --input <dir> [--ref <dir>] [--out <dir>]');
  process.exit(2);
}

const require = createRequire(path.join(uiRoot, 'package.json'));
const esbuild = require('esbuild');
const { JSDOM } = require('jsdom');

const bundleDir = path.join(tmpdir(), `bpmn-gallery-${process.pid}`);
mkdirSync(bundleDir, { recursive: true });
const bundle = path.join(bundleDir, 'entry.mjs');
await esbuild.build({
  entryPoints: [path.join(here, 'render_gallery.entry.tsx')],
  outfile: bundle,
  bundle: true,
  platform: 'node',
  format: 'esm',
  jsx: 'automatic',
  nodePaths: [path.join(uiRoot, 'node_modules')],
  define: { 'process.env.NODE_ENV': '"production"' },
  banner: { js: "import { createRequire as __cr } from 'node:module'; const require = __cr(import.meta.url);" },
  logLevel: 'error',
});
globalThis.DOMParser = new JSDOM('').window.DOMParser;
const { renderBpmn } = await import(pathToFileURL(bundle).href);

for (const sub of ['svg', 'png', 'ref']) {
  mkdirSync(path.join(out, sub), { recursive: true });
}

const referenceFor = (model, i) => {
  if (!refDir) {
    return undefined;
  }
  const base = model.replace(/\.0$/, '');
  const candidates =
    i === 0 && existsSync(path.join(refDir, `${model}.png`))
      ? [`${model}.png`]
      : existsSync(path.join(refDir, `${model}.png`))
        ? [`${base}.${i}.png`]
        : [`${model}.${i + 1}.png`];

  return candidates.find((c) => existsSync(path.join(refDir, c)));
};

const rows = [];
const svgFiles = [];
for (const file of readdirSync(input).filter((f) => f.endsWith('.bpmn')).sort()) {
  const model = file.replace(/\.bpmn$/, '');
  const result = renderBpmn(readFileSync(path.join(input, file), 'utf8'));
  if (result.error) {
    rows.push({ model, i: 0, error: result.error });
    continue;
  }
  result.svgs.forEach((svg, i) => {
    const name = `${model}.${i}`;
    writeFileSync(path.join(out, 'svg', `${name}.svg`), svg);
    svgFiles.push(name);
    const ref = referenceFor(model, i);
    if (ref) {
      copyFileSync(path.join(refDir, ref), path.join(out, 'ref', ref));
    }
    rows.push({ model, i, name, ref, generated: result.generatedLayout, warnings: result.warnings });
  });
}

const widthOf = (svg) => Number(/viewBox="[-\d.]+ [-\d.]+ ([\d.]+) /.exec(svg)?.[1] ?? 800);
let rasterised = false;
try {
  const { chromium } = require('playwright');
  const browser = await chromium.launch();
  for (const name of svgFiles) {
    const svg = readFileSync(path.join(out, 'svg', `${name}.svg`), 'utf8');
    const scale = Math.min(2, 1600 / widthOf(svg));
    const page2 = await browser.newPage({ deviceScaleFactor: scale });
    await page2.setContent(`<body style="margin:0;background:white">${svg}</body>`);
    await page2.locator('svg').first().screenshot({ path: path.join(out, 'png', `${name}.png`) });
    await page2.close();
  }
  await browser.close();
  rasterised = true;
} catch (e) {
  console.error(`playwright unavailable (${e.message.split('\n')[0]}), using qlmanage`);
}
if (!rasterised) {
  for (const name of svgFiles) {
    execFileSync('qlmanage', ['-t', '-s', '1600', '-o', path.join(out, 'png'), path.join(out, 'svg', `${name}.svg`)], { stdio: 'ignore' });
  }
}

const suffix = rasterised ? '.png' : '.svg.png';
const esc = (s) => s.replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' })[c]);
const html = `<!doctype html><meta charset="utf-8"><title>BPMN gallery</title>
<style>body{font:14px sans-serif;margin:16px}.row{display:grid;grid-template-columns:1fr 1fr;gap:12px;margin-bottom:28px}
img{max-width:100%;border:1px solid #ccc}h2{margin:0 0 6px}.warn{color:#a60;font-size:12px}</style>
<h1>BPMN gallery</h1>
${rows
  .map((r) =>
    r.error
      ? `<h2>${esc(r.model)}</h2><p class="warn">parse error: ${esc(r.error)}</p>`
      : `<h2>${esc(r.name)}${r.generated ? ' (generated layout)' : ''}</h2>
<p class="warn">${r.warnings.length} warning(s)${r.warnings.slice(0, 3).map((w) => ` | ${esc(w)}`).join('')}</p>
<div class="row"><div><b>ours</b><br><img src="png/${r.name}${suffix}"></div>
<div><b>reference</b><br>${r.ref ? `<img src="ref/${r.ref}">` : 'no reference image'}</div></div>`
  )
  .join('\n')}`;
writeFileSync(path.join(out, 'index.html'), html);
console.log(`wrote ${svgFiles.length} renders to ${out}/index.html`);
