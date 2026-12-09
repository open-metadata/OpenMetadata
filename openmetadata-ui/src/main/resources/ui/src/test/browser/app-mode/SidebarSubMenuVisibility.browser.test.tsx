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
 * Which Governance sub-menu items the AI-mode sidebar offers: Workflows only
 * to admins, and none the signed-in user's persona hid. A hidden default item
 * moves the module's entry to the first visible one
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
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveShellChrome } from './appMode';

const NON_ADMIN: User = { ...ADMIN_USER, isAdmin: false };

const subPanelItem = (key: string) =>
  page.getByTestId(`ask-sub-panel-item-${key}`);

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

  test('offers Workflows to an admin', async () => {
    await mount(ADMIN_USER);

    await expect.element(subPanelItem('workflows')).toBeVisible();
    await expect.element(subPanelItem('glossary')).toBeVisible();
  });

  test('hides Workflows from a non-admin', async () => {
    await mount(NON_ADMIN);

    await expect.element(subPanelItem('glossary')).toBeVisible();
    await expect.element(subPanelItem('workflows')).not.toBeInTheDocument();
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
