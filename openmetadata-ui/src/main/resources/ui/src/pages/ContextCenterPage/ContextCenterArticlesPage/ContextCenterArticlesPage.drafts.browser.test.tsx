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
 * Article drafts, from the "Draft Persistence" tests in
 * playwright/e2e/Features/ContextCenterArticles.spec.ts: unsaved text is
 * stashed per article in localStorage, never shows on another article, is
 * synced to the server when the article is opened again (after a reload too),
 * and is dropped when the article is saved or deleted. The autosave PATCH is
 * held by the mocked server so the text stays unsaved; dropping a held PATCH
 * stands in for a reload cutting it off. Real page; only the network is
 * mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ArticleDraft,
  useArticleDraftStore,
} from '../../../hooks/useArticleDraftStore';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { replaceEditorText } from '../../../test/browser/entity-matrix/entityMatrix';
import {
  makeArticle,
  PagesServer,
  servePages,
} from '../../../test/browser/fixtures/knowledgePages';
import { ADMIN, servePersona } from '../../../test/browser/fixtures/personas';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { currentUrl, renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const DRAFT_STORE_KEY = 'om-article-drafts';
// The body and title save 3 s after the last keystroke.
const AUTOSAVE_WAIT = { timeout: scaled(10_000) };

const ARTICLE_A = makeArticle(1, {
  displayName: 'Draft Persist A',
  description: 'Original description for draft article A',
});
const ARTICLE_B = makeArticle(2, {
  displayName: 'Draft Persist B',
  description: 'Original description for draft article B',
});

const title = () => page.getByTestId('entity-header-display-name');
const editor = () =>
  page.getByCSS('.om-block-editor.ProseMirror[contenteditable="true"]');
const saveState = () => page.getByTestId('content-change-state');
const node = (article: KnowledgePage) =>
  page
    .getByTestId('knowledge-pages-hierarchy')
    .getByTestId(`page-node-${article.displayName}`);
const path = () => decodeURIComponent(currentUrl().split('?')[0]);

/** What the draft store persisted, as the Playwright helper reads it. */
const storedDrafts = (): Record<string, ArticleDraft> =>
  JSON.parse(localStorage.getItem(DRAFT_STORE_KEY) ?? '{}').state?.drafts ?? {};

const serve = (pages: KnowledgePage[] = [ARTICLE_A, ARTICLE_B]) => {
  servePersona(ADMIN);
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user))
  );

  return servePages(pages);
};

const openArticle = async (article: KnowledgePage) => {
  const screen = await renderApp(
    `/context-center/articles/${article.fullyQualifiedName}`,
    ADMIN.user
  );

  await expect.element(title(), { timeout: scaled(60_000) }).toBeVisible();

  return screen;
};

/**
 * Opens `article` from the page tree and waits until it has loaded. Not on
 * network idle: a held save stays in flight.
 */
const switchTo = async (article: KnowledgePage) => {
  await userEvent.click(node(article));

  await expect
    .poll(path)
    .toBe(`/context-center/articles/${article.fullyQualifiedName}`);
  await expect
    .element(page.getByTestId('article-detail-header-skeleton'))
    .not.toBeInTheDocument();
  await expect.element(editor()).toBeVisible();
};

/** Types `text` as the body and waits until its draft is stashed. */
const typeDraft = async (article: KnowledgePage, text: string) => {
  await replaceEditorText(editor(), text);

  await expect.element(saveState()).toHaveTextContent('Unsaved');
  await expect
    .poll(() => storedDrafts()[article.id]?.description)
    .toContain(text);
};

const expectSyncedIntoEditor = async (text: string) => {
  await expect.element(editor()).toHaveTextContent(text);
  await expect.element(saveState()).toHaveTextContent('Saved');
};

/** Unmounts the page as a reload would, cutting off the save it flushes on the way out. */
const reloadCuttingOff = async (
  server: PagesServer,
  unmount: () => Promise<void>,
  held: { drop: () => void },
  heldCount = 1
) => {
  await unmount();

  await expect.poll(() => server.held()).toBe(heldCount);

  held.drop();
  await networkIdle();
};

