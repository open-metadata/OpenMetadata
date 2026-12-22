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

import { render, screen } from '@testing-library/react';
import { AuthProvider } from '../../../generated/settings/settings';
import ServiceDocPanel from '../../common/ServiceDocPanel/ServiceDocPanel';
import SSODocPanel from './SSODocPanel';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../common/ServiceDocPanel/ServiceDocPanel', () =>
  jest.fn(
    ({
      activeField,
      serviceName,
    }: {
      activeField?: string;
      serviceName: string;
    }) => (
      <div data-testid="service-doc-panel">
        <span data-testid="doc-file">{serviceName}</span>
        <span data-testid="doc-section">{activeField}</span>
      </div>
    )
  )
);

jest.mock('../SsoProviderIcon/SsoProviderIcon', () => jest.fn(() => <span />));

describe('SSODocPanel', () => {
  it.each([
    ['root/authenticationConfiguration/oidcConfiguration/id', 'id'],
    ['root/authenticationConfiguration/clientId', 'clientId'],
    ['root/authenticationConfiguration/oidcConfiguration/scope', 'scopes'],
    [
      'root/authenticationConfiguration/oidcConfiguration/secret',
      'clientSecret',
    ],
  ])('highlights the doc section for %s', (activeField, section) => {
    render(
      <SSODocPanel activeField={activeField} serviceName={AuthProvider.Azure} />
    );

    expect(screen.getByTestId('doc-file')).toHaveTextContent(
      'azureSSOClientConfig'
    );
    expect(screen.getByTestId('doc-section')).toHaveTextContent(
      new RegExp(`^${section}$`)
    );
  });

  it('turns off the entity summary block of the docs panel', () => {
    render(<SSODocPanel serviceName={AuthProvider.Google} />);

    expect(ServiceDocPanel).toHaveBeenCalledWith(
      expect.objectContaining({ showEntitySummary: false }),
      expect.anything()
    );
  });

  // Field names that merely contain "id" keep their own section; the panel reads the last
  // segment of the path it is given.
  it.each([
    'root/authenticationConfiguration/samlConfiguration/idp/entityId',
    'root/authenticationConfiguration/samlConfiguration/idp/nameId',
    'root/authenticationConfiguration/samlConfiguration/idp/idpX509Certificate',
    'root/authenticationConfiguration/samlConfiguration/security/tokenValidity',
  ])('does not send %s to the OIDC Client ID section', (activeField) => {
    render(
      <SSODocPanel activeField={activeField} serviceName={AuthProvider.Saml} />
    );

    expect(screen.getByTestId('doc-section')).toHaveTextContent(activeField);
    expect(screen.getByTestId('doc-section')).not.toHaveTextContent(/^id$/);
  });
});
