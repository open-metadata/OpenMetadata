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
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import OKTA_SAML_METADATA from '../../../../playwright/test-data/saml-metadata-okta.xml?raw';
import { E2E_INJECTED_ID_TOKEN_KEY } from '../../../components/SettingsSso/SsoTestLogin/useSsoTestLogin';
import { ROUTES } from '../../../constants/constants';
import {
  AUTHORIZER_CONFIG,
  SecurityConfig,
  serveSecurityConfig,
  serveTestLogin,
} from '../fixtures/securityConfig';
import { worker } from '../msw';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { serveNoSettingsSource } from '../settings/platformSettings';
import { scaled, suiteTimeout } from '../timeouts';

closeToastsAfterEach();

/** A deployment still on basic auth: the page opens on the provider picker. */
const NO_SSO_CONFIG: SecurityConfig = {
  authenticationConfiguration: {
    provider: 'basic',
    providerName: 'basic',
    authority: 'http://localhost:8585/api/v1/auth/login',
    callbackUrl: 'http://localhost:8585/callback',
    publicKeyUrls: ['http://localhost:8585/api/v1/system/config/jwks'],
    jwtPrincipalClaims: ['email'],
    enableSelfSignup: true,
  },
  authorizerConfiguration: AUTHORIZER_CONFIG,
};

const EXISTING_GOOGLE_CONFIG: SecurityConfig = {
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
  authorizerConfiguration: AUTHORIZER_CONFIG,
};

const PROVIDER_LABELS: Record<string, string> = {
  google: 'Google',
  okta: 'Okta',
  auth0: 'Auth0',
  saml: 'SAML',
  ldap: 'LDAP',
};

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

const DOMAIN_REJECTED = {
  status: 'failed',
  errors: [
    'The resolved identity does not satisfy the configured principal-domain rules.',
  ],
};

const LDAP_SESSION = {
  testSessionId: 'browser-session',
  protocol: 'ldap',
  requiresCredentials: true,
};

const OKTA_ENTITY_ID = 'http://www.okta.com/exk1a2b3c4d5';

const testLoginButton = () => page.getByTestId('test-login-sso-configuration');
const saveButton = () => page.getByTestId('save-sso-configuration');
const saveAnywayButton = () =>
  page.getByTestId('save-anyway-sso-configuration');
const dialog = () => page.getByRole('dialog');
const formField = (path: string) =>
  page.getByCSS(`[id="root/authenticationConfiguration/${path}"]`);

const openSsoSettings = async () => {
  serveNoSettingsSource();
  await renderWithToasts(ROUTES.SETTINGS_SSO);
};

