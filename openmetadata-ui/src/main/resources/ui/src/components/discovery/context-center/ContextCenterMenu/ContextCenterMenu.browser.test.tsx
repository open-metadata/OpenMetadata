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
 * The AI-mode Context Center menu: Articles opens into folders, articles and
 * sub-articles, Documents into folders and files. Each level loads when it opens,
 * lists its first few items and links to the rest, keeps the open item in view,
 * and offers + only to people who may create. Real shell; only the network is
 * mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Folder } from '../../../../generated/entity/data/folder';
import {
  KnowledgePage,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../../test/browser/app-mode/appMode';
import { serveNoContentDrafts } from '../../../../test/browser/fixtures/contentDrafts';
import {
  FILES_API,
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
  makeQuickLink,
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
const ACTIVE_ITEM = 'ask-sub-panel__item--active';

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
  serveNoContentDrafts();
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
  test('Articles opens into folders and articles without their domains, loading each level as it opens', async () => {
    const { server } = await openMenu({
      pages: [policies, creditRisk, onboarding],
    });
    const levels = () =>
      server.hierarchy.map(({ searchParams }) => searchParams);

    await expect.element(row('menu-page-Policies')).toBeVisible();
    await expect.element(row('menu-page-Onboarding')).toBeVisible();
    await expect
      .element(page.getByTestId('articles-menu-tree'))
      .not.toHaveTextContent('Finance');
    expect(levels().some((params) => params.has('parent'))).toBe(false);

    await expand('menu-page-Policies');

    await expect.element(row('menu-page-Credit risk')).toBeVisible();
    expect(currentUrl()).toBe(ARTICLES_URL);
  });

  test('a folder name filters the Articles list to it and opens it in the menu', async () => {
    await openMenu({ pages: [policies, creditRisk] });
    await userEvent.click(row('menu-page-Policies').getByText('Policies'));

    await expect
      .poll(currentUrl)
      .toBe(`${ARTICLES_URL}?folder=${policies.fullyQualifiedName}`);
    await expect.element(row('menu-page-Credit risk')).toBeVisible();

    await networkIdle();
  });

  test('a quick link opens the address it leads to and stays on the page', async () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null);
    onTestFinished(() => open.mockRestore());
    const { server } = await openMenu({
      pages: [
        makeQuickLink(1, 'https://docs.example.com/', {
          displayName: 'Handbook',
        }),
      ],
    });
    await userEvent.click(row('menu-page-Handbook').getByText('Handbook'));

    await expect
      .poll(() => open.mock.calls)
      .toEqual([
        ['https://docs.example.com/', '_blank', 'noopener,noreferrer'],
      ]);
    expect(currentUrl()).toBe(ARTICLES_URL);
    expect(server.creates).toEqual([]);
  });

  test('a level lists its first three articles and links to the rest', async () => {
    await openMenu({ pages: many(7, (i) => inFinance(i + 10)) });

    const all = row('menu-all-articles-articles');

    await expect.element(all).toHaveTextContent('All 7 articles');
    expect(
      page
        .getByTestId('articles-menu-tree')
        .getByRole('row', { name: /^PW Article/ })
        .elements()
    ).toHaveLength(3);

    await userEvent.click(all.getByText('All 7 articles'));

    await expect.poll(currentUrl).toBe(ARTICLES_URL);

    await networkIdle();
  });

  test('the link to the rest counts nested articles and leaves out folders', async () => {
    const articles = many(6, (i) => inFinance(i + 10));
    await openMenu({
      pages: [policies, creditRisk, ...articles],
    });

    // Six at the top and one inside the folder, as the list then shows.
    await expect
      .element(row('menu-all-articles-articles'))
      .toHaveTextContent('All 7 articles');
  });

  test('folders past the first eight are shown on request and put away again', async () => {
    const folders = many(10, (i) =>
      makeFolderPage(i, { domains: [FINANCE], displayName: `Folder ${i}` })
    );
    await openMenu({ pages: folders });

    await expect.element(row('menu-page-Folder 8')).toBeInTheDocument();
    expect(row('menu-page-Folder 9').elements()).toHaveLength(0);

    await userEvent.click(
      row('menu-more-folders-articles').getByText('2 more folders')
    );

    await expect.element(row('menu-page-Folder 10')).toBeInTheDocument();

    await userEvent.click(
      row('menu-fewer-folders-articles').getByText('Show fewer folders')
    );

    await expect.element(row('menu-page-Folder 9')).not.toBeInTheDocument();
  });

  test('a level that could not be loaded says so and loads when asked again', async () => {
    await openMenu({ pages: [policies, creditRisk] });
    worker.use(
      http.get(
        '/api/v1/contextCenter/pages/search/hierarchy',
        () => HttpResponse.json({ code: 500 }, { status: 500 }),
        { once: true }
      )
    );
    await expand('menu-page-Policies');
    const failed = row('menu-tree-failed');

    await expect.element(failed).toHaveTextContent('Try again');

    await userEvent.click(failed);

    await expect.element(row('menu-page-Credit risk')).toBeVisible();
    await expect.element(failed).not.toBeInTheDocument();
  });

  test('+ on a folder offers an article or a folder inside it', async () => {
    const { server } = await openMenu({ pages: [policies, creditRisk] });

    await expect
      .element(row('menu-page-Policies-count'))
      .toHaveTextContent('1');

    await userEvent.hover(row('menu-page-Policies'));
    await userEvent.click(row('menu-page-Policies-add'));
    await userEvent.click(row('menu-page-Policies-add-new-folder'));
    const dialog = page.getByRole('dialog');
    await userEvent.fill(dialog.getByRole('textbox'), 'Lending');
    await userEvent.click(page.getByTestId('create-folder-btn'));

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0]).toMatchObject({
      // Its name is part of addresses, so what was typed is not used for it.
      name: expect.stringMatching(/^Folder_\w+$/),
      displayName: 'Lending',
      pageType: PageType.FOLDER,
      parent: { id: policies.id, type: 'page' },
    });

    await networkIdle();
  });

  test('opening an article opens the tree down to it even when it is past the first few', async () => {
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

    await networkIdle();
  });

  test('opening an article marks its own row, not Articles, and shows its sub-articles', async () => {
    const parent = inFinance(1);
    const sub = childOf(
      inFinance(2, {
        displayName: 'Exceptions',
        fullyQualifiedName: `${parent.fullyQualifiedName}.exceptions`,
      }),
      parent
    );
    await openMenu({ pages: [parent, sub] });

    await expect.element(item('articles')).toHaveClass(ACTIVE_ITEM);

    await userEvent.click(
      row('menu-page-PW Article 1').getByText('PW Article 1')
    );

    await expect.element(row('menu-page-Exceptions')).toBeVisible();
    await expect.element(item('articles')).not.toHaveClass(ACTIVE_ITEM);

    await networkIdle();
  });

  test('an empty folder opens to say it holds no articles', async () => {
    await openMenu({ pages: [policies] });
    await expand('menu-page-Policies');

    await expect
      .element(row('menu-tree-empty'))
      .toHaveTextContent('No Articles');
  });

  test('the Articles tree is open on its list and can be closed there', async () => {
    await openMenu({ pages: [onboarding] });

    await expect.element(row('menu-page-Onboarding')).toBeVisible();

    await userEvent.click(toggle('articles'));

    await expect.element(row('menu-page-Onboarding')).not.toBeInTheDocument();
  });

  test('+ on Articles leads to the New article page, which says who will see it', async () => {
    const { server } = await openMenu({ pages: [policies] });
    await userEvent.hover(item('articles'));
    await userEvent.click(row('menu-articles-add'));
    await userEvent.click(row('menu-articles-add-new-article'));

    await expect
      .poll(() => window.location.pathname)
      .toBe('/context-center/new-article');
    expect(server.creates).toHaveLength(0);
  });

  test('+ on an article creates a sub-article under it', async () => {
    const { server } = await openMenu({ pages: [inFinance(1)] });
    await userEvent.hover(row('menu-page-PW Article 1'));
    await userEvent.click(page.getByTestId('menu-page-PW Article 1-add'));

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0]).toMatchObject({
      pageType: PageType.ARTICLE,
      parent: { id: inFinance(1).id, type: 'page' },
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

  test('a document restored from the archive joins the open tree', async () => {
    const reports = makeFolder(1, { name: 'reports' });
    const audit = makeContextFile(1, { name: 'audit.pdf' }, reports);
    const kept = makeContextFile(2, { name: 'kept.pdf' }, reports);
    await openMenu({ folders: [reports], files: [audit, kept] });
    await fetch(`${FILES_API}/${audit.id}`, { method: 'DELETE' });
    await userEvent.click(toggle('documents'));
    await expand('menu-folder-reports');

    await expect.element(row('menu-file-kept.pdf')).toBeVisible();
    expect(row('menu-file-audit.pdf').elements()).toHaveLength(0);

    await userEvent.click(item('archive'));
    await userEvent.click(page.getByRole('tab', { name: 'Documents' }));
    await userEvent.click(page.getByTestId('restore-btn'));

    await expect.element(row('menu-file-audit.pdf')).toBeVisible();
  });

  test('a folder added on Overview joins the open tree', async () => {
    await openMenu({ files: [makeContextFile(1)] });
    await userEvent.click(toggle('documents'));

    await expect.element(page.getByText('No Folders')).toBeVisible();

    await userEvent.click(item('dashboard'));
    await userEvent.click(page.getByRole('button', { name: 'New Folder' }));
    await userEvent.fill(
      page.getByTestId('folder-name-input').getByRole('textbox'),
      'invoices'
    );
    await userEvent.click(page.getByTestId('create-folder-btn'));

    await expect.element(row('menu-folder-invoices')).toBeVisible();
  });

  test('+ on a document folder uploads into it, and the next upload goes to the top again', async () => {
    const { drive } = await openMenu({
      folders: [makeFolder(1, { name: 'reports' })],
    });
    const upload = async (name: string) => {
      await userEvent.upload(
        page.getByTestId('file-upload-input'),
        new File(['a,b'], name, { type: 'text/csv' })
      );
      await userEvent.click(page.getByRole('button', { name: 'Attach Files' }));
    };
    await userEvent.click(toggle('documents'));
    await userEvent.hover(row('menu-folder-reports'));
    await userEvent.click(row('menu-folder-reports-add'));
    await upload('in-folder.csv');

    await expect
      .poll(() => drive.sent.uploads)
      .toMatchObject([{ name: 'in-folder.csv', folder: 'reports' }]);
    await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();

    await userEvent.click(row('menu-documents-add'));
    await userEvent.click(row('menu-documents-add-upload'));
    await upload('at-the-top.csv');

    await expect.poll(() => drive.sent.uploads.length).toBe(2);
    expect(drive.sent.uploads[1].folder).toBeUndefined();
  });

  test('a person who may not create sees no +', async () => {
    await openMenu(
      { pages: [inFinance(1)], folders: [makeFolder(1, { name: 'reports' })] },
      DATA_CONSUMER
    );
    await userEvent.click(toggle('documents'));

    await expect.element(row('menu-page-PW Article 1')).toBeVisible();
    await expect.element(row('menu-folder-reports')).toBeVisible();
    expect(
      document.querySelectorAll('[data-testid^="menu-"][data-testid$="-add"]')
    ).toHaveLength(0);
  });

  test('the open levels stay open while moving to another Context Center page', async () => {
    await openMenu({ pages: [policies, creditRisk] });

    await expect.element(row('menu-page-Policies')).toBeVisible();

    await userEvent.click(item('documents'));

    await expect.poll(currentUrl).toBe('/context-center/documents');
    await expect.element(row('menu-page-Policies')).toBeVisible();

    await networkIdle();
  });
});
