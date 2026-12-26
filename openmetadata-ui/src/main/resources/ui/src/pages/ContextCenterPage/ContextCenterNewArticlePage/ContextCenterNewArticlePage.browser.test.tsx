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
 * Starting an article in AI mode: described to an agent, from a template or from a file. The
 * whole signed-in app is real; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { SaveContentDraft } from '../../../generated/api/data/saveContentDraft';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import { articleBody } from '../../../test/browser/app-mode/articlePage';
import { servePickers } from '../../../test/browser/entity-matrix/entityMatrix';
import { serveNoContentDrafts } from '../../../test/browser/fixtures/contentDrafts';
import { DOMAINS, serveDomains } from '../../../test/browser/fixtures/domains';
import {
  makeFolderPage,
  servePages,
} from '../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
  Persona,
  servePersona,
} from '../../../test/browser/fixtures/personas';
import { EMPTY_LIST, worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { renderAiApp } from '../../../test/browser/renderWithApp';
import { withToasts } from '../../../test/browser/session';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const NEW_ARTICLE_URL = '/context-center/new-article';
const FIRST_LOAD = { timeout: scaled(60_000) };

const title = () => page.getByTestId('article-title');
const domain = () => page.getByTestId('article-domain');
const template = (name: string) => page.getByTestId(`article-template-${name}`);
const importButton = (name: string) =>
  page.getByRole('button', { name, exact: true });
const chooseFile = (name: string, content: string) =>
  userEvent.upload(
    page.getByTestId('article-import-file'),
    new File([content], name)
  );

/** Keeps the first draft of the article that is created and serves it back to its page. */
const serveFirstDraft = () => {
  const saves: SaveContentDraft[] = [];
  const draft = (id: unknown) => ({
    entityId: id,
    base: 'published-0',
    publishedBase: 'published-0',
    content: saves.at(-1)?.content ?? '',
    ...(saves.length > 0 && { revision: `revision-${saves.length}` }),
  });
  worker.use(
    http.get('/api/v1/contentDrafts/page/:id', ({ params }) =>
      HttpResponse.json(draft(params.id))
    ),
    http.put('/api/v1/contentDrafts/page/:id', async ({ params, request }) => {
      saves.push((await request.json()) as SaveContentDraft);

      return HttpResponse.json(draft(params.id));
    })
  );

  return saves;
};

const open = async ({
  persona = ADMIN as Persona,
  hasAgent = false,
  search = '',
  pages = [] as KnowledgePage[],
} = {}) => {
  serveShellChrome();
  servePickers();
  serveDomains();
  const server = servePages(pages);
  servePersona(persona);
  serveNoContentDrafts();
  const drafts = serveFirstDraft();
  worker.use(
    http.get('/api/v1/inlineReviews/agent', () =>
      HttpResponse.json({
        available: hasAgent,
        ...(hasAgent && {
          agent: { id: 'a1', type: 'bot', name: 'writer-bot' },
        }),
      })
    ),
    http.get('/api/v1/contextCenter/drive/:kind', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user))
  );
  await renderAiApp(`${NEW_ARTICLE_URL}${search}`, persona.user, withToasts());

  return { drafts, server };
};

const openReady = async (options?: Parameters<typeof open>[0]) => {
  const served = await open(options);

  await expect
    .element(page.getByRole('heading', { name: 'New article' }), FIRST_LOAD)
    .toBeVisible();

  await networkIdle();

  return served;
};