/** Picks a provider on the picker and opens its empty configuration form. */
const configureNewProvider = async (provider: string) => {
  await openSsoSettings();
  const providerCard = page.getByRole('button', {
    name: PROVIDER_LABELS[provider],
  });

  await expect.element(providerCard, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(providerCard);
  await userEvent.click(
    page.getByRole('button', { name: 'Configure', exact: true })
  );

  await expect
    .element(page.getByTestId('sso-configuration-form-card'))
    .toBeVisible();
};

const switchToPublicClient = async () => {
  const publicRadio = page.getByRole('radio', { name: /^public$/i });
  await userEvent.click(publicRadio);

  await expect.element(publicRadio).toBeChecked();
};

const signInWithLdapCredentials = async () => {
  await userEvent.click(testLoginButton());
  await userEvent.fill(
    dialog().getByTestId('sso-test-login-email').getByRole('textbox'),
    'alice@example.com'
  );
  await userEvent.fill(
    dialog().getByTestId('sso-test-login-password').getByCSS('input'),
    's3cret'
  );
  await userEvent.click(
    dialog().getByTestId('sso-test-login-submit-credentials')
  );
};

describe('Settings › SSO › Test Login', suiteTimeout(180_000), () => {
  test.each([
    { provider: 'google', clientType: 'public' },
    { provider: 'okta', clientType: 'public' },
    { provider: 'auth0', clientType: 'public' },
    { provider: 'google', clientType: 'confidential' },
    { provider: 'saml' },
    { provider: 'ldap' },
  ])(
    'offers one Test Login button for $provider $clientType',
    async ({ provider, clientType }) => {
      serveSecurityConfig(NO_SSO_CONFIG);
      await configureNewProvider(provider);
      if (clientType === 'public') {
        await switchToPublicClient();
      }
      if (clientType === 'confidential') {
        // Google defaults to the confidential client type.
        await expect
          .element(page.getByRole('radio', { name: /confidential/i }))
          .toBeChecked();
      }

      await expect.element(testLoginButton()).toBeVisible();
      await expect
        .element(page.getByTestId('test-sso-configuration'))
        .not.toBeInTheDocument();
      await expect
        .element(
          page.getByText(
            'Saving a new SSO configuration will sign you out and redirect you to the login page.',
            { exact: false }
          )
        )
        .toBeVisible();
    }
  );

  test('stops at the configuration check and shows its problems', async () => {
    serveSecurityConfig(NO_SSO_CONFIG, {
      status: 'failed',
      errors: [
        {
          field: 'authenticationConfiguration.ldapConfiguration.host',
          error: 'The LDAP server is not reachable',
        },
      ],
    });
    const testLogin = serveTestLogin({ start: LDAP_SESSION });
    await configureNewProvider('ldap');

    await userEvent.click(testLoginButton());

    await expect
      .element(dialog().getByTestId('sso-test-login-stage-configuration'))
      .toHaveTextContent('The LDAP server is not reachable');
    await expect
      .element(dialog().getByText(/stopped before signing in/i))
      .toBeVisible();
    await expect.element(saveButton()).toBeDisabled();

    expect(testLogin.starts).toEqual([]);
  });

  test('holds a new configuration until an LDAP Test Login signs in', async () => {
    const security = serveSecurityConfig(NO_SSO_CONFIG);
    const testLogin = serveTestLogin({
      start: LDAP_SESSION,
      credentials: { ...SIGNED_IN_RESULT, protocol: 'ldap' },
    });
    await configureNewProvider('ldap');

    await expect.element(saveButton()).toBeDisabled();
    await expect.element(saveAnywayButton()).toBeVisible();

    await signInWithLdapCredentials();

    const details = dialog().getByTestId('sso-test-login-details');

    await expect.element(details).toHaveTextContent('alice@example.com');
    await expect.element(details).toHaveTextContent('DataConsumer');
    await expect.element(details).toHaveTextContent('Engineering');

    expect(security.validations).toHaveLength(1);
    expect(testLogin.credentials).toEqual([
      {
        testSessionId: 'browser-session',
        email: 'alice@example.com',
        password: 's3cret',
      },
    ]);

    await userEvent.click(dialog().getByTestId('sso-test-login-close'));

    await expect.element(saveButton()).toBeEnabled();
    await expect.element(saveAnywayButton()).not.toBeInTheDocument();
  });

  test('keeps the save held when the LDAP Test Login is rejected', async () => {
    serveSecurityConfig(NO_SSO_CONFIG);
    serveTestLogin({ start: LDAP_SESSION, credentials: DOMAIN_REJECTED });
    await configureNewProvider('ldap');

    await signInWithLdapCredentials();

    await expect
      .element(dialog().getByText(/principal-domain rules/i))
      .toBeVisible();

    await userEvent.click(dialog().getByTestId('sso-test-login-close'));

    await expect.element(saveButton()).toBeDisabled();
  });

  describe('a public client signs in in the browser', () => {
    // The sign-in itself happens in an identity provider's popup, which no
    // test can drive; a test build accepts an injected id_token instead.
    beforeEach(() => {
      vi.stubEnv('PW_E2E_BUILD', 'true');
      Object.assign(globalThis, {
        [E2E_INJECTED_ID_TOKEN_KEY]: 'browser-test-id-token',
      });
    });

    afterEach(() => {
      vi.unstubAllEnvs();
      Reflect.deleteProperty(globalThis, E2E_INJECTED_ID_TOKEN_KEY);
    });

    test('shows the resolved identity when the test login succeeds', async () => {
      serveSecurityConfig(NO_SSO_CONFIG);
      const testLogin = serveTestLogin({ validateToken: SIGNED_IN_RESULT });
      await configureNewProvider('google');
      await switchToPublicClient();

      await userEvent.click(testLoginButton());

      const details = dialog().getByTestId('sso-test-login-details');

      await expect.element(details).toHaveTextContent('alice@example.com');
      await expect.element(details).toHaveTextContent('DataConsumer');

      expect(testLogin.tokenValidations).toEqual([
        expect.objectContaining({ idToken: 'browser-test-id-token' }),
      ]);
    });

    test('shows why the configuration would reject the login', async () => {
      serveSecurityConfig(NO_SSO_CONFIG);
      serveTestLogin({ validateToken: DOMAIN_REJECTED });
      await configureNewProvider('google');
      await switchToPublicClient();

      await userEvent.click(testLoginButton());

      await expect
        .element(dialog().getByText(/principal-domain rules/i))
        .toBeVisible();
    });
  });

  test('gates an edit only when it changes how users sign in', async () => {
    serveSecurityConfig(EXISTING_GOOGLE_CONFIG);
    await openSsoSettings();
    // An existing Google configuration opens on its Overview tab.
    const configureTab = page.getByRole('tab', { name: 'Configure' });

    await expect
      .element(configureTab, { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.click(configureTab);

    await expect.element(saveButton()).toBeVisible();

    await userEvent.fill(formField('sessionExpiry'), '7200');

    await expect.element(saveButton()).toBeEnabled();
    await expect.element(saveAnywayButton()).not.toBeInTheDocument();

    await userEvent.fill(formField('clientId'), 'another-client-id');

    await expect.element(saveButton()).toBeDisabled();
    await expect.element(saveAnywayButton()).toBeVisible();
  });

  test('an Okta SAML metadata upload fills the IdP and is sent for validation', async () => {
    const security = serveSecurityConfig(NO_SSO_CONFIG);
    // A saved new configuration signs everybody out with
    // `location.replace('/signin')`, which would end the shared test page.
    // The PUT is refused, so the page stays and reports the error instead.
    worker.use(
      http.put('/api/v1/system/security/config', () =>
        HttpResponse.json(
          { code: 500, message: 'PUT refused by the test' },
          { status: 500 }
        )
      )
    );
    await configureNewProvider('saml');

    await userEvent.upload(
      page.getByTestId('file-upload-input'),
      new File([OKTA_SAML_METADATA], 'saml-metadata-okta.xml', {
        type: 'text/xml',
      })
    );

    await expect
      .element(page.getByTestId('change-metadata-xml-btn'))
      .toBeVisible();
    await expect
      .element(formField('samlConfiguration/idp/entityId'))
      .toHaveValue(OKTA_ENTITY_ID);

    await userEvent.click(saveAnywayButton());

    await expect.poll(() => security.validations).toHaveLength(1);

    const { idp } = security.validations[0].authenticationConfiguration
      .samlConfiguration as {
      idp: { entityId: string; idpX509Certificate: string };
    };

    expect(idp.entityId).toBe(OKTA_ENTITY_ID);
    expect(idp.idpX509Certificate).toContain(
      'MIIDyzCCArOgAwIBAgIUIZV2P9D5F0Ty'
    );
  });
});
