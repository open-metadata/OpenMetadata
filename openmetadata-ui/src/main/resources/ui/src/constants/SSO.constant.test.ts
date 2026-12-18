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

import { getPublicClientUISchema, getSSOUISchema } from './SSO.constant';

type Schema = Record<string, Record<string, Record<string, string>>>;

describe('SSO placeholders', () => {
  it('shows a domain, not a URL, as the principal domain example', () => {
    const { authorizerConfiguration } = getSSOUISchema('azure') as Schema;

    expect(authorizerConfiguration.principalDomain['ui:placeholder']).toBe(
      'e.g. company.com'
    );
  });

  it("shows the selected provider's examples", () => {
    const { authenticationConfiguration } = getSSOUISchema('azure') as Schema;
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
    const { authenticationConfiguration } = getSSOUISchema('google') as Schema;

    expect(authenticationConfiguration.authority['ui:placeholder']).toBe(
      'e.g. https://accounts.google.com'
    );
    expect(
      getPublicClientUISchema('google').publicKeyUrls['ui:placeholder']
    ).toContain('googleapis.com');
  });

  it('shows no provider example for providers without one', () => {
    expect(
      getPublicClientUISchema('saml').authority['ui:placeholder' as never]
    ).toBeUndefined();
  });
});
