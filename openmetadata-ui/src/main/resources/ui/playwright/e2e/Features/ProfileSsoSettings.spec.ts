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
import { expect, Page } from '@playwright/test';
import {
  BASIC_CONFIG,
  configureProvider,
  openProfileSso,
  ssoField,
  stubSecurityConfig,
} from '../../utils/profileSso';
import { test } from '../fixtures/pages';

const waitForSecurityConfigWrite = (page: Page, method: 'PUT' | 'PATCH') =>
  page.waitForRequest(
    (request) =>
      request.url().includes('/api/v1/system/security/config') &&
      request.method() === method
  );

test.describe(
  'Profile SSO Settings',
  { tag: ['@Platform', '@Features'] },
  () => {
    test('saving a new provider sends the configuration and signs the admin out', async ({
      page,
    }) => {
      await stubSecurityConfig(page, BASIC_CONFIG);
      await openProfileSso(page);
      await configureProvider(page, 'google');

      // The radio input is visually hidden; its label is the hit target.
      await page.getByText('Public', { exact: true }).click();
      await ssoField(page, 'authenticationConfiguration/clientId').fill(
        'pw-google-client'
      );

      const putRequest = waitForSecurityConfigWrite(page, 'PUT');
      await page.getByTestId('save-anyway-sso-configuration').click();
      const put = await putRequest;

      expect(put.postDataJSON()).toMatchObject({
        authenticationConfiguration: {
          provider: 'google',
          clientType: 'public',
          clientId: 'pw-google-client',
        },
      });

      await page.waitForURL('**/signin');
    });
  }
);
