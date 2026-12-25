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
 * The AI-mode Context Center menu: Articles opens into domains, folders and
 * articles, Documents into folders and files. Each level loads when it opens,
 * lists its first few items and links to the rest, keeps the open item in view,
 * and offers + only to people who may create. Real shell; only the network is
 * mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Folder } from '../../../../generated/entity/data/folder';
import {
  KnowledgePage,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../../test/browser/app-mode/appMode';
import {
  folderRef,
  makeContextFile,
  makeFolder,
  serveDrive,
} from '../../../../test/browser/fixtures/contextFiles';
import { many } from '../../../../test/browser/fixtures/entities';
import {
  childOf,
  makeArticle,
  makeFolderPage,
  servePages,
} from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../../../test/browser/fixtures/personas';
import { worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import {
  currentUrl,
  renderAiApp,
} from '../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';

const ARTICLES_URL = '/context-center/articles';

const FINANCE = {
  id: '8e3f4a5b-0000-4000-8000-0000000000f1',
  type: 'domain',
  name: 'Finance',
  fullyQualifiedName: 'Finance',
};

const inFinance = (index: number, overrides: Partial<KnowledgePage> = {}) =>
  makeArticle(index, { domains: [FINANCE], ...overrides });

const policies = inFinance(1, {
  name: 'policies',
  fullyQualifiedName: 'policies',
  displayName: 'Policies',
  pageType: PageType.FOLDER,
});
const creditRisk = childOf(
  inFinance(2, {
    name: 'credit_risk',
    fullyQualifiedName: 'policies.credit_risk',
    displayName: 'Credit risk',
  }),
  policies
);
const onboarding = makeArticle(3, { displayName: 'Onboarding' });

const item = (key: string) => page.getByTestId(`ask-sub-panel-item-${key}`);
const toggle = (key: string) =>
  page.getByTestId(`ask-sub-panel-item-${key}-toggle`);
const row = (testId: string) => page.getByTestId(testId);
const expand = (testId: string) =>
  userEvent.click(row(testId).getByRole('button', { name: 'Expand' }));

/** What the shell and the pages behind the menu read besides articles and documents. */
const serveSurroundings = (persona: Persona) => {
  serveShellChrome();
  servePersona(persona);
  // The bookmarks widget reads what the signed-in user follows.
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user))
  );
};

