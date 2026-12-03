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
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { AuthProvider } from '../../../generated/settings/settings';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveNoSettingsSource } from './platformSettings';
import { serveSetting } from './settingsModal';

// The server's defaults for a fresh install.
const LOGIN_CONFIG = {
  maxLoginFailAttempts: 3,
  accessBlockTime: 600,
  jwtTokenExpiryTime: 3600,
};

afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

const openLoginConfiguration = async (initial: typeof LOGIN_CONFIG) => {
  // The page exists only for providers that sign in with a password.
  useApplicationStore.setState({
    authConfig: {
      provider: AuthProvider.Basic,
      providerName: 'basic',
      scope: '',
    } as never,
  });
  serveNoSettingsSource();
  const settings = serveSetting('loginConfiguration', initial, {
    getUrl: '/api/v1/system/config/loginConfig',
    wrapGet: false,
  });
  await renderApp('/settings/preferences/loginConfiguration', undefined, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('edit-button'), { timeout: scaled(60_000) })
    .toBeVisible();

  return settings;
};

const fillLimits = async (values: typeof LOGIN_CONFIG) => {
  await userEvent.click(page.getByTestId('edit-button'));
  await userEvent.fill(
    page.getByTestId('jwtTokenExpiryTime'),
    String(values.jwtTokenExpiryTime)
  );
  await userEvent.fill(
    page.getByTestId('accessBlockTime'),
    String(values.accessBlockTime)
  );
  await userEvent.fill(
    page.getByTestId('maxLoginFailAttempts'),
    String(values.maxLoginFailAttempts)
  );
  await userEvent.click(page.getByTestId('save-button'));
};

describe('Settings › Login configuration', suiteTimeout(150_000), () => {
  test('update login configuration should work', async () => {
    const settings = await openLoginConfiguration(LOGIN_CONFIG);
    const updated = {
      maxLoginFailAttempts: 5,
      accessBlockTime: 500,
      jwtTokenExpiryTime: 5000,
    };

    await fillLimits(updated);

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0]).toEqual({
      config_type: 'loginConfiguration',
      config_value: updated,
    });
    await expect
      .element(page.getByText('Login Configuration updated successfully.'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('max-login-fail-attampts'))
      .toHaveTextContent('5');
    await expect
      .element(page.getByTestId('access-block-time'))
      .toHaveTextContent('500 Seconds');
    await expect
      .element(page.getByTestId('jwt-token-expiry-time'))
      .toHaveTextContent('5000 Seconds');
  });

  test('reset login configuration should work', async () => {
    const settings = await openLoginConfiguration({
      maxLoginFailAttempts: 5,
      accessBlockTime: 500,
      jwtTokenExpiryTime: 5000,
    });

    await expect
      .element(page.getByTestId('max-login-fail-attampts'))
      .toHaveTextContent('5');

    await fillLimits(LOGIN_CONFIG);

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toEqual(LOGIN_CONFIG);
    await expect
      .element(page.getByText('Login Configuration updated successfully.'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('max-login-fail-attampts'))
      .toHaveTextContent('3');
  });
});
