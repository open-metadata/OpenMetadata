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
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../../test/browser/app-mode/appMode';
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
const row = ({ id }: KnowledgePage) =>
  page.getByTestId(`archived-article-${id}`);

const openArchive = async (pages: KnowledgePage[], persona = ADMIN) => {
  serveShellChrome();
  servePersona(persona as Persona);
  const server = servePages(pages);
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user)),
    http.get('/api/v1/contextCenter/drive/:kind', () =>
      HttpResponse.json(EMPTY_LIST)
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

  test('searches the archive', async () => {
    await openArchive([LIVE, OLD_RULES, OLD_RATES]);
    await userEvent.type(
      archive().getByRole('textbox', { name: 'Search archive' }),
      'masking'
    );

    await expect.element(row(OLD_RATES)).not.toBeInTheDocument();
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

    await expect.element(page.getByText('No archived items yet')).toBeVisible();
  });
});
