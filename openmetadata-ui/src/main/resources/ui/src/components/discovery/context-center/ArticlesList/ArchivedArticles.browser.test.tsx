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
/* Archived articles in AI mode: what is listed, and restoring or deleting for good. */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import {
  KnowledgePage,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../../test/browser/app-mode/appMode';
import { makeContextFile } from '../../../../test/browser/fixtures/contextFiles';
import {
  makeArticle,
  servePages,
} from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../../../test/browser/fixtures/personas';
import { EMPTY_LIST, worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { renderAiApp } from '../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';

const LIVE = makeArticle(1);
const OLD_RULES = makeArticle(2, {
  deleted: true,
  displayName: 'Old masking rules',
});
const OLD_RATES = makeArticle(3, {
  deleted: true,
  displayName: 'Old tax rates',
});

const archive = () => page.getByTestId('archived-articles');
const emptyList = () => page.getByTestId('empty-list');
const row = ({ id }: KnowledgePage) =>
  page.getByTestId(`archived-article-${id}`);

const openArchive = async (
  pages: KnowledgePage[],
  persona = ADMIN,
  files: ContextFile[] = []
) => {
  serveShellChrome();
  servePersona(persona as Persona);
  const server = servePages(pages);
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user)),
    http.get('/api/v1/contextCenter/drive/:kind', ({ params }) =>
      HttpResponse.json(
        params.kind === 'files'
          ? { data: files, paging: { total: files.length } }
          : EMPTY_LIST
      )
    )
  );
  await renderAiApp('/context-center/archive', persona.user);

  await expect
    .element(page.getByTestId('context-center-archive-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return server;
};

describe('Archived articles', suiteTimeout(120_000), () => {
  test('lists deleted articles alone, and Restore takes one out of the list', async () => {
    const server = await openArchive([LIVE, OLD_RULES, OLD_RATES]);

    await expect.element(row(OLD_RULES)).toHaveTextContent('Old masking rules');
    await expect.element(row(LIVE)).not.toBeInTheDocument();

    await userEvent.click(row(OLD_RULES).getByTestId('restore-article'));

    await expect.element(row(OLD_RULES)).not.toBeInTheDocument();
    await expect.element(row(OLD_RATES)).toBeVisible();
    expect(server.current(OLD_RULES.id)?.deleted).toBe(false);
  });

  test('an article restored here is in the Articles list that was open before', async () => {
    await openArchive([LIVE, OLD_RULES]);
    const menuItem = (key: string) =>
      page.getByTestId(`ask-sub-panel-item-${key}`);
    const listed = ({ id }: KnowledgePage) =>
      page.getByTestId(`article-row-${id}`);
    await userEvent.click(menuItem('articles'));

    await expect.element(listed(LIVE)).toBeVisible();
    await expect.element(listed(OLD_RULES)).not.toBeInTheDocument();

    await userEvent.click(menuItem('archive'));
    await userEvent.click(row(OLD_RULES).getByTestId('restore-article'));

    await expect.element(row(OLD_RULES)).not.toBeInTheDocument();

    await userEvent.click(menuItem('articles'));

    await expect.element(listed(OLD_RULES)).toBeVisible();

    await networkIdle();
  });

  test('switches between archived articles and documents', async () => {
    const file = makeContextFile(1, { deleted: true });
    await openArchive([OLD_RULES], ADMIN, [file]);
    const kinds = page.getByTestId('archive-kinds');
    await userEvent.click(kinds.getByRole('tab', { name: 'Documents' }));

    await expect
      .element(page.getByTestId(`archive-row-${file.id}`))
      .toBeVisible();
    await expect.element(archive()).not.toBeInTheDocument();

    await userEvent.click(kinds.getByRole('tab', { name: 'Articles' }));

    await expect.element(row(OLD_RULES)).toBeVisible();
  });

  test('a document archived elsewhere is there when the archive is opened again', async () => {
    const files = [makeContextFile(1, { deleted: true })];
    await openArchive([LIVE], ADMIN, files);
    await userEvent.click(
      page.getByTestId('archive-kinds').getByRole('tab', { name: 'Documents' })
    );
    const added = makeContextFile(2, { deleted: true });
    const shown = page.getByTestId(`archive-row-${added.id}`);

    await expect
      .element(page.getByTestId(`archive-row-${files[0].id}`))
      .toBeVisible();

    await userEvent.click(page.getByTestId('ask-sub-panel-item-articles'));

    await expect
      .element(page.getByTestId(`article-row-${LIVE.id}`))
      .toBeVisible();

    files.push(added);
    await userEvent.click(page.getByTestId('ask-sub-panel-item-archive'));

    await expect.element(shown).toBeVisible();

    await networkIdle();
  });

  test('picked articles are deleted for good only after asking', async () => {
    const server = await openArchive([OLD_RULES, OLD_RATES]);
    await userEvent.click(
      row(OLD_RULES).getByTestId('archived-article-checkbox')
    );
    await userEvent.click(page.getByTestId('bulk-delete-forever'));

    expect(server.deletes).toHaveLength(0);

    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.element(row(OLD_RULES)).not.toBeInTheDocument();
    expect(server.current(OLD_RULES.id)).toBeUndefined();
    expect(server.current(OLD_RATES.id)).toBeDefined();
  });

  test('a quick link can be archived and restored too', async () => {
    const link = makeArticle(4, {
      deleted: true,
      displayName: 'Bureau portal',
      page: { url: 'https://bureau.example' },
      pageType: PageType.QUICK_LINK,
    });
    const server = await openArchive([link]);

    await expect.element(row(link)).toHaveTextContent('Bureau portal');

    await userEvent.click(row(link).getByTestId('restore-article'));

    await expect.element(row(link)).not.toBeInTheDocument();
    expect(server.current(link.id)?.deleted).toBe(false);
  });

  test('searches the archive', async () => {
    await openArchive([LIVE, OLD_RULES, OLD_RATES]);
    await userEvent.type(
      archive().getByRole('textbox', { name: 'Search archive' }),
      'masking'
    );

    await expect.element(row(OLD_RATES)).not.toBeInTheDocument();
    await expect.element(row(OLD_RULES)).toBeVisible();
  });

  test('a search of the archive without results can be cleared', async () => {
    await openArchive([OLD_RULES]);
    await userEvent.fill(
      archive().getByRole('textbox', { name: 'Search archive' }),
      'nowhere'
    );

    await expect
      .element(emptyList())
      .toHaveTextContent('No archived articles match “nowhere”');

    await userEvent.click(
      emptyList().getByRole('button', { name: 'Clear search' })
    );

    await expect.element(row(OLD_RULES)).toBeVisible();
  });

  test('someone who may not edit or delete sees neither action', async () => {
    await openArchive([OLD_RULES], DATA_CONSUMER);

    await expect.element(row(OLD_RULES)).toBeVisible();
    await expect
      .element(row(OLD_RULES).getByTestId('restore-article'))
      .not.toBeInTheDocument();
    await expect
      .element(row(OLD_RULES).getByTestId('delete-article-forever'))
      .not.toBeInTheDocument();
  });

  test('says so when nothing is archived', async () => {
    await openArchive([LIVE]);

    await expect.element(emptyList()).toHaveTextContent('Archive is empty');
  });
});
