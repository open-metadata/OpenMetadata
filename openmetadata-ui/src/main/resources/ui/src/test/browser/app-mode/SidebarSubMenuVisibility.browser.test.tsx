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
 * Which items the AI-mode sidebar offers. A persona with no saved sidebar
 * gets the shipped default items, in order (the OSS half of
 * playwright/e2e/Features/AIMode/AppModeSidebarPersonaCustomization.spec.ts).
 * Governance offers no sub-menu item the signed-in user's persona hid, every
 * one otherwise; a hidden default item moves the module's entry to the first
 * visible one
 * (ADR:2026-12-09-persona-sub-menu-hides-are-stored-as-module-children).
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import AppRouter from '../../../components/AppRouter/AppRouter';
import { APP_MODE_SIDEBAR_CUSTOMIZATION_KEY } from '../../../components/platform/ai-shell/Sidebar/appModeSidebar.constants';
import { ROUTES } from '../../../constants/constants';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { User } from '../../../generated/entity/teams/user';
import { NavigationItem } from '../../../generated/system/ui/uiCustomization';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  CONFIG_MODE_TO_RUNTIME,
  useAppModeStore,
} from '../../../hooks/useAppMode';
import {
  PERSONA,
  PERSONA_USER,
  serveDocStore,
} from '../customize-page/customizePage';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveShellChrome } from './appMode';

const subPanelItem = (key: string) =>
  page.getByTestId(`ask-sub-panel-item-${key}`);

/**
 * The OSS default visible order, written out rather than read from the
 * modules (playwright/constant/sidebar.ts APP_MODE_SIDEBAR_DEFAULT_NAV_KEYS),
 * so a module that leaves or moves by mistake fails here. OSS has no default
 * overflow, so no More group either.
 */
const DEFAULT_NAV_KEYS = [
  'home',
  'explore',
  'connections',
  'context-center',
  'observability',
  'govern',
  'marketplace',
  'ai-registry',
  'lineage',
];

const navKeys = () =>
  [
    ...document.querySelectorAll(
      '[data-testid="ask-main-panel-nav"] [data-testid^="ask-nav-item-"]'
    ),
  ].map((item) =>
    item.getAttribute('data-testid')?.replace('ask-nav-item-', '')
  );

const mount = async (user: User, url = ROUTES.TAGS) => {
  useAppModeStore.setState({
    currentMode: CONFIG_MODE_TO_RUNTIME[DefaultAppMode.AI],
  });
  renderApp(url, user, { router: <AppRouter /> });

  await expect
    .element(subPanelItem('tags'), { timeout: scaled(60_000) })
    .toBeVisible();
};

const hideInGovernance = (...keys: string[]): NavigationItem[] => [
  {
    id: 'govern',
    title: 'Governance',
    pageId: 'govern',
    isHidden: false,
    children: keys.map((key) => ({
      id: `govern.${key}`,
      title: key,
      pageId: `govern.${key}`,
      isHidden: true,
    })),
  },
];

describe('AI sidebar Governance sub-menu', suiteTimeout(120_000), () => {
  beforeEach(() => {
    serveShellChrome();
    // The Tags page the sidebar is opened on.
    worker.use(
      http.get('/api/v1/classifications', () => HttpResponse.json(EMPTY_LIST))
    );
  });

  test('offers every item when no persona hid any', async () => {
    await mount(ADMIN_USER);

    await expect.element(subPanelItem('glossary')).toBeVisible();
    await expect.element(subPanelItem('workflows')).toBeVisible();
    await expect
      .element(page.getByTestId('ask-rail-item-govern'))
      .toHaveAttribute('href', ROUTES.GLOSSARY);
  });

  test('hides the items the persona hid and opens Governance on the first visible one', async () => {
    serveDocStore(PERSONA, {
      [APP_MODE_SIDEBAR_CUSTOMIZATION_KEY]: hideInGovernance(
        'glossary',
        'workflows'
      ),
    });
    useApplicationStore.setState({
      selectedPersona: PERSONA_USER.defaultPersona,
    });
    await mount(PERSONA_USER);

    await expect.element(subPanelItem('glossary')).not.toBeInTheDocument();
    await expect.element(subPanelItem('workflows')).not.toBeInTheDocument();
    await expect.element(subPanelItem('ontology-explorer')).toBeVisible();
    await expect
      .element(page.getByTestId('ask-rail-item-govern'))
      .toHaveAttribute('href', ROUTES.ONTOLOGY_EXPLORER);
  });
});

describe('AI sidebar default items', suiteTimeout(120_000), () => {
  beforeEach(serveShellChrome);

  test('a persona with no saved sidebar shows the default items in order and no More group', async () => {
    // No document for the persona yet: the server answers 404.
    const store = serveDocStore(PERSONA);
    useApplicationStore.setState({
      selectedPersona: PERSONA_USER.defaultPersona,
    });
    useAppModeStore.setState({
      currentMode: CONFIG_MODE_TO_RUNTIME[DefaultAppMode.AI],
    });
    renderApp(ROUTES.HOME, PERSONA_USER, { router: <AppRouter /> });

    await expect
      .element(page.getByTestId('ask-main-panel-nav'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.poll(() => store.reads).toBeGreaterThan(0);

    await networkIdle();

    expect(navKeys()).toEqual(DEFAULT_NAV_KEYS);
    await expect
      .element(page.getByTestId('ask-nav-item-more'))
      .not.toBeInTheDocument();
  });
});
