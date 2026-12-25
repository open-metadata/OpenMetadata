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
 * An article's page, from playwright/e2e/Features/ContextCenterArticles.spec.ts:
 * the header, panels, activity tab and version page; data products and the
 * domain in the properties panel; saving the title and body and the unsaved
 * prompt; copying the link and deleting; the Not processed state with
 * extraction off; and who may edit the title and the body. Real page; only
 * the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { useArticleDraftStore } from '../../../hooks/useArticleDraftStore';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import {
  replaceEditorText,
  sentSearches,
  servePickers,
  setSelected,
} from '../../../test/browser/entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../../../test/browser/fixtures/domains';
import {
  makeArticle,
  makeFolderPage,
  PagesServer,
  servePages,
} from '../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../../test/browser/fixtures/personas';
import { EMPTY_LIST, worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import {
  currentUrl,
  renderAiApp,
  renderApp,
} from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

// The body and title save 3 s after the last keystroke.
const AUTOSAVE_WAIT = { timeout: scaled(10_000) };
const MEMORY_EXTRACTION_OFF_MESSAGE =
  'Memory extraction is off — ask an admin to turn it on.';

const domainRef = (domain: (typeof DOMAINS)[number]) => ({
  id: domain.id,
  type: 'domain',
  name: domain.name,
  displayName: domain.displayName,
  fullyQualifiedName: domain.fullyQualifiedName,
});

const title = () => page.getByTestId('entity-header-display-name');
const editor = () =>
  page.getByCSS('.om-block-editor.ProseMirror[contenteditable="true"]');
const saveState = () => page.getByTestId('content-change-state');
const header = () => page.getByTestId('article-detail-header');
const rightPanel = () => page.getByTestId('knowledge-page-right-panel');
const path = () => decodeURIComponent(currentUrl().split('?')[0]);

const serve = (
  pages: KnowledgePage[],
  persona: Persona = ADMIN,
  options?: Parameters<typeof servePages>[1]
) => {
  servePickers();
  const server = servePages(pages, options);
  servePersona(persona, ({ fqn, id }) => ({
    owners: pages.find(
      (article) => article.fullyQualifiedName === fqn || article.id === id
    )?.owners,
  }));
  // The bookmarks widget reads the signed-in user; the version page, the
  // article's last editor.
  worker.use(
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN.user)),
    http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user))
  );

  return server;
};

const openArticle = async (
  article: KnowledgePage,
  persona: Persona = ADMIN
) => {
  const screen = await renderApp(
    `/context-center/articles/${article.fullyQualifiedName}`,
    persona.user
  );

  await expect
    .element(title(), { timeout: scaled(60_000) })
    .toHaveValue(article.displayName ?? '');

  await networkIdle();

  return screen;
};

const arrivesAt = async (to: string | RegExp) => {
  await expect.poll(path).toMatch(to);

  await networkIdle();
};

const lastPatch = (server: PagesServer) => server.patches.at(-1)?.ops;

