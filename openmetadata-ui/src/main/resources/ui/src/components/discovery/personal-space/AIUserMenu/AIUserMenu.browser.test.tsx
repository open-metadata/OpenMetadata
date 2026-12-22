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
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { ADMIN_USER } from '../../../../test/browser/fixtures/user';
import { worker } from '../../../../test/browser/msw';
import { renderWithApp } from '../../../../test/browser/renderWithApp';
import { scaled } from '../../../../test/browser/timeouts';
import { ExtensionPointRegistry } from '../../../../utils/ExtensionPointRegistry';
import {
  AppModeUserMenuItemContribution,
  EXTENSION_POINTS,
} from '../../../../utils/ExtensionPointTypes';
import { ApplicationsContext } from '../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider';
import AIUserMenu from './AIUserMenu';

/**
 * Guard for ADR:2026-12-03-plugins-add-ai-mode-profile-menu-rows-as-data: a
 * contributed row is a real item of the react-aria menu collection, reachable
 * by keyboard right after "My Data & Following".
 */
const renderMenu = (onAction: AppModeUserMenuItemContribution['onAction']) => {
  const extensionRegistry = new ExtensionPointRegistry();
  extensionRegistry.contribute<AppModeUserMenuItemContribution>({
    extensionPointId: EXTENSION_POINTS.APP_MODE_USER_MENU_ITEMS,
    data: {
      key: 'plugin-row',
      label: 'label.knowledge-center',
      icon: () => null,
      onAction,
    },
  });

  return renderWithApp(
    <ApplicationsContext.Provider
      value={{
        applications: [],
        isLoading: false,
        plugins: [],
        extensionRegistry,
        contributionsVersion: 1,
        contributionsReady: true,
        getContributions: (id) => extensionRegistry.getContributions(id),
      }}>
      <AIUserMenu />
    </ApplicationsContext.Provider>,
    { url: '/', path: '*' }
  );
};

describe('AIUserMenu plugin rows', () => {
  beforeEach(() => {
    useApplicationStore.setState({ currentUser: ADMIN_USER });
    worker.use(
      http.get('/api/v1/system/version', () =>
        HttpResponse.json({ version: '1.0.0', revision: 'r', timestamp: 0 })
      )
    );
  });

  test('a contributed row follows My Data and runs its action from the keyboard', async () => {
    const onAction = vi.fn();
    renderMenu(onAction);

    await userEvent.click(page.getByTestId('ask-ai-user-menu-trigger'), {
      timeout: scaled(10_000),
    });
    const myData = page.getByTestId('ai-user-menu-my-data');

    await expect.element(myData).toBeVisible();

    myData.element().focus();
    await userEvent.keyboard('{ArrowDown}');

    const row = page.getByTestId('ai-user-menu-plugin-row');

    await expect.element(row).toHaveFocus();
    await expect.element(row).toHaveTextContent('Knowledge Center');

    await userEvent.keyboard('{Enter}');

    expect(onAction).toHaveBeenCalledTimes(1);
    expect(onAction.mock.calls[0][0]).toBeTypeOf('function');
  });
});
