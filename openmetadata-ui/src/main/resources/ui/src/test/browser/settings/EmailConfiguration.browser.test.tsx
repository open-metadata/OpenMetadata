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
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveNoSettingsSource, serveSettingsSource } from './platformSettings';
import { serveSetting } from './settingsModal';

// The server masks a stored password this way on every read.
const MASKED_PASSWORD_VALUE = '*********';
const EMAIL_CONFIG = {
  emailingEntity: 'OpenMetadata',
  enableSmtpServer: false,
  password: MASKED_PASSWORD_VALUE,
  senderMail: 'sender@example.com',
  serverEndpoint: 'smtp.example.com',
  serverPort: 587,
  supportUrl: 'https://slack.open-metadata.org',
  transportationStrategy: 'SMTP',
  username: 'mailer',
};
// Every field conf/operations.yaml sets for email, as the server reports them in ENV mode.
const DEPLOYMENT_EMAIL_FIELDS = [
  '/emailingEntity',
  '/supportUrl',
  '/enableSmtpServer',
  '/senderMail',
  '/serverEndpoint',
  '/serverPort',
  '/username',
  '/password',
  '/transportationStrategy',
  '/templates',
];
const EMAIL_SETTINGS_URL = '/settings/preferences/email';

afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

const mount = async (
  url: string,
  ready: ReturnType<typeof page.getByTestId>
) => {
  await renderApp(url, undefined, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect.element(ready, { timeout: scaled(60_000) }).toBeVisible();
};

describe('Settings › Email configuration', suiteTimeout(150_000), () => {
  test('does not submit an unchanged masked password', async () => {
    serveNoSettingsSource();
    const settings = serveSetting('emailConfiguration', EMAIL_CONFIG);
    await mount(EMAIL_SETTINGS_URL, page.getByText('sender@example.com'));

    await userEvent.click(
      page.getByRole('button', { exact: true, name: 'Edit' })
    );

    await expect
      .element(page.getByTestId('password-input'))
      .toHaveValue(MASKED_PASSWORD_VALUE);

    await userEvent.fill(
      page.getByTestId('emailing-entity-input'),
      'Metadata Team'
    );
    await userEvent.click(
      page.getByRole('button', { exact: true, name: 'Save' })
    );

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value.emailingEntity).toBe('Metadata Team');
    expect(settings.puts[0].config_value).not.toHaveProperty('password');
    await expect
      .element(page.getByText('Email Configuration updated successfully.'))
      .toBeVisible();
  });

  test('is read-only when the deployment configuration owns it', async () => {
    serveSettingsSource([
      {
        configType: 'emailConfiguration',
        source: 'ENV',
        sourceVariable: 'EMAIL_CONFIG_SOURCE',
        editable: false,
        managedPaths: DEPLOYMENT_EMAIL_FIELDS,
      },
    ]);
    serveSetting('emailConfiguration', EMAIL_CONFIG);
    await mount(EMAIL_SETTINGS_URL, page.getByText('sender@example.com'));

    await expect
      .element(page.getByTestId('settings-source-env-alert'))
      .toHaveTextContent(/EMAIL_CONFIG_SOURCE=ENV/);
    await expect
      .element(page.getByTestId('edit-email-configuration'))
      .not.toBeInTheDocument();

    await cleanup();
    await mount(
      '/settings/OpenMetadata/email/edit-email-configuration',
      page.getByTestId('sender-email-input')
    );

    await expect
      .element(page.getByTestId('sender-email-input'))
      .toHaveValue('sender@example.com');
    await expect.element(page.getByTestId('sender-email-input')).toBeDisabled();
    await expect.element(page.getByTestId('server-port-input')).toBeDisabled();
    await expect
      .element(page.getByRole('button', { exact: true, name: 'Cancel' }))
      .toBeVisible();
    await expect
      .element(page.getByRole('button', { exact: true, name: 'Save' }))
      .not.toBeInTheDocument();
  });

  test('replaces a saved value with the deployment value on request', async () => {
    const adopts = serveSettingsSource([
      {
        configType: 'emailConfiguration',
        source: 'AUTO',
        sourceVariable: 'EMAIL_CONFIG_SOURCE',
        editable: true,
        overriddenFields: [
          { path: '/serverPort', envVariable: 'SMTP_SERVER_PORT' },
        ],
      },
    ]);
    let settingReads = 0;
    worker.use(
      http.get('/api/v1/system/settings/emailConfiguration', () => {
        settingReads += 1;

        return HttpResponse.json({
          config_type: 'emailConfiguration',
          config_value: EMAIL_CONFIG,
        });
      })
    );
    await mount(EMAIL_SETTINGS_URL, page.getByText('sender@example.com'));
    const overriddenAlert = page.getByTestId(
      'settings-source-overridden-alert'
    );

    await expect
      .element(overriddenAlert)
      .toHaveTextContent(/\/serverPort \(set by SMTP_SERVER_PORT\)/);
    await expect
      .element(page.getByTestId('edit-email-configuration'))
      .toBeVisible();

    const readsBefore = settingReads;
    await userEvent.click(
      overriddenAlert.getByRole('button', { name: 'Use deployment value' })
    );
    const dialog = page.getByRole('dialog');

    await expect
      .element(dialog)
      .toHaveTextContent(/\/serverPort \(set by SMTP_SERVER_PORT\)/);

    await userEvent.click(
      dialog.getByRole('button', { name: 'Use deployment value' })
    );

    await expect
      .poll(() => adopts)
      .toEqual([{ configType: 'emailConfiguration', paths: ['/serverPort'] }]);
    await expect.poll(() => settingReads).toBeGreaterThan(readsBefore);
    await expect.element(overriddenAlert).not.toBeInTheDocument();
  });
});