const openMenu = async (
  {
    pages = [],
    folders = [],
    files = [],
  }: {
    pages?: KnowledgePage[];
    folders?: Folder[];
    files?: ReturnType<typeof makeContextFile>[];
  },
  persona: Persona = ADMIN
) => {
  serveSurroundings(persona);
  const drive = serveDrive({ files, folders });
  const server = servePages(pages);
  await renderAiApp(ARTICLES_URL, persona.user);

  await expect
    .element(item('articles'), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();

  return { drive, server };
};

describe('Context Center menu trees', suiteTimeout(90_000), () => {
  test('Articles opens into domains, then folders, then articles, loading each level as it opens', async () => {
    const { server } = await openMenu({
      pages: [policies, creditRisk, onboarding],
    });
    const levels = () =>
      server.hierarchy.map(({ searchParams }) => searchParams);

    await userEvent.click(toggle('articles'));

    await expect.element(row('menu-domain-Finance')).toBeVisible();
    await expect.element(row('menu-domain-none')).toBeVisible();
    expect(levels().some((params) => params.has('domain'))).toBe(false);

    await expand('menu-domain-Finance');

    await expect.element(row('menu-page-Policies')).toBeVisible();
    expect(levels().some((params) => params.has('parent'))).toBe(false);

    await expand('menu-page-Policies');

    await expect.element(row('menu-page-Credit risk')).toBeVisible();
    expect(currentUrl()).toBe(ARTICLES_URL);
  });

  test('a folder name opens the Articles list filtered to it and highlights the row', async () => {
    await openMenu({ pages: [policies, creditRisk] });
    await userEvent.click(toggle('articles'));
    await expand('menu-domain-Finance');
    await userEvent.click(row('menu-page-Policies').getByText('Policies'));

    await expect
      .poll(currentUrl)
      .toBe(`${ARTICLES_URL}?folder=${policies.fullyQualifiedName}`);

    await networkIdle();
  });

  test('a level lists its first five articles and links to the rest', async () => {
    await openMenu({ pages: many(7, (i) => inFinance(i + 10)) });
    await userEvent.click(toggle('articles'));
    await expand('menu-domain-Finance');

    const all = row('menu-all-articles-domain:Finance');

    await expect.element(all).toHaveTextContent('All 7 articles');
    expect(
      page
        .getByTestId('articles-menu-tree')
        .getByRole('row', { name: /^PW Article/ })
        .elements()
    ).toHaveLength(5);

    await userEvent.click(all.getByText('All 7 articles'));

    await expect.poll(currentUrl).toBe(`${ARTICLES_URL}?domain=Finance`);

    await networkIdle();
  });

  test('the link to the rest counts nested articles and leaves out folders', async () => {
    const articles = many(6, (i) => inFinance(i + 10));
    await openMenu({
      pages: [policies, creditRisk, ...articles],
    });
    await userEvent.click(toggle('articles'));
    await expand('menu-domain-Finance');

    // Six at the top of the domain and one inside its folder, as the list then shows.
    await expect
      .element(row('menu-all-articles-domain:Finance'))
      .toHaveTextContent('All 7 articles');
  });

  test('folders past the first page are reached from the menu', async () => {
    const folders = many(26, (i) =>
      makeFolderPage(i, { domains: [FINANCE], displayName: `Folder ${i}` })
    );
    await openMenu({ pages: folders });
    await userEvent.click(toggle('articles'));
    await expand('menu-domain-Finance');

    await expect.element(row('menu-page-Folder 25')).toBeInTheDocument();
    expect(row('menu-page-Folder 26').elements()).toHaveLength(0);

    await userEvent.click(
      row('menu-more-folders-domain:Finance').getByText('Show more')
    );

    await expect.element(row('menu-page-Folder 26')).toBeInTheDocument();
    await expect
      .element(row('menu-more-folders-domain:Finance'))
      .not.toBeInTheDocument();
  });

  test('opening an article opens the tree down to it even when it is past the first five', async () => {
    const siblings = many(6, (i) =>
      childOf(
        inFinance(i + 20, {
          name: `sibling_${i}`,
          fullyQualifiedName: `policies.sibling_${i}`,
          displayName: `Sibling ${i}`,
        }),
        policies
      )
    );
    serveSurroundings(ADMIN);
    serveDrive();
    servePages([policies, ...siblings, creditRisk]);
    await renderAiApp(
      `${ARTICLES_URL}/${creditRisk.fullyQualifiedName}`,
      ADMIN.user
    );

    await expect
      .element(row('menu-page-Credit risk'), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect.element(row('menu-page-Sibling 1')).toBeVisible();
    expect(row('menu-domain-none').elements()).toHaveLength(0);

    await networkIdle();
  });

  test('+ on an article creates a sub-article under it in its domain', async () => {
    const { server } = await openMenu({ pages: [inFinance(1)] });
    await userEvent.click(toggle('articles'));
    await expand('menu-domain-Finance');
    await userEvent.hover(row('menu-page-PW Article 1'));
    await userEvent.click(page.getByTestId('menu-page-PW Article 1-add'));

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0]).toMatchObject({
      pageType: PageType.ARTICLE,
      parent: { id: inFinance(1).id, type: 'page' },
      domains: ['Finance'],
    });

    await networkIdle();
  });

  test('Documents opens into folders, subfolders and files with their type', async () => {
    const reports = makeFolder(1, { name: 'reports' });
    const quarterly = makeFolder(2, {
      name: 'quarterly',
      fullyQualifiedName: 'reports.quarterly',
      parent: folderRef(reports),
    });
    const audit = makeContextFile(
      1,
      { name: 'audit.pdf', fileExtension: 'pdf' },
      quarterly
    );
    const { drive } = await openMenu({
      folders: [reports, quarterly],
      files: [audit],
    });
    await userEvent.click(toggle('documents'));

    await expect.element(row('menu-folder-reports')).toBeVisible();
    expect(row('menu-folder-quarterly').elements()).toHaveLength(0);
    expect(
      drive.sent.folderLists.some((url) => url.searchParams.has('parentId'))
    ).toBe(false);

    await expand('menu-folder-reports');
    await expand('menu-folder-quarterly');

    await expect
      .element(row('menu-file-audit.pdf'))
      .toHaveTextContent(/audit\.pdf\s*PDF/);
  });

  test('a person who may not create sees no +', async () => {
    await openMenu(
      { pages: [inFinance(1)], folders: [makeFolder(1, { name: 'reports' })] },
      DATA_CONSUMER
    );
    await userEvent.click(toggle('articles'));
    await expand('menu-domain-Finance');
    await userEvent.click(toggle('documents'));

    await expect.element(row('menu-page-PW Article 1')).toBeVisible();
    await expect.element(row('menu-folder-reports')).toBeVisible();
    expect(
      document.querySelectorAll('[data-testid^="menu-"][data-testid$="-add"]')
    ).toHaveLength(0);
  });

  test('the open levels stay open while moving to another Context Center page', async () => {
    await openMenu({ pages: [policies, creditRisk] });
    await userEvent.click(toggle('articles'));
    await expand('menu-domain-Finance');

    await expect.element(row('menu-page-Policies')).toBeVisible();

    await userEvent.click(item('documents'));

    await expect.poll(currentUrl).toBe('/context-center/documents');
    await expect.element(row('menu-page-Policies')).toBeVisible();

    await networkIdle();
  });
});
