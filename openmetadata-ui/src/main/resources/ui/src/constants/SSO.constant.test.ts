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

import {
  getPublicClientUISchema,
  getSSOUISchema,
  PROVIDER_UI_SCHEMAS,
} from './SSO.constant';

jest.mock('../utils/i18next/LocalUtil', () => ({
  __esModule: true,
  default: {
    t: (key: string, params?: { value: string }) => `${key}:${params?.value}`,
  },
}));

type Schema = Record<string, Record<string, Record<string, string>>>;

describe('SSO placeholders', () => {
  it('shows a domain, not a URL, as the principal domain example', () => {
    const { authorizerConfiguration } = getSSOUISchema(
      'azure'
    ) as unknown as Schema;

    expect(authorizerConfiguration.principalDomain['ui:placeholder']).toBe(
      'message.example-value:company.com'
    );
  });

  it("shows the selected provider's examples", () => {
    const { authenticationConfiguration } = getSSOUISchema(
      'azure'
    ) as unknown as Schema;
    const oidc =
      authenticationConfiguration.oidcConfiguration as unknown as Schema[string];

    expect(authenticationConfiguration.authority['ui:placeholder']).toContain(
      'login.microsoftonline.com'
    );
    expect(oidc.discoveryUri['ui:placeholder']).toContain(
      'login.microsoftonline.com'
    );
    expect(oidc.id['ui:placeholder']).not.toContain('googleusercontent');
    // the provider's own fields are kept
    expect(oidc.tenant['ui:title']).toBe('OIDC Tenant');
  });

  it('keeps Google examples for Google', () => {
    const { authenticationConfiguration } = getSSOUISchema(
      'google'
    ) as unknown as Schema;

    expect(authenticationConfiguration.authority['ui:placeholder']).toBe(
      'message.example-value:https://accounts.google.com'
    );
    expect(
      getPublicClientUISchema('google').publicKeyUrls['ui:placeholder']
    ).toContain('googleapis.com');
  });

  it('keeps the OIDC section title for Custom OIDC', () => {
    const { authenticationConfiguration } = getSSOUISchema(
      'custom-oidc'
    ) as unknown as Schema;

    expect(authenticationConfiguration.oidcConfiguration['ui:title']).toBe(
      'OIDC Configuration'
    );
  });

  it("keeps the provider's own settings on fields that get an example", () => {
    const hidden = { 'ui:widget': 'hidden', 'ui:hideError': true };
    const azureSchema = PROVIDER_UI_SCHEMAS.azure;
    PROVIDER_UI_SCHEMAS.azure = {
      ...azureSchema,
      authority: hidden,
      clientId: hidden,
      oidcConfiguration: {
        ...(azureSchema.oidcConfiguration as object),
        id: hidden,
        discoveryUri: hidden,
      },
    };

    try {
      const { authenticationConfiguration } = getSSOUISchema(
        'azure'
      ) as unknown as Schema;
      const oidc =
        authenticationConfiguration.oidcConfiguration as unknown as Schema[string];

      for (const field of [
        authenticationConfiguration.authority,
        authenticationConfiguration.clientId,
        oidc.id,
        oidc.discoveryUri,
      ]) {
        expect(field['ui:widget']).toBe('hidden');
      }

      // the provider's other OIDC fields are kept too
      expect(oidc.tenant['ui:title']).toBe('OIDC Tenant');
    } finally {
      PROVIDER_UI_SCHEMAS.azure = azureSchema;
    }
  });

  it('shows no provider example for providers without one', () => {
    const { authority, publicKeyUrls } = getPublicClientUISchema('saml');

    expect(authority['ui:placeholder' as never]).toBeUndefined();
    expect(publicKeyUrls['ui:placeholder' as never]).toBeUndefined();
  });
});
