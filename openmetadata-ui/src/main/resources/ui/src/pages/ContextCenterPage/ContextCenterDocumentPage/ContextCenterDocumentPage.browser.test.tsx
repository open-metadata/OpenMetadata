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
/*
 * A document's own page in AI mode: its preview with zoom, the text agents read
 * with the selected memory's passage marked, forgetting a memory and undoing
 * it, and what each processing status shows. Real page; only the network is
 * mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ContextMemory } from '../../../generated/entity/context/contextMemory';
import {
  ContextFile,
  ProcessingStatus,
} from '../../../generated/entity/data/contextFile';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import {
  FILES_API,
  makeContextFile,
  makeFolder,
  serveDrive,
} from '../../../test/browser/fixtures/contextFiles';
import { ADMIN, servePersona } from '../../../test/browser/fixtures/personas';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { currentUrl, renderAiApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const MEMORIES_API = '/api/v1/contextCenter/memories';

const TEXT = [
  'Replenishment policy',
  'Orders ship within two days.',
  'Escalate a stockout to the\n   category manager within four hours.',
  'Review yearly.',
].join('\n\n');

const escalation = {
  id: 'a3e0a1e5-0000-4000-8000-000000000001',
  name: 'stockout_escalation',
  title: 'Stockout escalation',
  question: 'Who handles a stockout?',
  answer: 'The category manager, within four hours.',
} as ContextMemory;

const policies = makeFolder(1, { name: 'policies' });
const policy = (overrides: Partial<ContextFile> = {}) =>
  makeContextFile(
    1,
    { name: 'policy.txt', memoryCount: 1, ...overrides },
    policies
  );

/** What the shell around the page reads, besides the file itself. */
const serveSurroundings = () => {
  serveShellChrome();
  servePersona(ADMIN);
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user)),
    http.get('/api/v1/tags', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    )
  );
};

