/*
 *  Copyright 2025 Collate.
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
import { Page, Route } from '@playwright/test';
import { redirectToHomePage } from '../../utils/common';
import {
  enableSSOEditMode,
  navigateToSSOConfiguration,
  selectSSOProvider,
} from '../../utils/sso';
import { test } from '../fixtures/pages';

const { expect } = test;

const TEST_LOGIN_URL = '**/system/security/test-login';
const START_URL = `${TEST_LOGIN_URL}/start`;
const RESULT_URL = `${TEST_LOGIN_URL}/result/**`;
const SECURITY_CONFIG_URL = '**/system/security/config';
const VALIDATE_URL = '**/system/security/validate';

// Stands in for the identity provider a server-driven test sends its popup to.
const FAKE_AUTHORIZATION_URL = 'https://idp.e2e.test/authorize';

const SIGNED_IN_RESULT = {
  status: 'success',
  resolvedPrincipal: 'alice',
  resolvedEmail: 'alice@example.com',
  mappedRoles: ['DataConsumer'],
  mappedTeams: ['Engineering'],
  domainCheck: {
    enforced: true,
    principalDomain: 'example.com',
    resolvedDomain: 'example.com',
    passed: true,
  },
};

const EXISTING_GOOGLE_CONFIG = {
  authenticationConfiguration: {
    provider: 'google',
    providerName: 'Google',
    clientType: 'public',
    authority: 'https://accounts.google.com',
    clientId: 'google-client-id',
    callbackUrl: 'http://localhost:8585/callback',
    publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
    jwtPrincipalClaims: ['email'],
    enableSelfSignup: false,
  },
  authorizerConfiguration: {
    className: 'org.openmetadata.service.security.DefaultAuthorizer',
    containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
    adminPrincipals: ['admin'],
    principalDomain: 'open-metadata.org',
    enforcePrincipalDomain: false,
    enableSecureSocketConnection: false,
  },
};

const fulfillJson = (body: unknown) => (route: Route) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify(body),
  });

// Test Login starts with the checks a save runs; answer them so a test reaches the sign-in.
const mockConfigurationCheck = (page: Page, body: Record<string, unknown>) =>
  page.route(VALIDATE_URL, fulfillJson(body));

// Tagged so the SSO nightly's Basic leg (`--grep @basic`) enrols this
// spec — it only needs an authenticated admin (default Basic auth is
// fine) and now runs under the `sso-auth` project exclusively (see
// playwright.config.ts `sso-auth.testMatch`).
test.describe('SSO Test Login', { tag: ['@sso', '@basic'] }, () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
    await enableSSOEditMode(page);
  });

  test('should sign a confidential client in on the server and read the outcome back', async ({
    page,
  }) => {
    await mockConfigurationCheck(page, { status: 'success' });
    await page.route(
      START_URL,
      fulfillJson({
        testSessionId: 'e2e-session',
        protocol: 'oidc',
        authorizationUrl: FAKE_AUTHORIZATION_URL,
        requiresCredentials: false,
      })
    );
    // As on the server, the test settles only once the provider has sent the popup back.
    let providerRedirectedBack = false;
    await page.route(RESULT_URL, (route) =>
      fulfillJson(
        providerRedirectedBack
          ? { ...SIGNED_IN_RESULT, protocol: 'oidc' }
          : { status: 'pending', protocol: 'oidc' }
      )(route)
    );
    // Like a real provider, the fake one sends the popup back to OpenMetadata's callback. The page
    // cut the popup's opener, so it can close the popup only once it is back on this origin.
    const callbackUrl = new URL(
      '/callback?state=omtest%3Ae2e-session&code=e2e-code',
      page.url()
    ).href;
    // The popup is a page of its own, so the identity provider is faked for the whole context.
    await page.context().route(`${FAKE_AUTHORIZATION_URL}**`, (route) =>
      route.fulfill({
        status: 200,
        contentType: 'text/html',
        body: `<script>location.replace('${callbackUrl}')</script>`,
      })
    );

    await selectSSOProvider(page, 'google');

    const popupOpened = page.waitForEvent('popup');
    await page.getByTestId('test-login-sso-configuration').click();
    const popup = await popupOpened;
    await popup.waitForURL(/\/callback\?/);
    providerRedirectedBack = true;

    const dialog = page.getByRole('dialog');

    await expect(dialog.getByTestId('sso-test-login-details')).toBeVisible();
    await expect(dialog).toContainText('alice@example.com');
    await expect.poll(() => popup.isClosed()).toBe(true);
  });
});

test.describe(
  'SSO Test Login save gate for an existing configuration',
  { tag: ['@sso', '@basic'] },
  () => {
    test.beforeEach(async ({ page }) => {
      // Never persist: the configuration being edited is served by the mock, and nothing is saved.
      await page.route(SECURITY_CONFIG_URL, (route) =>
        route.request().method() === 'GET'
          ? fulfillJson(EXISTING_GOOGLE_CONFIG)(route)
          : route.fallback()
      );
      await redirectToHomePage(page);
      await navigateToSSOConfiguration(page);
      // An existing Google configuration opens on its Overview tab; the form is under Configure.
      await page.getByRole('tab', { name: 'Configure' }).click();
      await expect(page.getByTestId('save-sso-configuration')).toBeVisible();
    });
  }
);
