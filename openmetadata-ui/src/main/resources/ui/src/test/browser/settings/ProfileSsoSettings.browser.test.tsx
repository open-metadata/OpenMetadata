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
import { applyPatch, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Role } from '../../../generated/entity/teams/role';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import { serveNoSettingsSource } from './platformSettings';
import { renderSettings, resetSettingsModalAfterEach } from './settingsModal';

resetSettingsModalAfterEach();

const EXISTING_OKTA_CONFIG = {
  authenticationConfiguration: {
    provider: 'okta',
    providerName: 'Okta',
    clientType: 'public',
    authority: 'https://test.okta.com/oauth2/default',
    clientId: 'okta-client-id',
    callbackUrl: 'http://localhost:8585/callback',
    publicKeyUrls: ['https://test.okta.com/oauth2/default/v1/keys'],
    jwtPrincipalClaims: ['email'],
    enableSelfSignup: true,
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

const BASIC_CONFIG = {
  ...EXISTING_OKTA_CONFIG,
  authenticationConfiguration: {
    ...EXISTING_OKTA_CONFIG.authenticationConfiguration,
    provider: 'basic',
  },
};

// The server masks a stored secret this way on every read.
const MASKED_SECRET = '*********';

/** An LDAP deployment as the server returns it; saving it patches in place. */
const EXISTING_LDAP_CONFIG = {
  ...EXISTING_OKTA_CONFIG,
  authenticationConfiguration: {
    provider: 'ldap',
    providerName: 'LDAP',
    clientType: 'public',
    authority: 'http://localhost:8585/api/v1/auth/login',
    callbackUrl: 'http://localhost:8585/callback',
    publicKeyUrls: ['http://localhost:8585/api/v1/system/config/jwks'],
    jwtPrincipalClaims: ['email', 'preferred_username', 'sub'],
    enableSelfSignup: false,
    ldapConfiguration: {
      host: 'ldap.example.com',
      port: 389,
      maxPoolSize: 3,
      isFullDn: false,
      dnAdminPrincipal: 'cn=admin,dc=example,dc=com',
      dnAdminPassword: MASKED_SECRET,
      sslEnabled: false,
      userBaseDN: 'ou=people,dc=example,dc=com',
      mailAttributeName: 'mail',
      recursiveGroupMembership: false,
    },
  },
};

interface SecurityConfig {
  authenticationConfiguration: Record<string, unknown>;
  authorizerConfiguration: typeof EXISTING_OKTA_CONFIG.authorizerConfiguration;
}

const SAML_ENTITY_ID =
  'https://sts.example.com/00000000-0000-0000-0000-000000000000/';
const SAML_METADATA = `<?xml version="1.0" encoding="utf-8"?><EntityDescriptor entityID="${SAML_ENTITY_ID}" xmlns="urn:oasis:names:tc:SAML:2.0:metadata"><IDPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol"><KeyDescriptor use="signing"><KeyInfo xmlns="http://www.w3.org/2000/09/xmldsig#"><X509Data><X509Certificate>MIICsDCCAhmgAwIBAgIJAKqMqMqMqMqMMA0GCSqGSIb3DQEBCwUA</X509Certificate></X509Data></KeyInfo></KeyDescriptor><SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="https://sso.example.com/00000000-0000-0000-0000-000000000000/saml2" /></IDPSSODescriptor></EntityDescriptor>`;

const ROLES: Role[] = [
  {
    id: 'role-data-consumer',
    name: 'DataConsumer',
    displayName: 'Data Consumer',
    fullyQualifiedName: 'DataConsumer',
    policies: [],
  },
  {
    id: 'role-data-steward',
    name: 'DataSteward',
    displayName: 'Data Steward',
    fullyQualifiedName: 'DataSteward',
    policies: [],
  },
];

interface SecurityWrites {
  puts: SecurityConfig[];
  patches: Operation[][];
  roleSearches: string[];
  current: () => SecurityConfig;
}

/**
 * The security configuration as the server keeps it: PUT stores and returns
 * it, a JSON Patch applies to it (204); validation passes.
 */
const serveSecurityConfig = (initial: SecurityConfig): SecurityWrites => {
  let current = structuredClone(initial);
  const writes: SecurityWrites = {
    puts: [],
    patches: [],
    roleSearches: [],
    current: () => current,
  };
  worker.use(
    http.get('/api/v1/system/security/config', () =>
      HttpResponse.json(current)
    ),
    http.put('/api/v1/system/security/config', async ({ request }) => {
      current = (await request.json()) as SecurityConfig;
      writes.puts.push(current);

      return HttpResponse.json(current);
    }),
    http.patch('/api/v1/system/security/config', async ({ request }) => {
      const ops = (await request.json()) as Operation[];
      writes.patches.push(ops);
      current = applyPatch(structuredClone(current), ops).newDocument;

      return new HttpResponse(null, { status: 204 });
    }),
    http.post('/api/v1/system/security/validate', () =>
      HttpResponse.json({
        status: 'success',
        message: 'ok',
        results: [],
        errors: [],
      })
    ),
    http.get('/api/v1/roles/search', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q')?.toLowerCase();
      if (q) {
        writes.roleSearches.push(q);
      }
      const data = ROLES.filter(
        ({ name }) => !q || name.toLowerCase().includes(q)
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

  return writes;
};

const ssoField = (path: string) => page.getByCSS(`[id="root/${path}"]`);

const openSso = async () => {
  await renderSettings('sso');

  await expect
    .element(page.getByTestId('sso-panel'), { timeout: scaled(30_000) })
    .toBeVisible();
};

const configureProvider = async (provider: string) => {
  await userEvent.click(page.getByTestId(`sso-provider-${provider}`));

  await expect.element(page.getByTestId('sso-configure-form')).toBeVisible();
};

const pickRole = async (
  writes: SecurityWrites,
  input: ReturnType<typeof page.getByRole>,
  roleName: string,
  displayName: string
) => {
  await userEvent.fill(input, roleName);

  await expect
    .poll(() => writes.roleSearches)
    .toContain(roleName.toLowerCase());

  await userEvent.click(
    page.getByRole('option', { name: displayName, exact: true })
  );
  // Multi-select keeps its listbox open after a pick, which blocks the next field.
  await userEvent.keyboard('{Escape}');

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
};

/** Maps an LDAP group to a role and picks a reassignable role. */
const mapLdapRoles = async (writes: SecurityWrites) => {
  await userEvent.click(page.getByTestId('add-mapping-btn'));
  await userEvent.fill(
    page.getByRole('textbox', { name: 'LDAP Group DN' }),
    'cn=admins,ou=groups,dc=example,dc=com'
  );
  await pickRole(
    writes,
    page
      .getByCSS('[data-testid^="mapping-card-"]')
      .getByRole('combobox', { name: /Roles$/ }),
    'DataConsumer',
    'Data Consumer'
  );
  await pickRole(
    writes,
    page
      .getByTestId(
        'sso-configuration-form-array-field-template-authReassignRoles'
      )
      .getByRole('combobox'),
    'DataSteward',
    'Data Steward'
  );
};

interface LdapRoles {
  ldapConfiguration: { authRolesMapping: string; authReassignRoles: string[] };
}

const expectLdapRoles = ({ ldapConfiguration }: LdapRoles) => {
  expect(JSON.parse(ldapConfiguration.authRolesMapping)).toEqual({
    'cn=admins,ou=groups,dc=example,dc=com': ['DataConsumer'],
  });
  expect(ldapConfiguration.authReassignRoles).toEqual(['DataSteward']);
};

describe('Profile › Single Sign-On', suiteTimeout(180_000), () => {
  beforeEach(() => {
    serveNoSettingsSource();
  });

  test('LDAP role mappings and reassigned roles are saved with the configuration', async () => {
    const writes = serveSecurityConfig(BASIC_CONFIG);
    // A saved new configuration signs everybody out with
    // `location.replace('/signin')`, which would end the shared test page
    // (and cannot be stubbed in a real browser). The PUT body is recorded,
    // then refused, so the page stays and reports the error instead.
    worker.use(
      http.put('/api/v1/system/security/config', async ({ request }) => {
        writes.puts.push((await request.json()) as SecurityConfig);

        return HttpResponse.json(
          { code: 500, message: 'PUT recorded by the test' },
          { status: 500 }
        );
      })
    );
    await openSso();
    await configureProvider('ldap');
    await mapLdapRoles(writes);
    await userEvent.click(page.getByTestId('save-anyway-sso-configuration'));

    await expect
      .element(page.getByText('PUT recorded by the test'))
      .toBeVisible();

    expect(writes.puts).toHaveLength(1);
    expect(writes.patches).toHaveLength(0);

    expectLdapRoles(
      writes.puts[0].authenticationConfiguration as unknown as LdapRoles
    );
  });

  test('an existing LDAP configuration patches role mappings and reassigned roles', async () => {
    const writes = serveSecurityConfig(EXISTING_LDAP_CONFIG);
    await openSso();
    await userEvent.click(page.getByTestId('sso-tab-configure'));

    await expect.element(page.getByTestId('sso-configure-form')).toBeVisible();

    await mapLdapRoles(writes);
    await userEvent.click(page.getByTestId('save-anyway-sso-configuration'));

    await expect.poll(() => writes.patches.length).toBe(1);
    await expect
      .element(page.getByText('Configuration saved successfully').first())
      .toBeVisible();

    expect(writes.puts).toHaveLength(0);

    expectLdapRoles(
      writes.current().authenticationConfiguration as unknown as LdapRoles
    );
  });

  test('an existing configuration patches self signup and discards unsaved edits', async () => {
    const writes = serveSecurityConfig(EXISTING_OKTA_CONFIG);
    await openSso();

    await userEvent.click(page.getByTestId('sso-self-signup-toggle'));

    await expect
      .poll(() => writes.patches)
      .toEqual([
        [
          {
            op: 'replace',
            path: '/authenticationConfiguration/enableSelfSignup',
            value: false,
          },
        ],
      ]);

    await userEvent.click(page.getByTestId('sso-tab-configure'));
    const clientId = ssoField('authenticationConfiguration/clientId');

    await expect.element(clientId).toHaveValue('okta-client-id');

    await userEvent.fill(clientId, 'changed-client-id');
    await userEvent.click(page.getByTestId('cancel-sso-configuration'));

    await expect
      .element(page.getByTestId('unsaved-changes-popover'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('unsaved-changes-popover-confirm'));

    await expect.element(clientId).toHaveValue('okta-client-id');
    expect(writes.puts).toHaveLength(0);
  });

  test('an existing configuration shows its client type but does not let it change', async () => {
    serveSecurityConfig(EXISTING_OKTA_CONFIG);
    await openSso();

    await userEvent.click(page.getByTestId('sso-tab-configure'));
    const publicClient = page.getByRole('radio', { name: /^public$/i });

    await expect.element(publicClient).toBeChecked();
    await expect.element(publicClient).toBeDisabled();
    await expect
      .element(page.getByRole('radio', { name: /^confidential$/i }))
      .toBeDisabled();
  });

  test('Test Login opens as a sub page and Back keeps the edited values', async () => {
    serveSecurityConfig(EXISTING_OKTA_CONFIG);
    // The provider is not a real IdP, so the test sign-in fails fast.
    worker.use(
      http.post('/api/v1/system/security/test-login/start', () =>
        HttpResponse.json(
          { code: 400, message: 'Stubbed test login' },
          { status: 400 }
        )
      )
    );
    await openSso();
    const header = page.getByTestId('profile-content-header');
    const breadcrumb = header.getByRole('list', { name: 'Breadcrumb' });

    await userEvent.click(header.getByTestId('sso-tab-configure'));
    const clientId = ssoField('authenticationConfiguration/clientId');
    await userEvent.fill(clientId, 'edited-client-id');

    await expect.element(header.getByTestId('show-hint-toggle')).toBeVisible();

    await userEvent.click(page.getByTestId('test-login-sso-configuration'));

    await expect.element(page.getByTestId('sso-test-login-page')).toBeVisible();
    await expect.element(breadcrumb.getByText('Test Login')).toBeVisible();
    await expect
      .element(page.getByTestId('sso-configure-form-body'))
      .not.toBeVisible();
    await expect
      .element(page.getByTestId('sso-configure-footer'))
      .not.toBeVisible();
    await expect
      .element(header.getByTestId('sso-tab-configure'))
      .not.toBeInTheDocument();
    await expect
      .element(header.getByTestId('show-hint-toggle'))
      .not.toBeInTheDocument();

    await userEvent.click(breadcrumb.getByRole('link', { name: 'Okta' }));

    await expect
      .element(page.getByTestId('sso-test-login-page'))
      .not.toBeInTheDocument();
    await expect.element(clientId).toHaveValue('edited-client-id');
    await expect.element(header.getByTestId('sso-tab-configure')).toBeVisible();
  });

  test('SAML metadata upload fills the IdP fields', async () => {
    serveSecurityConfig(BASIC_CONFIG);
    await openSso();
    await configureProvider('saml');
    const entityId = ssoField(
      'authenticationConfiguration/samlConfiguration/idp/entityId'
    );

    await expect.element(entityId).not.toHaveValue(SAML_ENTITY_ID);

    await userEvent.upload(
      page.getByTestId('sso-saml-metadata-input'),
      new File([SAML_METADATA], 'saml-metadata-valid.xml', {
        type: 'text/xml',
      })
    );

    await expect.element(entityId).toHaveValue(SAML_ENTITY_ID);
  });
});
