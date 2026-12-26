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
import {
  BlobWriter,
  TextReader,
  ZipWriter,
} from '@zip.js/zip.js/lib/zip-core-native.js';
import { http, HttpResponse } from 'msw';
import { describe, expect, it, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { worker } from '../../../test/browser/msw';
import { renderApp } from '../../../test/browser/renderWithApp';
import { suiteTimeout } from '../../../test/browser/timeouts';
import RegistryAssetForm from './RegistryAssetForm';
import { readSkillPackage } from './RegistrySkillPackage.utils';

const archive = async (files: Record<string, string>, name = 'skill.zip') => {
  const writer = new ZipWriter(new BlobWriter(), { useWebWorkers: false });
  for (const [path, content] of Object.entries(files)) {
    await writer.add(path, new TextReader(content));
  }

  return new File([await writer.close()], name, { type: 'application/zip' });
};

const next = () => page.getByRole('button', { name: 'Continue', exact: true });
const choose = (file: File) =>
  userEvent.upload(page.getByTestId('skill-package-input'), file);

async function openSource() {
  // Continue from Basics checks that no skill already uses the name.
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () =>
      HttpResponse.json({ message: 'not found' }, { status: 404 })
    )
  );
  await renderApp('/ai-registry', undefined, {
    router: (
      <RegistryAssetForm type="aiSkill" onClose={vi.fn()} onSaved={vi.fn()} />
    ),
  });
  await page.getByRole('textbox', { name: 'Name', exact: true }).fill('triage');
  await next().click();
}

describe('Skill package intake', suiteTimeout(90_000), () => {
  it('saves package metadata and exact text through the Managed create request', async () => {
    const bodies: unknown[] = [];
    worker.use(
      http.post('/api/v1/aiSkills', async ({ request }) => {
        bodies.push(await request.json());

        return HttpResponse.json({ id: 'skill-id', name: 'contract-review' });
      })
    );
    const instructions =
      '\uFEFF---\r\nname: contract-review\r\ndescription: Review agreements\r\nlicense: MIT\r\nallowed-tools: [search, read]\r\n---\r\n# Review ⚖️\r\n';
    const content = 'café\r\n';
    await openSource();
    await page.getByText('Upload a file', { exact: true }).click();

    await expect.element(next()).toBeDisabled();

    await choose(
      await archive({
        'SKILL.md': instructions,
        'references/clauses.md': content,
        'scripts/a.py': '',
      })
    );

    await expect.element(page.getByText('references/clauses.md')).toBeVisible();

    await next().click();

    await expect
      .element(page.getByText('Uploaded · skill.zip', { exact: true }))
      .toBeVisible();
    await expect
      .element(page.getByText('search, read', { exact: true }))
      .toBeVisible();

    await page.getByRole('button', { name: 'Save as draft' }).click();

    await expect
      .poll(() => bodies)
      .toEqual([
        {
          name: 'contract-review',
          displayName: 'contract-review',
          description: 'Review agreements',
          instructions,
          allowedTools: ['search', 'read'],
          source: { type: 'Managed', license: 'MIT' },
          files: [
            {
              path: 'references/clauses.md',
              kind: 'Reference',
              content,
              sizeBytes: new TextEncoder().encode(content).length,
            },
            { path: 'scripts/a.py', kind: 'Script', content: '', sizeBytes: 0 },
          ],
        },
      ]);
  });

  it('rejects missing-root and binary packages atomically and accepts a single-file .skill retry', async () => {
    await openSource();
    const instructions = page.getByRole('textbox', { name: 'Instructions' });
    await instructions.fill('Keep these draft instructions');
    await page.getByText('Upload a file', { exact: true }).click();
    await choose(await archive({ 'sub/SKILL.md': 'nested' }));

    await expect.element(page.getByRole('alert')).toHaveTextContent(/SKILL.md/);

    await choose(
      await archive({ 'SKILL.md': 'Replacement', 'data/a.bin': '\0' })
    );

    await expect
      .element(page.getByRole('alert'))
      .toHaveTextContent(/data\/a.bin/);
    await expect.element(next()).toBeDisabled();

    await page.getByText('Write it here', { exact: true }).click();

    await expect
      .element(instructions)
      .toHaveValue('Keep these draft instructions');

    await page.getByText('Upload a file', { exact: true }).click();
    await choose(
      await archive({ 'SKILL.md': 'Only instructions' }, 'single.skill')
    );

    await expect.element(next()).toBeEnabled();

    await next().click();

    await expect
      .element(page.getByText('Uploaded · single.skill', { exact: true }))
      .toBeVisible();
  });
});

describe('Skill package boundaries', () => {
  const cases: [string, Record<string, string>, string][] = [
    ['blank instructions', { 'SKILL.md': '  ' }, 'skill-package-manifest'],
    [
      'multiple manifests',
      { 'SKILL.md': 'root', 'single/SKILL.md': 'other' },
      'skill-package-manifest',
    ],
    [
      'nonportable path',
      { 'SKILL.md': 'root', 'BAD NAME.txt': 'x' },
      'skill-package-entry',
    ],
    [
      'case-insensitive duplicate',
      { 'SKILL.md': 'root', 'data/stats.txt': 'x', 'DATA/stats.TXT': 'x' },
      'skill-package-entry',
    ],
    [
      'file/directory collision',
      { 'SKILL.md': 'root', 'data/info.txt': 'x', data: 'x' },
      'skill-package-entry',
    ],
    [
      'oversized instructions',
      { 'SKILL.md': 'x'.repeat(65537) },
      'entity-size-in-between',
    ],
    [
      'oversized text',
      { 'SKILL.md': 'root', 'data/table.csv': 'x'.repeat(16385) },
      'entity-size-in-between',
    ],
    [
      'too many files',
      {
        'SKILL.md': 'root',
        ...Object.fromEntries(
          Array.from({ length: 33 }, (_, i) => [i + '.txt', ''])
        ),
      },
      'skill-package-file-count',
    ],
    [
      'invalid tool declaration',
      { 'SKILL.md': '---\nallowed-tools: {bad: list}\n---\ninstructions' },
      'skill-package-manifest',
    ],
  ];

  it.each(cases)('rejects %s', async (_scenario, files, error) => {
    await expect(readSkillPackage(await archive(files))).rejects.toMatchObject({
      key: 'message.' + error,
    });
  });
});
