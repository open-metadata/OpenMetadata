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
 * The AI-mode sidebar's dual navigation: "expand where I am, collapse where I
 * came from". The top-level main-nav collapse is saved; inside a module the
 * main nav is a rail and the submenu is open, and toggles there are transient.
 * A "reload" is the app mounted again over the same localStorage.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, onTestFinished, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { SIDEBAR_COLLAPSED_STORAGE_KEY } from '../../../components/platform/ai-shell/Sidebar/appModeSidebar.constants';
import { useActiveModuleStore } from '../../../components/platform/ai-shell/state/useActiveModule';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { serveNoContentDrafts } from '../fixtures/contentDrafts';
import { makeArticle, servePages } from '../fixtures/knowledgePages';
import { DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderAiApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { mountApp, serveObservability, serveShellChrome } from './appMode';

const HOME = '/';
const ARTICLES = '/context-center/articles';
const OBSERVABILITY = '/observability/data-quality';

const sidebar = () => page.getByTestId('ask-sidebar');
const mainPanel = () => page.getByTestId('ask-main-panel');
const mainRail = () => page.getByTestId('ask-rail');
const subPanel = () => page.getByTestId('ask-sub-panel');
const subRail = () => page.getByTestId('ask-sub-rail');
const saved = () => localStorage.getItem(SIDEBAR_COLLAPSED_STORAGE_KEY);

const mount = async (url: string) => {
  const screen = await mountApp(url, DefaultAppMode.AI);

  await expect.element(sidebar(), { timeout: scaled(60_000) }).toBeVisible();

  return screen;
};

const reload = async (screen: Awaited<ReturnType<typeof mount>>) => {
  const url = currentUrl();
  await screen.unmount();
  useActiveModuleStore.setState({ activeModule: null });

  return mount(url);
};

const collapseMain = () =>
  userEvent.click(page.getByTestId('ask-collapse-btn'));
const expandMain = () =>
  userEvent.click(page.getByTestId('ask-rail-expand-btn'));
const collapseSub = () =>
  userEvent.click(page.getByTestId('ask-sub-panel-collapse-btn'));
const expandSub = () =>
  userEvent.click(page.getByTestId('ask-sub-rail-expand-btn'));

// The main panel stays mounted (hidden) under the rail; the rail unmounts.
const expectMain = async (state: 'expanded' | 'rail') => {
  if (state === 'rail') {
    await expect.element(mainRail()).toBeVisible();
    await expect.element(mainPanel()).not.toBeVisible();
  } else {
    await expect.element(mainPanel()).toBeVisible();
    await expect.element(mainRail()).not.toBeInTheDocument();
  }
};

const expectSub = async (state: 'expanded' | 'rail' | 'none') => {
  if (state === 'none') {
    await expect.element(subPanel()).not.toBeInTheDocument();
    await expect.element(subRail()).not.toBeInTheDocument();
  } else {
    await expect
      .element(state === 'rail' ? subRail() : subPanel())
      .toBeVisible();
    await expect
      .element(state === 'rail' ? subPanel() : subRail())
      .not.toBeInTheDocument();
  }
};

/** What Context Center's Articles page and sub-nav counts load: all empty. */
const serveContextCenter = () =>
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN_USER)),
    http.get('/api/v1/search/aggregate', () =>
      HttpResponse.json({ aggregations: {} })
    ),
    http.get('/api/v1/tags', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/contextCenter/pages/search/hierarchy', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/contextCenter/drive/files', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/contextCenter/memories', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

beforeEach(() => {
  serveShellChrome();
  serveObservability();
  serveContextCenter();
  useActiveModuleStore.setState({ activeModule: null });
});

describe('AI sidebar › top level', suiteTimeout(120_000), () => {
  test('main nav opens expanded when nothing is saved', async () => {
    await mount(HOME);

    await expectMain('expanded');
    await expectSub('none');

    expect(saved()).toBeNull();
  });

  test('a main-nav collapse is saved and survives a reload', async () => {
    const screen = await mount(HOME);

    await collapseMain();

    await expectMain('rail');

    expect(saved()).toBe('true');

    await reload(screen);

    await expectMain('rail');
  });

  test('a main-nav expand is saved and survives a reload', async () => {
    localStorage.setItem(SIDEBAR_COLLAPSED_STORAGE_KEY, 'true');
    const screen = await mount(HOME);

    await expectMain('rail');

    await expandMain();

    await expectMain('expanded');

    expect(saved()).toBe('false');

    await reload(screen);

    await expectMain('expanded');
  });
});

describe('AI sidebar › inside a module', suiteTimeout(120_000), () => {
  test.each([320, 390])(
    'an ordinary reader can navigate Observability at %ipx and resize back to desktop',
    async (width) => {
      onTestFinished(() => page.viewport(1440, 900));
      await page.viewport(width, 844);
      servePersona(DATA_CONSUMER);
      await renderAiApp(OBSERVABILITY, DATA_CONSUMER.user);

      const menu = page.getByRole('button', { name: 'Expand navigation menu' });

      await expect.element(menu).toBeVisible();

      const content = page.getByTestId('app-shell-content');

      expect(content.element().getBoundingClientRect().width).toBeGreaterThan(
        width * 0.9
      );

      await menu.click();
      const drawer = page.getByRole('dialog');
      await drawer
        .getByRole('link', { name: 'Incidents', exact: true })
        .click();

      await expect.poll(currentUrl).toBe('/observability/incident-manager');
      await expect.element(drawer).not.toBeInTheDocument();

      await page.viewport(1440, 900);

      await expect.element(page.getByTestId('app-shell-sidebar')).toBeVisible();
      await expect.element(menu).not.toBeInTheDocument();
    }
  );

  test('entering a module rails the main nav and opens the submenu', async () => {
    await mount(ARTICLES);

    await expectMain('rail');
    await expectSub('expanded');

    await expect
      .element(page.getByTestId('ask-rail-item-context-center'))
      .toHaveClass('ask-rail__item--active');
  });

  test('a saved top-level expand does not keep the main nav open in a module', async () => {
    localStorage.setItem(SIDEBAR_COLLAPSED_STORAGE_KEY, 'false');
    await mount(ARTICLES);

    await expectMain('rail');
    await expectSub('expanded');
  });

  test('a saved top-level collapse does not rail the submenu', async () => {
    localStorage.setItem(SIDEBAR_COLLAPSED_STORAGE_KEY, 'true');
    await mount(ARTICLES);

    await expectMain('rail');
    await expectSub('expanded');
  });

  test('expanding the main nav rails the submenu, is not saved and resets on reload', async () => {
    const screen = await mount(ARTICLES);

    await expandMain();

    await expectMain('expanded');
    await expectSub('rail');

    expect(saved()).toBeNull();

    await reload(screen);

    await expectMain('rail');
    await expectSub('expanded');
  });

  test('expanding the submenu again rails the main nav (one full panel at a time)', async () => {
    await mount(ARTICLES);
    await expandMain();

    await expandSub();

    await expectMain('rail');
    await expectSub('expanded');
  });

  test('collapsing the submenu leaves both rails and resets on reload', async () => {
    const screen = await mount(ARTICLES);

    await collapseSub();

    await expectMain('rail');
    await expectSub('rail');

    expect(saved()).toBeNull();

    await reload(screen);

    await expectSub('expanded');
  });
});

describe('AI sidebar › switching module', suiteTimeout(120_000), () => {
  test('a collapsed submenu re-opens in the next module', async () => {
    await mount(ARTICLES);
    await collapseSub();

    await expectSub('rail');

    await userEvent.click(page.getByTestId('ask-rail-item-observability'));

    await expect.poll(currentUrl).toContain('/observability');

    await expectMain('rail');
    await expectSub('expanded');
  });

  test('an expanded main nav re-rails in the next module', async () => {
    await mount(ARTICLES);
    await expandMain();

    await expectMain('expanded');

    await userEvent.click(page.getByTestId('ask-nav-item-observability'));

    await expect.poll(currentUrl).toContain('/observability');

    await expectMain('rail');
    await expectSub('expanded');
  });

  test('leaving a module restores the saved top-level state, untouched by module toggles', async () => {
    const screen = await mount(HOME);
    await collapseMain();
    await screen.unmount();
    useActiveModuleStore.setState({ activeModule: null });
    await mount(OBSERVABILITY);

    await expandMain();
    await expectMain('expanded');

    await userEvent.click(page.getByTestId('ask-nav-item-home'));

    await expect.poll(currentUrl).toBe(HOME);

    await expectMain('rail');
    await expectSub('none');

    expect(saved()).toBe('true');
  });
});

// AskCollateContextCenter.spec.ts (Collate): the Context Center sub-panel's
// items, Upload File and Recently Viewed, each within the shell.
describe('AI sidebar › Context Center sub-panel', suiteTimeout(120_000), () => {
  const DASHBOARD = '/context-center/overview';
  const DOCUMENTS = '/context-center/documents';
  const ARTICLE = makeArticle(1);

  const subItem = (key: string) =>
    subPanel().getByTestId(`ask-sub-panel-item-${key}`);

  const arrivesAt = async (to: string, pageTestId: string) => {
    await expect.poll(() => currentUrl().split('?')[0]).toBe(to);

    await expect
      .element(page.getByTestId(pageTestId), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect.element(sidebar()).toBeVisible();

    await networkIdle();
  };

  let pages: ReturnType<typeof servePages>;

  beforeEach(() => {
    pages = servePages([ARTICLE]);
    serveNoContentDrafts();
    worker.use(
      http.get('/api/v1/contextCenter/drive/folders', () =>
        HttpResponse.json(EMPTY_LIST)
      )
    );
  });

  test('Dashboard, Articles and Documents open their pages', async () => {
    await mount(DASHBOARD);

    await userEvent.click(subItem('articles'));
    await arrivesAt(ARTICLES, 'context-center-articles-page');

    await userEvent.click(subItem('dashboard'));
    await arrivesAt(DASHBOARD, 'context-center-dashboard-page');

    await userEvent.click(subItem('documents'));
    await arrivesAt(DOCUMENTS, 'context-center-documents-page');
  });

  test('Upload File opens the upload dialog without leaving the page', async () => {
    await mount(DASHBOARD);

    await expect
      .element(page.getByTestId('context-center-dashboard-page'))
      .toBeVisible();

    await userEvent.click(subPanel().getByTestId('ask-sub-panel-upload-file'));

    await expect.element(page.getByRole('dialog')).toBeVisible();
    expect(currentUrl().split('?')[0]).toBe(DASHBOARD);
  });

  test('an opened article is listed under Recently Viewed and opens again', async () => {
    const detail = `${ARTICLES}/${ARTICLE.fullyQualifiedName}`;
    await mount(detail);

    await expect
      .element(page.getByTestId('article-title'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    await userEvent.click(subItem('dashboard'));
    await arrivesAt(DASHBOARD, 'context-center-dashboard-page');

    const reads = pages.reads.length;
    const recent = subPanel().getByTestId(
      `ask-sub-panel-link-recent-${ARTICLE.fullyQualifiedName}`
    );
    await userEvent.click(recent);

    await arrivesAt(detail, 'article-title');

    expect(pages.reads.length).toBeGreaterThan(reads);
  });
});