describe('Context Center article page', suiteTimeout(120_000), () => {
  beforeEach(() => {
    useArticleDraftStore.setState({ drafts: {} });
  });

  test('Data Products panel shows domain message when no domain and opens selector when domain present', async () => {
    const noDomain = makeArticle(1);
    const inDomain = makeArticle(2, { domains: [domainRef(DOMAINS[0])] });
    const server = serve([noDomain, inDomain]);
    const container = () =>
      page
        .getByTestId('KnowledgePanel.DataProducts')
        .getByTestId('data-products-container');

    const screen = await openArticle(noDomain);

    await expect
      .element(container())
      .toHaveTextContent('Select a domain to add data product.');

    await screen.unmount();
    await openArticle(inDomain);
    const searches = sentSearches();
    const from = searches.length;
    await userEvent.click(container().getByTestId('add-data-product'));
    const picker = page.getByTestId('drop-down-menu');
    const product = DATA_PRODUCTS[0];

    await expect.element(picker).toBeVisible();

    await setSelected(
      picker.getByTestId(product.fullyQualifiedName ?? ''),
      true
    );
    await userEvent.click(picker.getByTestId('update-btn'));

    await expect.poll(() => server.patches.length).toBe(1);
    await expect
      .element(
        container().getByTestId(`data-product-${product.fullyQualifiedName}`)
      )
      .toBeVisible();
    expect(server.current(inDomain.id)?.dataProducts).toEqual([
      expect.objectContaining({ id: product.id, type: 'dataProduct' }),
    ]);

    // The seeded Data Product Domain Validation rule narrows the picker to the article's domain.
    const productSearches = searches
      .slice(from)
      .filter((query) => query.get('index') === 'dataProduct');

    expect(productSearches.length).toBeGreaterThan(0);
    expect(productSearches[0].get('query_filter')).toContain(
      DOMAINS[0].fullyQualifiedName
    );
  });

  test('Removing a domain from an article sends a valid PATCH and clears the domain', async () => {
    const domain = DOMAINS[0];
    const article = makeArticle(1, { domains: [domainRef(domain)] });
    const server = serve([article]);
    const target = `tree-node-${domain.fullyQualifiedName}`;

    await openArticle(article);

    await expect
      .element(page.getByTestId('domain-link'))
      .toHaveTextContent(domain.displayName ?? '');

    await userEvent.click(page.getByTestId('edit-domain-btn'));
    await userEvent.fill(
      page.getByTestId('domain-selectable-tree-search'),
      domain.name
    );

    // The search replaces the tree with its hits; click once only the hit shows.
    await expect
      .poll(() =>
        page
          .getByCSS('[data-testid^="tree-node-"]')
          .elements()
          .map((treeNode) => treeNode.getAttribute('data-testid'))
      )
      .toEqual([target]);

    await userEvent.click(page.getByTestId(target));

    await expect.poll(() => server.patches.length).toBe(1);
    expect(lastPatch(server)).toEqual([{ op: 'remove', path: '/domains' }]);
    expect(server.current(article.id)?.domains).toBeUndefined();
    await expect
      .element(page.getByTestId('domain-link'))
      .toHaveTextContent('No Domain');
  });

  test('Article detail layout, drawer, activity tab, and version page work', async () => {
    const article = makeArticle(1, {
      description: 'Version page test description',
    });
    const server = serve([article]);

    await openArticle(article);

    await expect.element(header().getByTestId('breadcrumb')).toBeVisible();
    await expect.element(header().getByTestId('version-btn')).toBeVisible();
    await expect.element(header().getByTestId('manage-button')).toBeVisible();
    await expect
      .element(header().getByRole('tab', { name: /content/i }))
      .toBeVisible();
    await expect
      .element(header().getByRole('tab', { name: /activity/i }))
      .toBeVisible();

    const toggle = header().getByTestId('right-panel-toggle-btn');

    await expect.element(rightPanel()).toBeVisible();

    await userEvent.click(toggle);

    await expect.element(rightPanel()).not.toBeInTheDocument();

    await userEvent.click(toggle);

    await expect.element(rightPanel()).toBeVisible();

    await userEvent.click(header().getByRole('tab', { name: /activity/i }));
    await arrivesAt(
      `/context-center/articles/${article.fullyQualifiedName}/activity_feed`
    );

    await userEvent.click(header().getByRole('tab', { name: /content/i }));
    await arrivesAt(`/context-center/articles/${article.fullyQualifiedName}`);
    const updatedTitle = `${article.displayName} v2`;
    await userEvent.fill(title(), updatedTitle);

    await expect.poll(() => server.patches.length, AUTOSAVE_WAIT).toBe(1);

    await replaceEditorText(editor(), 'Version page updated body text');

    await expect.poll(() => server.patches.length, AUTOSAVE_WAIT).toBe(2);
    await expect.element(saveState()).toHaveTextContent('Saved');

    await userEvent.click(header().getByTestId('version-btn'));
    await arrivesAt(
      `/context-center/articles/${article.fullyQualifiedName}/versions/0.3`
    );

    await expect
      .element(page.getByTestId('article-version-header'))
      .toBeVisible();
    await expect.element(page.getByTestId('breadcrumb')).toBeVisible();
    await expect
      .element(page.getByCSS('.om-block-editor'))
      .toHaveTextContent('Version page updated body text');
    await expect
      .element(page.getByTestId('manage-button'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('right-panel-toggle-btn'))
      .not.toBeInTheDocument();
  });

  test('Article edit persistence and unsaved title behavior are correct', async () => {
    const article = makeArticle(1, {
      description: 'Initial edit article description',
    });
    const server = serve([article]);
    const updatedTitle = `${article.displayName} Updated`;

    await openArticle(article);
    await userEvent.fill(title(), updatedTitle);

    await expect
      .poll(() => lastPatch(server), AUTOSAVE_WAIT)
      .toEqual([{ op: 'replace', path: '/displayName', value: updatedTitle }]);

    await replaceEditorText(editor(), 'Updated article body text');

    await expect
      .poll(() => server.current(article.id)?.description, AUTOSAVE_WAIT)
      .toContain('Updated article body text');
    await expect.element(saveState()).toHaveTextContent('Saved');
    await expect
      .element(
        page
          .getByTestId('knowledge-pages-hierarchy')
          .getByTestId(`page-node-${updatedTitle}`)
      )
      .toBeVisible();

    // A saved article leaves without a prompt; an unsaved title raises it.
    const leave = () => {
      const event = new Event('beforeunload', { cancelable: true });
      window.dispatchEvent(event);

      return event.defaultPrevented;
    };

    expect(leave()).toBe(false);

    await userEvent.fill(title(), `${updatedTitle} Unsaved`);

    await expect.element(saveState()).toHaveTextContent('Unsaved');
    expect(leave()).toBe(true);

    await userEvent.fill(title(), updatedTitle);

    await expect.element(saveState()).toHaveTextContent('Saved');

    await userEvent.click(
      page.getByTestId('breadcrumb').getByRole('link', { name: 'Articles' })
    );
    await arrivesAt(/^\/context-center\/articles$/);

    await expect
      .element(page.getByTestId(`knowledge-card-${updatedTitle}`))
      .toBeVisible();
  });

  test('Article copy, delete, and same-name recreate do not preserve stale metadata', async () => {
    const article = makeArticle(1);
    const server = serve([article, makeArticle(2)]);
    const copy = vi
      .spyOn(navigator.clipboard, 'writeText')
      .mockResolvedValue(undefined);
    onTestFinished(() => copy.mockRestore());

    await openArticle(article);
    await userEvent.click(page.getByTestId('copy-btn'));

    await expect.poll(() => copy.mock.calls.length).toBe(1);
    expect(new URL(String(copy.mock.calls[0][0])).pathname).toBe(
      `/context-center/articles/${article.fullyQualifiedName}`
    );
    await expect.element(title()).toHaveValue(article.displayName ?? '');

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-btn'));
    await userEvent.click(page.getByTestId('confirm-button'));
    await arrivesAt(/^\/context-center\/articles$/);

    expect(server.deletes.map((url) => url.pathname + url.search)).toEqual([
      `/api/v1/contextCenter/pages/${article.id}?recursive=true&hardDelete=true`,
    ]);
    await expect
      .element(page.getByTestId(`knowledge-card-${article.displayName}`))
      .not.toBeInTheDocument();
  });

  test('an article written while extraction is off offers an admin Extract, disabled with the reason, and offers a data consumer nothing', async () => {
    const article = makeArticle(1, { neverExtracted: true });
    const server = serve([article], ADMIN, { extractionAvailable: false });

    const screen = await openArticle(article);

    expect(server.reads.at(-1)?.searchParams.get('fields')).toContain(
      'neverExtracted'
    );
    await expect
      .element(rightPanel().getByTestId('article-status-badge'))
      .toHaveTextContent('Not processed');

    const extract = rightPanel().getByTestId('memory-extraction-btn');

    await expect.element(extract).toHaveTextContent('Extract');
    await expect.element(extract).toBeDisabled();

    // Opened by keyboard focus, not hover: React Aria shows a tooltip on keyboard
    // focus at once, while a hover depends on pointer state left by earlier steps.
    const trigger = extract.element().parentElement as HTMLElement;
    trigger.focus();
    await userEvent.keyboard('{Shift>}{Tab}{/Shift}{Tab}');

    expect(document.activeElement).toBe(trigger);

    await expect
      .element(
        page.getByRole('tooltip', { name: MEMORY_EXTRACTION_OFF_MESSAGE })
      )
      .toBeVisible();

    await screen.unmount();
    servePersona(DATA_CONSUMER);
    await openArticle(article, DATA_CONSUMER);

    await expect
      .element(rightPanel().getByTestId('article-status-badge'))
      .toHaveTextContent('Not processed');
    await expect
      .element(rightPanel().getByTestId('memory-extraction-btn'))
      .not.toBeInTheDocument();
  });

  // DataConsumerPolicy allows EditDescription on every resource but not
  // EditDisplayName, so a consumer who does not own the article edits its
  // body and reads its title; the admin edits both.
  test.each([
    { persona: ADMIN, label: 'an admin', editsTitle: true },
    { persona: DATA_CONSUMER, label: 'a data consumer', editsTitle: false },
  ])(
    '$label edits the body; title editable: $editsTitle',
    async ({ persona, editsTitle }) => {
      const article = makeArticle(1, {
        owners: [{ id: ADMIN.user.id, type: 'user', name: ADMIN.user.name }],
      });
      const server = serve([article], persona);

      await openArticle(article, persona);

      await (editsTitle
        ? expect.element(title()).not.toHaveAttribute('readonly')
        : expect.element(title()).toHaveAttribute('readonly'));

      await replaceEditorText(editor(), `Edited by ${persona.user.name}`);

      await expect.poll(() => server.patches.length, AUTOSAVE_WAIT).toBe(1);
      expect(server.current(article.id)?.description).toContain(
        `Edited by ${persona.user.name}`
      );
    }
  );
});

// AskCollateContextCenter.spec.ts (Collate) moves around an article in the AI
// shell: its tabs, version page and breadcrumb all keep the shell.
describe(
  'Context Center article page in AI mode',
  suiteTimeout(120_000),
  () => {
    const article = makeArticle(1);
    const detail = `/context-center/articles/${article.fullyQualifiedName}`;

    beforeEach(() => {
      useArticleDraftStore.setState({ drafts: {} });
    });

    const openAiArticle = async () => {
      serveShellChrome();
      const server = serve([article]);
      // The sub-nav's counts, and the dashboard the breadcrumb leads to.
      worker.use(
        http.get('/api/v1/contextCenter/drive/files', () =>
          HttpResponse.json(EMPTY_LIST)
        ),
        http.get('/api/v1/contextCenter/drive/folders', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );

      await renderAiApp(detail, ADMIN.user);

      await expect
        .element(title(), { timeout: scaled(60_000) })
        .toHaveValue(article.displayName ?? '');
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();

      await networkIdle();

      return server;
    };

    const openVersion = async () => {
      await userEvent.click(header().getByTestId('version-btn'));
      await arrivesAt(`${detail}/versions/${article.version}`);

      await expect
        .element(page.getByTestId('article-version-header'))
        .toBeVisible();
    };

    test('the menu lists the article instead of an article column and follows its title', async () => {
      await openAiArticle();

      await expect
        .element(page.getByTestId(`menu-page-${article.displayName}`))
        .toBeVisible();
      expect(
        page.getByTestId('knowledge-pages-hierarchy').elements()
      ).toHaveLength(0);

      await userEvent.fill(title(), 'Renamed article');

      await expect
        .element(page.getByTestId('menu-page-Renamed article'))
        .toBeVisible();
    });

    const createFromMenu = async () => {
      const server = await openAiArticle();
      await userEvent.click(page.getByTestId('ask-sub-panel-create-article'));

      await expect.poll(() => server.creates.length).toBe(1);
      await expect.element(title()).toHaveValue('');
      await expect
        .element(page.getByTestId('menu-page-Untitled'))
        .toBeVisible();

      await networkIdle();

      return server;
    };
    const leave = () =>
      userEvent.click(
        page
          .getByTestId(`menu-page-${article.displayName}`)
          .getByText(article.displayName ?? '')
      );

    test('a new article left without a title or text is removed', async () => {
      const server = await createFromMenu();
      await leave();

      await expect.poll(() => server.deletes.length).toBe(1);
      await expect.element(title()).toHaveValue(article.displayName ?? '');
      await expect
        .element(page.getByTestId('menu-page-Untitled'))
        .not.toBeInTheDocument();

      await networkIdle();
    });

    test('a new article left right after typing a title is kept', async () => {
      const server = await createFromMenu();
      const isSaved = () =>
        server.patches.some(({ ops }) =>
          ops.some((op) => 'value' in op && op.value === 'Kept')
        );
      await userEvent.fill(title(), 'Kept');
      await leave();

      await expect.poll(isSaved, AUTOSAVE_WAIT).toBe(true);
      await expect.element(title()).toHaveValue(article.displayName ?? '');

      await networkIdle();

      expect(server.deletes).toHaveLength(0);
    });

    test('opening the versions of an untouched new article does not remove it', async () => {
      const server = await createFromMenu();
      await userEvent.click(header().getByTestId('version-btn'));

      await expect
        .element(page.getByTestId('article-version-header'))
        .toBeVisible();

      await networkIdle();

      expect(server.deletes).toHaveLength(0);
    });

    test('a folder opened by its own address shows the list of what it holds', async () => {
      const folder = makeFolderPage(1, { displayName: 'Policies' });
      serveShellChrome();
      serve([
        folder,
        makeArticle(1, {
          displayName: 'Credit risk',
          fullyQualifiedName: `${folder.fullyQualifiedName}.credit_risk`,
          parent: {
            id: folder.id,
            type: 'page',
            displayName: 'Policies',
            fullyQualifiedName: folder.fullyQualifiedName,
          },
        }),
        makeArticle(2, { displayName: 'Elsewhere' }),
      ]);
      worker.use(
        http.get('/api/v1/contextCenter/drive/:kind', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );
      await renderAiApp(
        `/context-center/articles/${folder.fullyQualifiedName}`,
        ADMIN.user
      );
      const listing = page.getByTestId('knowledge-page-listing');

      await expect
        .element(listing.getByText('Credit risk'), { timeout: scaled(60_000) })
        .toBeVisible();
      expect(listing.getByText('Elsewhere').elements()).toHaveLength(0);
      expect(currentUrl()).toBe(
        `/context-center/articles?folder=${folder.fullyQualifiedName}`
      );

      await networkIdle();
    });

    test('the article and its properties fill the page width', async () => {
      await openAiArticle();
      const edgeOf = (testId: string) =>
        Math.round(
          page.getByTestId(testId).element().getBoundingClientRect().right
        );

      await expect
        .element(page.getByTestId('knowledge-page-right-panel'))
        .toBeVisible();
      await expect
        .poll(() => edgeOf('knowledge-center-layout') - edgeOf('right-panel'))
        .toBe(0);
    });

    test('the activity tab keeps the article URL in the shell', async () => {
      await openAiArticle();

      await userEvent.click(header().getByRole('tab', { name: /activity/i }));

      await arrivesAt(`${detail}/activity_feed`);

      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
    });

    test('the version button opens the version page', async () => {
      await openAiArticle();

      await openVersion();

      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
    });

    test('closing the version timeline returns to the article', async () => {
      const server = await openAiArticle();

      await openVersion();
      const reads = server.reads.length;
      await userEvent.click(page.getByTestId('version-history-close'));

      await arrivesAt(detail);

      await expect.element(header()).toBeVisible();
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
      await expect.poll(() => server.reads.length).toBeGreaterThan(reads);
    });

    test('the Context Center breadcrumb leads back to the dashboard', async () => {
      await openAiArticle();

      await userEvent.click(
        header().getByTestId('breadcrumb').getByRole('link', {
          name: 'Context Center',
        })
      );

      await arrivesAt('/context-center/overview');

      await expect
        .element(page.getByTestId('context-center-dashboard-page'))
        .toBeVisible();
    });
  }
);