const openDocument = async (
  file: ContextFile,
  {
    memories = [],
    passage,
  }: { memories?: ContextMemory[]; passage?: string } = {}
) => {
  const sent = {
    deletes: [] as URL[],
    restores: [] as unknown[],
    passageQueries: [] as (string | null)[],
  };
  serveSurroundings();
  const drive = serveDrive({ files: [file], folders: [policies] });
  worker.use(
    http.get(`${FILES_API}/:id/download`, () => HttpResponse.text(TEXT)),
    http.get(`${FILES_API}/:id/text`, () => HttpResponse.text(TEXT)),
    http.get(`${FILES_API}/:id/passages`, ({ request }) => {
      sent.passageQueries.push(new URL(request.url).searchParams.get('q'));

      return HttpResponse.json({
        fileId: file.id,
        fileName: file.name,
        passageCount: 1,
        passages: passage ? [{ index: 0, text: passage }] : [],
      });
    }),
    http.get(MEMORIES_API, () =>
      HttpResponse.json({ data: memories, paging: { total: memories.length } })
    ),
    http.delete(`${MEMORIES_API}/:id`, ({ request }) => {
      sent.deletes.push(new URL(request.url));

      return HttpResponse.json({});
    }),
    http.put(`${MEMORIES_API}/restore`, async ({ request }) => {
      sent.restores.push(await request.json());

      return HttpResponse.json(escalation);
    })
  );
  await renderAiApp(`/context-center/documents/${file.id}`, ADMIN.user);

  await expect
    .element(page.getByTestId('context-center-document-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return { drive, sent };
};

const header = () => page.getByTestId('context-center-header');
const tab = (name: string) => page.getByRole('tab', { name });

describe('Context Center document page', suiteTimeout(90_000), () => {
  test('opens on the preview, names the file and zooms it in and out', async () => {
    await openDocument(policy());

    await expect
      .element(tab('Preview'))
      .toHaveAttribute('aria-selected', 'true');
    await expect
      .element(page.getByTestId('document-preview-content'))
      .toHaveTextContent(/Orders ship within two days/);
    await expect.element(header()).toHaveTextContent(/policy\.txt/);
    await expect.element(header()).toHaveTextContent(/2\.0 KB · 1 memory/);

    await userEvent.click(page.getByTestId('zoom-in'));

    await expect
      .element(page.getByTestId('zoom-level'))
      .toHaveTextContent('110%');
    expect(
      getComputedStyle(
        page.getByTestId('document-preview-content').element()
      ).getPropertyValue('zoom')
    ).toBe('1.1');
  });

  test('the breadcrumb leads back to the list filtered to the folder', async () => {
    await openDocument(policy());
    await userEvent.click(header().getByRole('link', { name: 'policies' }));

    await expect
      .poll(currentUrl)
      .toBe(`/context-center/documents?folder=${policies.id}`);

    await networkIdle();
  });

  test('selecting a memory marks its passage in the text agents read', async () => {
    const { sent } = await openDocument(policy(), {
      memories: [escalation],
      passage: 'Escalate a stockout to the category manager within four hours.',
    });
    await userEvent.click(
      page.getByTestId(`extracted-memory-${escalation.id}`)
    );

    await expect
      .element(tab('Text agents read'))
      .toHaveAttribute('aria-selected', 'true');
    await expect
      .element(page.getByTestId('memory-passage'))
      .toHaveTextContent(
        /^Escalate a stockout to the\s+category manager within four hours\.$/
      );
    expect(sent.passageQueries).toEqual([escalation.answer]);
  });

  test('says so when the passage behind a memory cannot be found', async () => {
    await openDocument(policy(), { memories: [escalation] });
    await userEvent.click(
      page.getByTestId(`extracted-memory-${escalation.id}`)
    );

    await expect.element(page.getByTestId('passage-not-found')).toBeVisible();
    expect(page.getByTestId('memory-passage').elements()).toHaveLength(0);
  });

  test('Forget archives the memory and Undo brings it back', async () => {
    const { sent } = await openDocument(policy(), { memories: [escalation] });
    await userEvent.click(page.getByTestId(`forget-memory-${escalation.id}`));

    await expect
      .element(page.getByTestId(`forgotten-memory-${escalation.id}`))
      .toBeVisible();
    expect(sent.deletes[0].pathname).toBe(`${MEMORIES_API}/${escalation.id}`);
    expect(sent.deletes[0].searchParams.get('hardDelete')).toBe('false');

    await userEvent.click(page.getByTestId(`undo-forget-${escalation.id}`));

    await expect
      .element(page.getByTestId(`extracted-memory-${escalation.id}`))
      .toBeVisible();
    expect(sent.restores).toEqual([{ id: escalation.id }]);
  });

  test('a file that was not processed offers Process file and has no agent text', async () => {
    const { drive } = await openDocument(
      policy({ neverExtracted: true, memoryCount: 0 })
    );

    await expect
      .element(page.getByTestId('extracted-memories-card'))
      .toHaveTextContent(/Process the file so agents can use it/);

    await userEvent.click(tab('Text agents read'));

    await expect
      .element(page.getByTestId('document-text-unread'))
      .toHaveTextContent('Not processed yet, so agents can’t read this file.');

    await userEvent.click(page.getByRole('button', { name: 'Process file' }));

    await expect.poll(() => drive.sent.extracts).toEqual([policy().id]);

    await networkIdle();
  });

  test('a failed file shows its preview, the reason and Process file', async () => {
    await openDocument(
      policy({
        headContentId: 'c0c0c0c0-0000-4000-8000-000000000001',
        memoryCount: 0,
        processingError: 'The file is password protected',
        processingStatus: ProcessingStatus.Failed,
      })
    );

    await expect
      .element(page.getByTestId('document-failed-note'))
      .toHaveTextContent(/The file is password protected/);
    await expect
      .element(page.getByTestId('document-preview-content'))
      .toHaveTextContent(/Orders ship within two days/);
    await expect
      .element(page.getByRole('button', { name: 'Process file' }))
      .toBeVisible();
  });

  test('a file the person cannot open is refused without its name', async () => {
    serveSurroundings();
    serveDrive();
    worker.use(
      http.get(`${FILES_API}/:id`, () =>
        HttpResponse.json(
          { code: 403, message: 'policy.txt is in another domain' },
          { status: 403 }
        )
      )
    );
    await renderAiApp(`/context-center/documents/${policy().id}`, ADMIN.user);

    await expect
      .element(page.getByTestId('document-unavailable'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    expect(document.body.textContent).not.toContain('policy.txt');

    await networkIdle();
  });
});