describe('Context Center article drafts', suiteTimeout(120_000), () => {
  beforeEach(() => {
    useArticleDraftStore.setState({ drafts: {} });
  });

  test('description: switching articles does not bleed unsaved content into next article', async () => {
    const server = serve();
    const newDescription = 'New description for draft article A';

    await openArticle(ARTICLE_A);
    const held = server.hold();
    await typeDraft(ARTICLE_A, newDescription);
    await switchTo(ARTICLE_B);

    await expect.element(saveState()).toHaveTextContent('Saved');
    await expect
      .element(editor())
      .toHaveTextContent(ARTICLE_B.description ?? '');
    await expect.element(editor()).not.toHaveTextContent(newDescription);

    held.release();
    await switchTo(ARTICLE_A);

    await expectSyncedIntoEditor(newDescription);

    expect(server.current(ARTICLE_A.id)?.description).toContain(newDescription);
    expect(server.current(ARTICLE_B.id)?.description).toBe(
      ARTICLE_B.description
    );

    await userEvent.click(
      page.getByTestId('breadcrumb').getByRole('link', { name: 'Articles' })
    );

    await expect
      .element(
        page
          .getByTestId(`knowledge-card-${ARTICLE_A.displayName}`)
          .getByTestId('knowledge-card-description')
      )
      .toHaveTextContent(newDescription);
  });

  test('displayName: switching articles does not bleed unsaved title into next article', async () => {
    const server = serve();
    const newDisplayName = 'Updated Title for draft article A';

    await openArticle(ARTICLE_A);
    const held = server.hold();
    await userEvent.fill(title(), newDisplayName);

    await expect.element(saveState()).toHaveTextContent('Unsaved');
    await expect
      .poll(() => storedDrafts()[ARTICLE_A.id]?.displayName)
      .toBe(newDisplayName);

    await userEvent.click(
      page.getByTestId('breadcrumb').getByRole('link', { name: 'Articles' })
    );
    await switchTo(ARTICLE_B);

    await expect.element(title()).toHaveValue(ARTICLE_B.displayName ?? '');
    await expect.element(saveState()).toHaveTextContent('Saved');

    held.release();
    // The save refreshes the page tree, which then lists A by its new title.
    await switchTo({ ...ARTICLE_A, displayName: newDisplayName });

    await expect.element(title()).toHaveValue(newDisplayName);
    await expect.element(saveState()).toHaveTextContent('Saved');

    await userEvent.click(
      page.getByTestId('breadcrumb').getByRole('link', { name: 'Articles' })
    );

    await expect
      .element(page.getByTestId(`knowledge-card-${newDisplayName}`))
      .toBeVisible();
  });

  test('draft syncs on page reload — skeleton shown, content saved', async () => {
    const server = serve();
    const reloadDescription = 'Reload draft for article A';

    const screen = await openArticle(ARTICLE_A);
    const held = server.hold();
    await typeDraft(ARTICLE_A, reloadDescription);
    await reloadCuttingOff(server, screen.unmount, held);

    expect(server.patches).toEqual([]);
    expect(storedDrafts()[ARTICLE_A.id]?.description).toContain(
      reloadDescription
    );

    await openArticle(ARTICLE_A);

    await expectSyncedIntoEditor(reloadDescription);

    expect(server.patches.map((sent) => sent.id)).toEqual([ARTICLE_A.id]);
    expect(server.current(ARTICLE_A.id)?.description).toContain(
      reloadDescription
    );
    await expect.poll(() => storedDrafts()[ARTICLE_A.id]).toBeUndefined();
  });

  test('no spurious sync when content is already saved — no PATCH on clean reload', async () => {
    const server = serve();
    const savedDescription = 'Already saved description for article A';

    const screen = await openArticle(ARTICLE_A);
    await replaceEditorText(editor(), savedDescription);

    await expect.poll(() => server.patches.length, AUTOSAVE_WAIT).toBe(1);
    await expect.element(saveState()).toHaveTextContent('Saved');
    await expect.poll(() => storedDrafts()[ARTICLE_A.id]).toBeUndefined();

    await screen.unmount();
    await openArticle(ARTICLE_A);

    await expect.element(editor()).toHaveTextContent(savedDescription);
    await expect.element(saveState()).toHaveTextContent('Saved');

    await networkIdle();

    expect(server.patches).toHaveLength(1);
  });

  test('draft cleared from localStorage when article is deleted', async () => {
    const toDelete = makeArticle(3, {
      displayName: 'Delete Draft Article',
      description: 'Article to be deleted with draft',
    });
    const server = serve([toDelete, ARTICLE_A, ARTICLE_B]);

    await openArticle(toDelete);
    const held = server.hold();
    await typeDraft(toDelete, 'This draft should be deleted');

    expect(Object.keys(storedDrafts())).toContain(toDelete.id);

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-btn'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.poll(path).toBe('/context-center/articles');
    expect(server.deletes.map((url) => url.pathname + url.search)).toEqual([
      `/api/v1/contextCenter/pages/${toDelete.id}?recursive=true&hardDelete=true`,
    ]);
    expect(Object.keys(storedDrafts())).not.toContain(toDelete.id);

    // Leaving flushed the unsaved body; the article it was for is gone.
    held.drop();
    await networkIdle();

    expect(Object.keys(storedDrafts())).not.toContain(toDelete.id);
  });

  test('multiple articles hold independent drafts simultaneously', async () => {
    const server = serve();
    const contentA = 'Independent draft A';
    const contentB = 'Independent draft B';

    const screen = await openArticle(ARTICLE_A);
    const held = server.hold();
    await typeDraft(ARTICLE_A, contentA);
    await switchTo(ARTICLE_B);
    await typeDraft(ARTICLE_B, contentB);
    await reloadCuttingOff(server, screen.unmount, held, 2);

    expect(storedDrafts()[ARTICLE_A.id]?.description).toContain(contentA);
    expect(storedDrafts()[ARTICLE_B.id]?.description).toContain(contentB);

    await openArticle(ARTICLE_B);

    await expectSyncedIntoEditor(contentB);

    await switchTo(ARTICLE_A);

    await expectSyncedIntoEditor(contentA);

    expect(server.patches.map((sent) => sent.id)).toEqual([
      ARTICLE_B.id,
      ARTICLE_A.id,
    ]);
    expect(server.current(ARTICLE_A.id)?.description).toContain(contentA);
    expect(server.current(ARTICLE_B.id)?.description).toContain(contentB);
  });
});