describe('The New article page', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('a template opens a new article with its text as a draft', async () => {
    const { drafts, server } = await openReady();
    await userEvent.click(template('policy'));

    await expect
      .element(articleBody().getByRole('heading', { name: 'Rules' }))
      .toBeVisible();

    expect(server.creates).toHaveLength(1);
    expect(server.creates[0]).toMatchObject({
      description: '',
      displayName: '',
      pageType: 'Article',
    });
    expect(drafts[0].base).toBe('published-0');
    expect(drafts[0].content).toContain(
      '<div data-level="must" data-type="rule">State what must always happen.</div>'
    );

    await networkIdle();
  });

  test('an agent drafts the article from a description', async () => {
    const briefs: unknown[] = [];
    worker.use(
      http.post('/api/v1/articleStarts/agentDraft', async ({ request }) => {
        briefs.push(await request.json());

        return HttpResponse.json({
          title: 'Refund rate',
          markdown: '## Formula\n\nRefunds over orders.',
          sources: [],
        });
      })
    );
    await openReady({ hasAgent: true });
    const draftIt = page.getByRole('button', { name: 'Draft it' });

    await expect.element(draftIt).toBeDisabled();

    await userEvent.fill(
      page.getByLabelText('Describe the article'),
      ' how we count refunds '
    );
    await userEvent.click(draftIt);

    await expect.element(title()).toHaveValue('Refund rate');
    await expect
      .element(articleBody())
      .toHaveTextContent('Refunds over orders.');

    expect(briefs).toEqual([{ brief: 'how we count refunds' }]);

    await networkIdle();
  });

  test('leaving while the agent writes makes no article and stays where the person went', async () => {
    let isAsked = false;
    let answer: () => void = () => undefined;
    const answered = new Promise<void>((resolve) => {
      answer = resolve;
    });
    worker.use(
      http.post('/api/v1/articleStarts/agentDraft', async () => {
        isAsked = true;
        await answered;

        return HttpResponse.json({
          title: 'Refund rate',
          markdown: 'Refunds over orders.',
          sources: [],
        });
      })
    );
    const { server } = await openReady({ hasAgent: true });
    await userEvent.fill(
      page.getByLabelText('Describe the article'),
      'how we count refunds'
    );
    await userEvent.click(page.getByRole('button', { name: 'Draft it' }));

    await expect.poll(() => isAsked).toBe(true);

    await userEvent.click(page.getByTestId('ask-sub-panel-item-documents'));

    await expect
      .element(page.getByTestId('context-center-documents-page'), FIRST_LOAD)
      .toBeVisible();

    answer();
    await networkIdle();

    expect(server.creates).toHaveLength(0);
    await expect.element(title()).not.toBeInTheDocument();
  });

  test('nobody is offered a draft where no agent can write one', async () => {
    await openReady();

    await expect
      .element(page.getByLabelText('Describe the article'))
      .not.toBeInTheDocument();
  });

  test('the article goes in the domain that is chosen', async () => {
    const { server } = await openReady();

    await expect.element(domain()).toHaveTextContent('No domain');
    await expect.element(page.getByText('Everyone will see it.')).toBeVisible();

    await userEvent.click(domain());
    await userEvent.click(page.getByText('PW Domain 2'));

    await expect.element(domain()).toHaveTextContent('PW Domain 2');
    await expect
      .element(page.getByText('Only people in this domain will see it.'))
      .toBeVisible();

    await userEvent.click(template('blank'));

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0].domains).toEqual([DOMAINS[1].fullyQualifiedName]);

    await networkIdle();
  });

  test('an article under a folder takes the folder’s domain', async () => {
    const folder = makeFolderPage(1, {
      displayName: 'Policies',
      domains: [{ id: DOMAINS[0].id, type: 'domain', name: 'Finance' }],
    });
    const { server } = await openReady({
      pages: [folder],
      search: `?folder=${folder.fullyQualifiedName}`,
    });

    await expect.element(domain()).toHaveTextContent('Finance');
    await expect.element(domain()).toBeDisabled();

    await userEvent.click(template('blank'));

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0].parent).toEqual({ id: folder.id, type: 'page' });
    expect(server.creates[0].domains).toBeUndefined();

    await networkIdle();
  });

  test('a folder that is gone says so instead of offering to write in it', async () => {
    await open({ search: '?folder=Gone' });

    await expect
      .element(page.getByTestId('missing-folder'), FIRST_LOAD)
      .toHaveTextContent('Couldn’t open this folder');
    await expect.element(template('blank')).not.toBeInTheDocument();
  });

  test('a page exported from Notion becomes an article', async () => {
    await openReady();
    await userEvent.click(importButton('Notion'));

    await expect
      .element(page.getByRole('dialog', { name: 'Import from Notion' }))
      .toBeVisible();

    await chooseFile(
      'export.md',
      '# Refunds\n\n- Five days\n\n![Flow](images/flow.png)'
    );

    await expect
      .element(page.getByText('1 picture was left out', { exact: false }))
      .toBeVisible();

    await expect.element(title()).toHaveValue('Refunds');
    await expect
      .element(articleBody().getByRole('listitem'))
      .toHaveTextContent('Five days');

    await networkIdle();
  });

  test('a Word document becomes an article', async () => {
    worker.use(
      http.post('/api/v1/articleStarts/wordDocument', () =>
        HttpResponse.json({
          title: 'Refund policy',
          content: '<h2>Scope</h2><p>All orders.</p>',
          omittedPictures: 0,
        })
      )
    );
    await openReady();
    await chooseFile('policy.docx', 'word');

    await expect.element(title()).toHaveValue('Refund policy');
    await expect
      .element(articleBody().getByRole('heading', { name: 'Scope' }))
      .toBeVisible();

    await networkIdle();
  });

  test('a file that can not be read creates nothing', async () => {
    const { server } = await openReady();
    await chooseFile('old.doc', 'binary');

    await expect.element(template('blank')).toBeEnabled();

    expect(server.creates).toHaveLength(0);
  });

  test('someone who may not create articles is told so', async () => {
    await open({ persona: DENIED_EVERY_OPERATION });

    await expect
      .element(page.getByText('Access Denied'), FIRST_LOAD)
      .toBeVisible();
    await expect.element(template('blank')).not.toBeInTheDocument();
  });
});
