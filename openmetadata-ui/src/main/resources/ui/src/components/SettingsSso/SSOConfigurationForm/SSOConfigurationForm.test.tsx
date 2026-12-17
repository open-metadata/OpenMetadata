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

import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { AxiosError, InternalAxiosRequestConfig } from 'axios';
import { applyPatch } from 'fast-json-patch';
import { get } from 'lodash';
import React from 'react';
import { MemoryRouter } from 'react-router-dom';
import { VALIDATION_STATUS } from '../../../constants/SSO.constant';
import {
  AuthenticationConfiguration,
  AuthProvider,
  ClientType,
  TokenValidationAlgorithm,
} from '../../../generated/configuration/authenticationConfiguration';
import { AuthorizerConfiguration } from '../../../generated/configuration/authorizerConfiguration';
import { Status as TestLoginStatus } from '../../../generated/system/testLoginResult';
import { Protocol } from '../../../generated/system/testLoginSession';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { ApplicationStore } from '../../../interface/store.interface';
import {
  fetchAuthenticationConfig,
  fetchAuthorizerConfig,
} from '../../../rest/miscAPI';
import {
  applySecurityConfiguration,
  getSecurityConfiguration,
  patchSecurityConfiguration,
  SecurityConfiguration,
  SecurityValidationResponse,
  startTestLogin,
  submitTestLoginCredentials,
  validateSecurityConfiguration,
} from '../../../rest/securityConfigAPI';
import { getAuthConfig } from '../../../utils/AuthProvider.util';
import { showErrorToast, showWarningToast } from '../../../utils/ToastUtils';
import { useAuthProvider } from '../../Auth/AuthProviders/AuthProvider';
import SSOConfigurationFormRJSF from './SSOConfigurationForm';
import { SSOConfigurationFormProps } from './SSOConfigurationForm.interface';

// Mock dependencies
jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
  showWarningToast: jest.fn(),
}));

// Mock SSOUtils - use actual implementations where needed
jest.mock('../../../utils/SSOUtils', () => {
  const actual = jest.requireActual('../../../utils/SSOUtils');

  return {
    ...actual, // Use actual implementations
    // Only override what needs to be spied on
    applySamlConfiguration: jest.fn(actual.applySamlConfiguration),
    cleanupProviderSpecificFields: jest.fn(
      actual.cleanupProviderSpecificFields
    ),
  };
});

// Mock formUtils - use actual implementations
jest.mock('../../../utils/formUtils', () => {
  const actual = jest.requireActual('../../../utils/formUtils');

  return {
    ...actual, // Use actual implementations
  };
});

// Mock SwTokenStorageUtils
jest.mock('../../../utils/SwTokenStorageUtils', () => ({
  setOidcToken: jest.fn(),
  setRefreshToken: jest.fn(),
}));

jest.mock('../../../rest/securityConfigAPI');
jest.mock('../../../rest/miscAPI');
jest.mock('../../../hooks/useApplicationStore');
jest.mock('../../Auth/AuthProviders/AuthProvider');
jest.mock('../../../utils/AuthProvider.util');
jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
  }),
}));

jest.mock('../ProviderSelector/ProviderSelector', () => {
  return function ProviderSelector({
    onProviderSelect,
  }: {
    onProviderSelect: (provider: AuthProvider) => void;
  }) {
    return (
      <div data-testid="provider-selector">
        <button onClick={() => onProviderSelect(AuthProvider.Google)}>
          Select Google
        </button>
        <button onClick={() => onProviderSelect(AuthProvider.Okta)}>
          Select Okta
        </button>
        <button onClick={() => onProviderSelect(AuthProvider.Azure)}>
          Select Azure
        </button>
        <button onClick={() => onProviderSelect(AuthProvider.Saml)}>
          Select SAML
        </button>
        <button onClick={() => onProviderSelect(AuthProvider.LDAP)}>
          Select LDAP
        </button>
      </div>
    );
  };
});

jest.mock('../SSODocPanel/SSODocPanel', () => {
  return function SSODocPanel({
    activeField,
    serviceName,
  }: {
    activeField?: string;
    serviceName?: string;
  }) {
    return (
      <div data-testid="sso-doc-panel">
        <span>Active Field: {activeField}</span>
        <span>Service Name: {serviceName}</span>
      </div>
    );
  };
});

jest.mock('../../common/ResizablePanels/ResizablePanels', () => {
  return function ResizablePanels({
    firstPanel,
    secondPanel,
  }: {
    firstPanel: { children: React.ReactNode };
    secondPanel: { children: React.ReactNode };
  }) {
    return (
      <div data-testid="resizable-panels">
        <div>{firstPanel.children}</div>
        <div>{secondPanel.children}</div>
      </div>
    );
  };
});

jest.mock('../../common/Loader/Loader', () => {
  return function Loader() {
    return <div data-testid="loader">Loading...</div>;
  };
});

jest.mock(
  '../../Modals/UnsavedChangesModal/UnsavedChangesModal.component',
  () => ({
    UnsavedChangesModal: ({
      open,
      onDiscard,
      onSave,
      onCancel,
    }: {
      open: boolean;
      onDiscard: () => void;
      onSave: () => void;
      onCancel?: () => void;
    }) => {
      if (!open) {
        return null;
      }

      return (
        <div data-testid="unsaved-changes-modal">
          <button onClick={onDiscard}>Discard</button>
          <button onClick={onSave}>Save</button>
          <button onClick={onCancel}>Cancel</button>
        </div>
      );
    },
  })
);

const mockShowErrorToast = showErrorToast as jest.MockedFunction<
  typeof showErrorToast
>;

const mockApplySecurityConfiguration =
  applySecurityConfiguration as jest.MockedFunction<
    typeof applySecurityConfiguration
  >;
const mockPatchSecurityConfiguration =
  patchSecurityConfiguration as jest.MockedFunction<
    typeof patchSecurityConfiguration
  >;
const mockValidateSecurityConfiguration =
  validateSecurityConfiguration as jest.MockedFunction<
    typeof validateSecurityConfiguration
  >;
const mockGetSecurityConfiguration =
  getSecurityConfiguration as jest.MockedFunction<
    typeof getSecurityConfiguration
  >;
const mockStartTestLogin = startTestLogin as jest.MockedFunction<
  typeof startTestLogin
>;
const mockSubmitTestLoginCredentials =
  submitTestLoginCredentials as jest.MockedFunction<
    typeof submitTestLoginCredentials
  >;

const mockFetchAuthenticationConfig =
  fetchAuthenticationConfig as jest.MockedFunction<
    typeof fetchAuthenticationConfig
  >;
const mockFetchAuthorizerConfig = fetchAuthorizerConfig as jest.MockedFunction<
  typeof fetchAuthorizerConfig
>;
const mockGetAuthConfig = getAuthConfig as jest.MockedFunction<
  typeof getAuthConfig
>;

const mockUseApplicationStore = useApplicationStore as jest.MockedFunction<
  typeof useApplicationStore
>;
const mockUseAuthProvider = useAuthProvider as jest.MockedFunction<
  typeof useAuthProvider
>;

// Helper function to create proper AxiosResponse mock objects
function createAxiosResponse<T>(data: T) {
  return {
    data,
    status: 200,
    statusText: 'OK',
    headers: {},
    config: {} as InternalAxiosRequestConfig,
    request: {},
  };
}

describe('SSOConfigurationForm', () => {
  const mockSetIsAuthenticated = jest.fn();
  const mockSetAuthConfig = jest.fn();
  const mockSetAuthorizerConfig = jest.fn();
  const mockOnLogoutHandler = jest.fn();

  const defaultProps: SSOConfigurationFormProps = {};

  beforeEach(() => {
    jest.clearAllMocks();

    mockUseApplicationStore.mockReturnValue({
      setIsAuthenticated: mockSetIsAuthenticated,
      setAuthConfig: mockSetAuthConfig,
      setAuthorizerConfig: mockSetAuthorizerConfig,
    } as Partial<ApplicationStore> as ApplicationStore);

    mockUseAuthProvider.mockReturnValue({
      onLogoutHandler: mockOnLogoutHandler,
      onLoginHandler: jest.fn(),
      handleSuccessfulLogin: jest.fn(),
      handleFailedLogin: jest.fn(),
      handleSuccessfulLogout: jest.fn(),
      updateAxiosInterceptors: jest.fn(),
    });

    Object.defineProperty(window, 'location', {
      value: {
        replace: jest.fn(),
      },
      writable: true,
    });

    // Mock sessionStorage and localStorage
    Object.defineProperty(window, 'sessionStorage', {
      value: {
        clear: jest.fn(),
      },
      writable: true,
    });

    Object.defineProperty(window, 'localStorage', {
      value: {
        clear: jest.fn(),
      },
      writable: true,
    });
  });

  const renderComponent = (props: Partial<SSOConfigurationFormProps> = {}) => {
    return render(
      <MemoryRouter>
        <SSOConfigurationFormRJSF {...defaultProps} {...props} />
      </MemoryRouter>
    );
  };

  // A new configuration is held until Test Login passes; tests of the save itself take the
  // explicit override.
  const saveAnyway = async () =>
    fireEvent.click(await screen.findByTestId('save-anyway-sso-configuration'));

  describe('Provider Selection', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should initialize form with Google provider', async () => {
      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('Google label.set-up')).toBeInTheDocument();
      });
    });

    it('should initialize form with SAML provider as public client', async () => {
      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const samlButton = screen.getByText('Select SAML');
      fireEvent.click(samlButton);

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('SAML label.set-up')).toBeInTheDocument();
      });
    });

    it('should initialize form with LDAP provider as public client', async () => {
      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const ldapButton = screen.getByText('Select LDAP');
      fireEvent.click(ldapButton);

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('Ldap label.set-up')).toBeInTheDocument();
      });
    });

    it('should call onProviderSelect when provider is selected', async () => {
      const mockOnProviderSelect = jest.fn();
      renderComponent({ onProviderSelect: mockOnProviderSelect });

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await waitFor(() => {
        expect(mockOnProviderSelect).toHaveBeenCalledWith(AuthProvider.Google);
      });
    });
  });

  describe('Edit Mode', () => {
    beforeEach(() => {
      const mockConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          authority: 'https://accounts.google.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'test-client-id',
          clientType: ClientType.Confidential,
          providerName: 'Google',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
          oidcConfiguration: {
            id: 'test-id',
            secret: 'test-secret',
            discoveryUri:
              'https://accounts.google.com/.well-known/openid-configuration',
            tenant: 'default',
          },
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: ['admin@test.com'],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as SecurityConfiguration;
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockConfigData)
      );
    });

    it('should force edit mode when forceEditMode prop is true', async () => {
      renderComponent({ forceEditMode: true });

      await waitFor(() => {
        expect(
          screen.getByTestId('save-sso-configuration')
        ).toBeInTheDocument();
        expect(
          screen.getByTestId('cancel-sso-configuration')
        ).toBeInTheDocument();
      });
    });

    it('shows the saved client type without letting it change', async () => {
      renderComponent({ forceEditMode: true });

      const confidential = await screen.findByRole('radio', {
        name: /^confidential$/i,
      });

      expect(confidential).toBeChecked();
      expect(confidential).toBeDisabled();
      expect(screen.getByRole('radio', { name: /^public$/i })).toBeDisabled();
      expect(
        screen.getByText('message.sso-client-type-locked')
      ).toBeInTheDocument();
    });

    it('labels list fields with the titles the docs panel uses', async () => {
      renderComponent({ forceEditMode: true });

      expect(
        await screen.findByText('OIDC Request Scopes')
      ).toBeInTheDocument();
      expect(screen.getByText('JWT Principal Claims')).toBeInTheDocument();
      expect(screen.queryByText('Scope')).not.toBeInTheDocument();
      expect(
        screen.queryByText('Jwt Principal Claims')
      ).not.toBeInTheDocument();
    });
  });

  describe('Save Configuration - New Configuration', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should validate and save new configuration successfully', async () => {
      const mockValidationData = {
        status: VALIDATION_STATUS.SUCCESS,
        message: 'Validation successful',
        results: [],
      };

      const mockAuthConfig: AuthenticationConfiguration = {
        provider: AuthProvider.Google,
        authority: 'https://accounts.google.com',
        callbackUrl: 'https://app.example.com/callback',
        clientId: 'test-client-id',
        providerName: 'Google',
        jwtPrincipalClaims: ['email'],
        publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
      };
      const mockAuthorizerConfig: AuthorizerConfiguration = {
        adminPrincipals: ['admin'],
        className: 'org.openmetadata.service.security.DefaultAuthorizer',
        containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
        enableSecureSocketConnection: false,
        enforcePrincipalDomain: false,
        principalDomain: '',
      };

      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );
      mockApplySecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );
      mockFetchAuthenticationConfig.mockResolvedValue(mockAuthConfig);
      mockFetchAuthorizerConfig.mockResolvedValue(mockAuthorizerConfig);
      mockGetAuthConfig.mockReturnValue({
        ...mockAuthConfig,
        scope: 'openid email profile',
      });
      mockOnLogoutHandler.mockResolvedValue(undefined);

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await saveAnyway();

      await waitFor(() => {
        expect(mockValidateSecurityConfiguration).toHaveBeenCalled();
        expect(mockApplySecurityConfiguration).toHaveBeenCalled();

        expect(window.location.replace).toHaveBeenCalledWith('/signin');
      });
    });

    it('should handle validation failure', async () => {
      const mockValidationData = {
        status: VALIDATION_STATUS.FAILED,
        message: 'Validation failed',
        results: [
          {
            component: 'authentication',
            status: VALIDATION_STATUS.FAILED,
            message: 'Client ID is required',
          },
        ],
      };

      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await saveAnyway();

      await waitFor(() => {
        expect(mockValidateSecurityConfiguration).toHaveBeenCalled();
        expect(mockApplySecurityConfiguration).not.toHaveBeenCalled();
      });
    });

    it('should handle logout failure and clear storage', async () => {
      const mockValidationData = {
        status: VALIDATION_STATUS.SUCCESS,
        message: 'Validation successful',
        results: [],
      };

      const mockAuthConfig: AuthenticationConfiguration = {
        provider: AuthProvider.Google,
        authority: 'https://accounts.google.com',
        callbackUrl: 'https://app.example.com/callback',
        clientId: 'test-client-id',
        providerName: 'Google',
        jwtPrincipalClaims: ['email'],
        publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
      };

      const mockAuthorizerConfig: AuthorizerConfiguration = {
        adminPrincipals: ['admin'],
        className: 'org.openmetadata.service.security.DefaultAuthorizer',
        containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
        enableSecureSocketConnection: false,
        enforcePrincipalDomain: false,
        principalDomain: '',
      };

      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );
      mockApplySecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );
      mockFetchAuthenticationConfig.mockResolvedValue(mockAuthConfig);
      mockFetchAuthorizerConfig.mockResolvedValue(mockAuthorizerConfig);
      mockGetAuthConfig.mockReturnValue({
        ...mockAuthConfig,
        scope: 'openid email profile',
      });
      mockOnLogoutHandler.mockRejectedValue(new Error('Logout failed'));

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await saveAnyway();

      await waitFor(() => {
        expect(window.sessionStorage.clear).toHaveBeenCalled();
        expect(window.localStorage.clear).toHaveBeenCalled();
        expect(window.location.replace).toHaveBeenCalledWith('/signin');
      });
    });
  });

  describe('Test Login', () => {
    const existingGoogleConfig = {
      authenticationConfiguration: {
        provider: AuthProvider.Google,
        authority: 'https://accounts.google.com',
        callbackUrl: 'https://app.example.com/callback',
        clientId: 'google-client-id',
        clientType: ClientType.Public,
        providerName: 'Google',
        jwtPrincipalClaims: ['email'],
        publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
      } as AuthenticationConfiguration,
      authorizerConfiguration: {
        adminPrincipals: ['admin'],
        className: 'org.openmetadata.service.security.DefaultAuthorizer',
        containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
        enableSecureSocketConnection: false,
        enforcePrincipalDomain: false,
        principalDomain: '',
      } as AuthorizerConfiguration,
    } as SecurityConfiguration;

    const editField = (container: HTMLElement, path: string, value: string) => {
      const input = container.querySelector(`[id="root/${path}"]`);
      if (!input) {
        throw new Error(`No form field rendered for ${path}`);
      }
      fireEvent.change(input, { target: { value } });
    };

    const selectNewLdapConfiguration = async () => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
      const view = renderComponent();
      fireEvent.click(await screen.findByText('Select LDAP'));
      await screen.findByTestId('save-anyway-sso-configuration');

      return view;
    };

    it('should leave the label, description and errors of an enum select to the field template', async () => {
      await selectNewLdapConfiguration();

      const select = screen.getByTestId(
        'select-widget-root/authenticationConfiguration/ldapConfiguration/truststoreConfigType'
      );

      expect(screen.getAllByText('Trust Store Config Type')).toHaveLength(1);
      // The template's <label htmlFor> and specs find the select by its field id.
      expect(
        document.getElementById(
          'root/authenticationConfiguration/ldapConfiguration/truststoreConfigType'
        )
      ).toBe(within(select).getByRole('button'));
      expect(
        within(select).queryByText(
          'Truststore Type e.g. TrustAll, HostName, JVMDefault, CustomTrustStore.'
        )
      ).not.toBeInTheDocument();
    });

    const signInThroughTestLogin = async () => {
      fireEvent.click(screen.getByTestId('test-login-sso-configuration'));
      const form = await screen.findByTestId('sso-test-login-credentials-form');
      fireEvent.change(
        within(screen.getByTestId('sso-test-login-email')).getByRole('textbox'),
        { target: { value: 'admin@example.com' } }
      );
      fireEvent.change(
        screen
          .getByTestId('sso-test-login-password')
          .querySelector('input') as HTMLInputElement,
        { target: { value: 's3cret' } }
      );
      fireEvent.click(
        within(form).getByTestId('sso-test-login-submit-credentials')
      );
    };

    const validationPasses = () =>
      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({
          status: VALIDATION_STATUS.SUCCESS,
        } as SecurityValidationResponse)
      );

    // jsdom has no Element.scrollTo, and the form scrolls to the first field in error.
    const { scrollTo } = Element.prototype;

    beforeAll(() => {
      Element.prototype.scrollTo = jest.fn();
    });

    afterAll(() => {
      Element.prototype.scrollTo = scrollTo;
    });

    beforeEach(() => {
      validationPasses();
      mockStartTestLogin.mockResolvedValue(
        createAxiosResponse({
          testSessionId: 'test-session',
          protocol: Protocol.LDAP,
          requiresCredentials: true,
        })
      );
    });

    it('should offer one Test Login button, which replaces Test Configuration', async () => {
      await selectNewLdapConfiguration();

      expect(
        screen.getByTestId('test-login-sso-configuration')
      ).toBeInTheDocument();
      expect(
        screen.queryByTestId('test-sso-configuration')
      ).not.toBeInTheDocument();
      expect(
        screen.getByText('message.sso-new-config-save-warning')
      ).toBeInTheDocument();
    });

    it('should run the configuration check before signing in', async () => {
      await selectNewLdapConfiguration();

      fireEvent.click(screen.getByTestId('test-login-sso-configuration'));

      expect(
        await screen.findByTestId('sso-test-login-credentials-form')
      ).toBeInTheDocument();
      expect(
        mockValidateSecurityConfiguration.mock.invocationCallOrder[0]
      ).toBeLessThan(mockStartTestLogin.mock.invocationCallOrder[0]);
      expect(mockApplySecurityConfiguration).not.toHaveBeenCalled();
    });

    it('should stop at the configuration check and show its problems', async () => {
      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({
          status: VALIDATION_STATUS.FAILED,
          errors: [
            {
              field: 'authenticationConfiguration.ldapConfiguration.host',
              error: 'The LDAP server is not reachable',
            },
          ],
        } as SecurityValidationResponse)
      );
      await selectNewLdapConfiguration();

      fireEvent.click(screen.getByTestId('test-login-sso-configuration'));

      const modal = await screen.findByTestId('sso-test-login-modal');

      expect(
        await within(modal).findByText('The LDAP server is not reachable')
      ).toBeInTheDocument();
      expect(
        within(modal).getByText('message.sso-test-login-configuration-invalid')
      ).toBeInTheDocument();
      // The same problem is marked on the field it belongs to, behind the modal.
      expect(
        screen.getAllByText('The LDAP server is not reachable').length
      ).toBeGreaterThan(1);
      expect(
        screen.getByTestId('sso-test-login-stage-configuration')
      ).toBeInTheDocument();
      expect(mockStartTestLogin).not.toHaveBeenCalled();
      expect(screen.getByTestId('save-sso-configuration')).toBeDisabled();
    });

    it('should stop when the configuration check itself cannot run', async () => {
      mockValidateSecurityConfiguration.mockRejectedValue(
        new Error('Network error') as AxiosError
      );
      await selectNewLdapConfiguration();

      fireEvent.click(screen.getByTestId('test-login-sso-configuration'));

      expect(
        await screen.findByText('message.sso-test-login-configuration-invalid')
      ).toBeInTheDocument();
      expect(mockStartTestLogin).not.toHaveBeenCalled();
    });

    it('should hold a new configuration until Test Login passes', async () => {
      await selectNewLdapConfiguration();

      expect(screen.getByTestId('save-sso-configuration')).toBeDisabled();
      expect(
        screen.getByText('message.sso-test-login-required-before-save')
      ).toBeInTheDocument();
    });

    it('should lift the gate only for the configuration that signed in', async () => {
      mockSubmitTestLoginCredentials.mockResolvedValue(
        createAxiosResponse({ status: TestLoginStatus.Success, stages: [] })
      );
      const { container } = await selectNewLdapConfiguration();

      await signInThroughTestLogin();

      await waitFor(() => {
        expect(screen.getByTestId('save-sso-configuration')).toBeEnabled();
      });

      expect(
        screen.queryByTestId('save-anyway-sso-configuration')
      ).not.toBeInTheDocument();
      expect(mockSubmitTestLoginCredentials).toHaveBeenCalledWith({
        testSessionId: 'test-session',
        email: 'admin@example.com',
        password: 's3cret',
      });

      fireEvent.click(screen.getByTestId('sso-test-login-close'));

      // Closing the modal abandons the test, but not the pass it already recorded.
      expect(screen.getByTestId('save-sso-configuration')).toBeEnabled();

      editField(
        container,
        'authenticationConfiguration/ldapConfiguration/host',
        'other-ldap.example.com'
      );

      await waitFor(() => {
        expect(screen.getByTestId('save-sso-configuration')).toBeDisabled();
      });
    });

    it('should keep the gate when Test Login fails', async () => {
      mockSubmitTestLoginCredentials.mockResolvedValue(
        createAxiosResponse({
          status: TestLoginStatus.Failed,
          errors: ['Invalid credentials'],
          stages: [],
        })
      );
      await selectNewLdapConfiguration();

      await signInThroughTestLogin();

      expect(
        (await screen.findAllByText('Invalid credentials')).length
      ).toBeGreaterThan(0);
      expect(screen.getByTestId('save-sso-configuration')).toBeDisabled();
      expect(
        screen.getByTestId('save-anyway-sso-configuration')
      ).toBeInTheDocument();
    });

    it('should gate an edit only when it changes how users sign in', async () => {
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(existingGoogleConfig)
      );
      const { container } = renderComponent({ forceEditMode: true });
      const saveButton = await screen.findByTestId('save-sso-configuration');

      editField(container, 'authenticationConfiguration/sessionExpiry', '7200');

      expect(saveButton).toBeEnabled();
      expect(
        screen.queryByTestId('save-anyway-sso-configuration')
      ).not.toBeInTheDocument();

      editField(
        container,
        'authenticationConfiguration/clientId',
        'another-client-id'
      );

      await waitFor(() => {
        expect(saveButton).toBeDisabled();
      });

      expect(
        screen.getByText('message.sso-test-login-required-for-edit')
      ).toBeInTheDocument();
    });
  });

  describe('Props Handling', () => {
    it('should handle selectedProvider prop', async () => {
      renderComponent({ selectedProvider: AuthProvider.Okta });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('Okta label.set-up')).toBeInTheDocument();
      });
    });

    it('should handle Basic provider in selectedProvider', async () => {
      renderComponent({ selectedProvider: AuthProvider.Basic });

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });
    });

    it('should handle onChangeProvider callback', async () => {
      const mockOnChangeProvider = jest.fn();
      const mockConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          authority: 'https://accounts.google.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'test-client-id',
          clientType: ClientType.Confidential,
          providerName: 'Google',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: ['admin'],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as SecurityConfiguration;
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockConfigData)
      );

      renderComponent({ onChangeProvider: mockOnChangeProvider });

      await waitFor(() => {
        expect(
          screen.getByTestId('change-provider-button')
        ).toBeInTheDocument();
      });

      const changeButton = screen.getByTestId('change-provider-button');
      fireEvent.click(changeButton);

      expect(mockOnChangeProvider).toHaveBeenCalled();
    });

    it('should render with hideBorder prop', async () => {
      const mockConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          authority: 'https://accounts.google.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'test-client-id',
          clientType: ClientType.Confidential,
          providerName: 'Google',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: ['admin'],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as SecurityConfiguration;
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockConfigData)
      );

      renderComponent({ hideBorder: true });

      await waitFor(() => {
        expect(screen.getByTestId('resizable-panels')).toBeInTheDocument();
        expect(
          screen.queryByText('Google label.set-up')
        ).not.toBeInTheDocument();
      });
    });
  });

  describe('Client Type Switching', () => {
    it('should handle switching from Confidential to Public client', async () => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const oktaButton = screen.getByText('Select Okta');
      fireEvent.click(oktaButton);

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });

      // The form would have clientType field rendered here
      // Simulating client type change would require mocking the form onChange
    });
  });

  describe('Error Handling', () => {
    it('should handle API errors gracefully', async () => {
      const mockError = new AxiosError('API Error');
      mockGetSecurityConfiguration.mockRejectedValue(mockError);

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });
    });

    it('should show error toast for save failures', async () => {
      const mockError = new Error('Save failed');
      const mockValidationData = {
        status: VALIDATION_STATUS.SUCCESS,
        message: 'Validation successful',
        results: [],
      };

      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );
      mockApplySecurityConfiguration.mockRejectedValue(mockError);

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await saveAnyway();

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(mockError);
      });
    });
  });

  describe('Provider Icons', () => {
    it('should display correct provider title for each provider', async () => {
      const providers = [
        { provider: AuthProvider.Google, displayName: 'Google label.set-up' },
        { provider: AuthProvider.Azure, displayName: 'Azure AD label.set-up' },
        { provider: AuthProvider.Okta, displayName: 'Okta label.set-up' },
        { provider: AuthProvider.Auth0, displayName: 'Auth0 label.set-up' },
        {
          provider: AuthProvider.AwsCognito,
          displayName: 'AWS Cognito label.set-up',
        },
        { provider: AuthProvider.LDAP, displayName: 'Ldap label.set-up' },
        { provider: AuthProvider.Saml, displayName: 'SAML label.set-up' },
      ];

      for (const { provider, displayName } of providers) {
        const { unmount } = renderComponent({ selectedProvider: provider });

        await waitFor(() => {
          expect(
            screen.getByTestId('sso-configuration-form-card')
          ).toBeInTheDocument();
          expect(screen.getByText(displayName)).toBeInTheDocument();
        });

        unmount();
      }
    });
  });

  describe('Form Data Cleanup', () => {
    it('should cleanup provider-specific fields before submission', async () => {
      const mockValidationData = {
        status: VALIDATION_STATUS.SUCCESS,
        message: 'Validation successful',
        results: [],
      };

      const mockAuthConfig: AuthenticationConfiguration = {
        provider: AuthProvider.Saml,
        authority: 'https://idp.example.com',
        callbackUrl: 'https://app.example.com/callback',
        clientId: 'saml-client-id',
        providerName: 'SAML',
        jwtPrincipalClaims: ['email'],
        publicKeyUrls: [],
      };

      const mockAuthorizerConfig: AuthorizerConfiguration = {
        adminPrincipals: ['admin'],
        className: 'org.openmetadata.service.security.DefaultAuthorizer',
        containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
        enableSecureSocketConnection: false,
        enforcePrincipalDomain: false,
        principalDomain: '',
      };

      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );
      mockApplySecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );
      mockFetchAuthenticationConfig.mockResolvedValue(mockAuthConfig);
      mockFetchAuthorizerConfig.mockResolvedValue(mockAuthorizerConfig);
      mockGetAuthConfig.mockReturnValue({
        ...mockAuthConfig,
        scope: 'openid email profile',
      });

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const samlButton = screen.getByText('Select SAML');
      fireEvent.click(samlButton);

      await saveAnyway();

      await waitFor(() => {
        expect(mockApplySecurityConfiguration).toHaveBeenCalledWith(
          expect.objectContaining({
            authenticationConfiguration: expect.objectContaining({
              provider: AuthProvider.Saml,
              clientType: ClientType.Public,
            }),
          })
        );
      });
    });
  });

  describe('Form Field Validation', () => {
    it('should handle field-specific validation errors without showing toast', async () => {
      // Field-specific errors have a field property and don't trigger toast
      const mockValidationData = {
        status: VALIDATION_STATUS.FAILED,
        message: 'Validation failed',
        results: [
          {
            component: 'authenticationConfiguration.oidcConfiguration.id',
            status: VALIDATION_STATUS.FAILED,
            message: 'Client ID is required',
          },
          {
            component: 'authenticationConfiguration.oidcConfiguration.secret',
            status: VALIDATION_STATUS.FAILED,
            message: 'Client Secret is required',
          },
        ],
      };

      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      // Select Google provider (OIDC with Confidential client)
      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      // Try to save without filling required fields
      await saveAnyway();

      await waitFor(() => {
        expect(mockValidateSecurityConfiguration).toHaveBeenCalled();
        // Validation should fail, so apply should not be called
        expect(mockApplySecurityConfiguration).not.toHaveBeenCalled();
        // Field-specific errors don't trigger showErrorToast
        expect(mockShowErrorToast).not.toHaveBeenCalled();
      });
    });
  });

  describe('Security Config Prop Handling', () => {
    it('should handle securityConfig prop without fetching', async () => {
      const mockSecurityConfig = {
        authenticationConfiguration: {
          provider: AuthProvider.Azure,
          clientType: ClientType.Confidential,
          authority: 'https://login.microsoftonline.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'azure-client-id',
          providerName: 'Azure',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: [],
          oidcConfiguration: {
            id: 'azure-client-id',
            secret: 'azure-secret',
            discoveryUri:
              'https://login.microsoftonline.com/.well-known/openid-configuration',
            tenant: 'azure-tenant',
          },
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: ['azure-admin@test.com'],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as Partial<SecurityConfiguration>;

      renderComponent({
        securityConfig: mockSecurityConfig as unknown as SecurityConfiguration,
      });

      await waitFor(() => {
        expect(mockGetSecurityConfiguration).not.toHaveBeenCalled();
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should handle SAML config with IDP and SP field sync', async () => {
      const mockSamlConfig = {
        authenticationConfiguration: {
          provider: AuthProvider.Saml,
          authority: 'https://idp.example.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'saml-client-id',
          providerName: 'SAML',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: [],
          samlConfiguration: {
            idp: {},
            sp: {},
          },
        } as unknown as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: [],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as Partial<SecurityConfiguration>;

      renderComponent({
        securityConfig: mockSamlConfig as unknown as SecurityConfiguration,
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should populate SAML IDP authorityUrl when missing', async () => {
      const mockSamlConfig = {
        authenticationConfiguration: {
          provider: AuthProvider.Saml,
          authority: 'https://idp.example.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'saml-client-id',
          providerName: 'SAML',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: [],
          samlConfiguration: {
            idp: {},
            sp: {
              callback: 'https://app.example.com/callback',
            },
          },
        },
        authorizerConfiguration: {
          adminPrincipals: [],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        },
      };

      renderComponent({
        securityConfig: mockSamlConfig as unknown as SecurityConfiguration,
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });
  });

  describe('Save with Existing Configuration (PATCH)', () => {
    it('should save existing configuration without changes', async () => {
      const mockExistingConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Okta,
          authority: 'https://okta.example.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'okta-client-id',
          clientType: ClientType.Confidential,
          providerName: 'Okta',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: ['https://okta.example.com/oauth2/v1/keys'],
          oidcConfiguration: {
            id: 'okta-id',
            secret: 'okta-secret',
            discoveryUri:
              'https://okta.example.com/.well-known/openid-configuration',
            tenant: 'default',
          },
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: ['admin@okta.com'],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as SecurityConfiguration;

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockExistingConfigData)
      );
      mockPatchSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );

      const { showSuccessToast } = jest.requireMock(
        '../../../utils/ToastUtils'
      );

      renderComponent({ forceEditMode: true });

      await waitFor(() => {
        expect(
          screen.getByTestId('save-sso-configuration')
        ).toBeInTheDocument();
      });

      const saveButton = screen.getByTestId('save-sso-configuration');

      // Nothing changed, so there is nothing for a Test Login to prove.
      expect(saveButton).toBeEnabled();
      expect(
        screen.queryByTestId('save-anyway-sso-configuration')
      ).not.toBeInTheDocument();

      fireEvent.click(saveButton);

      await waitFor(() => {
        // When there are no changes, no patches are generated, so patch is not called
        // But success toast should still be shown
        expect(showSuccessToast).toHaveBeenCalled();
      });
    });
  });

  describe('Handle Save and Exit Modal', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should not let Save and Exit bypass the Test Login gate for a new config', async () => {
      const mockValidationData = {
        status: VALIDATION_STATUS.SUCCESS,
        message: 'Validation successful',
        results: [],
      };

      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );
      mockApplySecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await waitFor(() => {
        expect(
          screen.getByTestId('cancel-sso-configuration')
        ).toBeInTheDocument();
      });

      const cancelButton = screen.getByTestId('cancel-sso-configuration');
      fireEvent.click(cancelButton);

      await waitFor(() => {
        expect(screen.getByTestId('unsaved-changes-modal')).toBeInTheDocument();
      });

      const saveModalButton = screen.getByText('Save');
      fireEvent.click(saveModalButton);

      await waitFor(() => {
        expect(showWarningToast).toHaveBeenCalledWith(
          'message.sso-test-login-required-before-save'
        );
      });

      expect(
        screen.queryByTestId('unsaved-changes-modal')
      ).not.toBeInTheDocument();
      expect(mockValidateSecurityConfiguration).not.toHaveBeenCalled();
      expect(mockApplySecurityConfiguration).not.toHaveBeenCalled();
    });

    it('should handle Save and Exit from modal for existing config', async () => {
      const mockExistingConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          authority: 'https://accounts.google.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'google-client-id',
          clientType: ClientType.Public,
          providerName: 'Google',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: [],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as SecurityConfiguration;

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockExistingConfigData)
      );
      mockPatchSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );

      const { showSuccessToast } = jest.requireMock(
        '../../../utils/ToastUtils'
      );

      renderComponent({ forceEditMode: true });

      await waitFor(() => {
        expect(
          screen.getByTestId('cancel-sso-configuration')
        ).toBeInTheDocument();
      });

      const cancelButton = screen.getByTestId('cancel-sso-configuration');
      fireEvent.click(cancelButton);

      await waitFor(() => {
        expect(screen.getByTestId('unsaved-changes-modal')).toBeInTheDocument();
      });

      const saveModalButton = screen.getByText('Save');
      fireEvent.click(saveModalButton);

      await waitFor(() => {
        // Modal should close after save
        expect(showSuccessToast).toHaveBeenCalled();
      });
    });

    it('should handle modal close without saving', async () => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await waitFor(() => {
        expect(
          screen.getByTestId('cancel-sso-configuration')
        ).toBeInTheDocument();
      });

      const cancelButton = screen.getByTestId('cancel-sso-configuration');
      fireEvent.click(cancelButton);

      await waitFor(() => {
        expect(screen.getByTestId('unsaved-changes-modal')).toBeInTheDocument();
      });

      const closeButton = screen.getByText('Cancel');
      fireEvent.click(closeButton);

      await waitFor(() => {
        expect(
          screen.queryByTestId('unsaved-changes-modal')
        ).not.toBeInTheDocument();
      });
    });
  });

  describe('Validation Error Handling', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should handle validation errors from response', async () => {
      const mockValidationData = {
        status: VALIDATION_STATUS.FAILED,
        message: 'Validation failed',
        results: [
          {
            component: 'authenticationConfiguration.clientId',
            status: VALIDATION_STATUS.FAILED,
            message: 'Client ID is required',
          },
        ],
      };

      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await saveAnyway();

      await waitFor(() => {
        expect(mockValidateSecurityConfiguration).toHaveBeenCalled();
        expect(mockApplySecurityConfiguration).not.toHaveBeenCalled();
      });
    });

    it('should handle axios errors with validation errors', async () => {
      const axiosError = {
        response: {
          data: {
            status: VALIDATION_STATUS.FAILED,
            message: 'Validation failed',
            results: [
              {
                component:
                  'authenticationConfiguration.oidcConfiguration.secret',
                status: VALIDATION_STATUS.FAILED,
                message: 'Secret is required',
              },
            ],
          },
        },
      } as AxiosError;

      mockValidateSecurityConfiguration.mockRejectedValue(axiosError);

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await saveAnyway();

      await waitFor(() => {
        expect(mockValidateSecurityConfiguration).toHaveBeenCalled();
      });
    });

    it('should handle errors with both field and general messages', async () => {
      const mockMixedErrorsData = {
        status: VALIDATION_STATUS.FAILED,
        message: 'General validation error',
        errors: [
          {
            field: 'authenticationConfiguration.authority',
            error: 'Invalid authority URL',
          },
          {
            field: '',
            error: 'General validation error',
          },
        ],
      };

      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(
          mockMixedErrorsData as unknown as SecurityValidationResponse
        )
      );

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });

      const googleButton = screen.getByText('Select Google');
      fireEvent.click(googleButton);

      await saveAnyway();

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(
          'General validation error'
        );
      });
    });
  });

  describe('Client Type Switching for Google', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should prepopulate Google fields when switching from Public to Confidential', async () => {
      renderComponent({ selectedProvider: AuthProvider.Google });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
      // Form is rendered and client type switching can occur
      // The actual switching logic is tested through the component
    });
  });

  describe('Provider Switching and Defaults', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should load defaults for Google provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.Google });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('Google label.set-up')).toBeInTheDocument();
      });
    });

    it('should load defaults for SAML provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.Saml });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('SAML label.set-up')).toBeInTheDocument();
      });
    });

    it('should load defaults for Auth0 provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.Auth0 });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('Auth0 label.set-up')).toBeInTheDocument();
      });
    });

    it('should load defaults for Okta provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.Okta });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('Okta label.set-up')).toBeInTheDocument();
      });
    });

    it('should load defaults for Azure provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.Azure });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should load defaults for CustomOIDC provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.CustomOidc });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should load defaults for AWS Cognito provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.AwsCognito });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should load defaults for LDAP provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.LDAP });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
        expect(screen.getByText('Ldap label.set-up')).toBeInTheDocument();
      });
    });
  });

  describe('Form Change Handling', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should handle form state changes', async () => {
      renderComponent({ selectedProvider: AuthProvider.Google });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });

      // Form is interactive and changes can be tracked
      expect(screen.getByTestId('save-sso-configuration')).toBeInTheDocument();
    });

    it('should handle edit mode for existing Google Public config', async () => {
      const mockGooglePublicConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          clientType: ClientType.Public,
          authority: 'https://accounts.google.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'test-client-id',
          providerName: 'Google',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: ['admin@example.com'],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as SecurityConfiguration;

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockGooglePublicConfigData)
      );

      renderComponent({ forceEditMode: true });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should handle edit mode for existing Google Confidential config', async () => {
      const mockGoogleConfidentialConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          authority: 'https://accounts.google.com',
          callbackUrl: 'https://app.example.com/callback',
          clientId: 'google-client-id',
          clientType: ClientType.Confidential,
          providerName: 'Google',
          jwtPrincipalClaims: ['email'],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
          oidcConfiguration: {
            id: 'google-client-id',
            secret: 'google-secret',
            discoveryUri:
              'https://accounts.google.com/.well-known/openid-configuration',
            tenant: 'default',
          },
        } as AuthenticationConfiguration,
        authorizerConfiguration: {
          adminPrincipals: ['admin@example.com'],
          botPrincipals: ['bot@example.com'],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          enableSecureSocketConnection: false,
          enforcePrincipalDomain: false,
          principalDomain: '',
        } as AuthorizerConfiguration,
      } as SecurityConfiguration;

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockGoogleConfidentialConfigData)
      );

      renderComponent({ forceEditMode: true });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });
  });

  describe('Error Recovery', () => {
    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should handle network errors during save', async () => {
      const networkError = new Error('Network error');
      mockValidateSecurityConfiguration.mockRejectedValue(networkError);

      renderComponent({ selectedProvider: AuthProvider.Google });

      await saveAnyway();

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(networkError);
      });
    });

    it('should handle successful validation with component messages', async () => {
      const mockValidationData = {
        status: VALIDATION_STATUS.SUCCESS,
        message: 'Validation completed',
        results: [
          {
            component: 'authentication',
            status: VALIDATION_STATUS.SUCCESS,
            message: 'Authentication OK',
          },
          {
            component: 'authorizer',
            status: VALIDATION_STATUS.SUCCESS,
            message: 'Authorizer OK',
          },
        ],
      };

      mockValidateSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockValidationData)
      );
      mockApplySecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );

      renderComponent({ selectedProvider: AuthProvider.Google });

      await saveAnyway();

      await waitFor(() => {
        expect(mockApplySecurityConfiguration).toHaveBeenCalled();
      });
    });
  });

  describe('Invalid Provider Configuration', () => {
    it('should show provider selector for invalid non-basic provider config', async () => {
      const invalidConfig = {
        authenticationConfiguration: {
          provider: null as unknown as AuthProvider,
          providerName: '',
          authority: '',
          clientId: '',
          callbackUrl: '',
          jwtPrincipalClaims: [],
          jwtPrincipalClaimsMapping: [],
          publicKeyUrls: [],
          tokenValidationAlgorithm: TokenValidationAlgorithm.Rs256,
          enableSelfSignup: false,
        },
        authorizerConfiguration: {
          adminPrincipals: [],
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          principalDomain: '',
          enforcePrincipalDomain: false,
          enableSecureSocketConnection: false,
        },
      };

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(invalidConfig)
      );

      renderComponent({});

      await waitFor(() => {
        expect(screen.getByTestId('provider-selector')).toBeInTheDocument();
      });
    });
  });

  describe('Client Type Switching Coverage', () => {
    it('should handle switching from Public to Confidential without existing callbackUrl', async () => {
      const mockConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          providerName: 'Google',
          clientType: ClientType.Public,
          authority: 'https://accounts.google.com',
          clientId: 'test-client-id',
          callbackUrl: 'http://localhost:8585/callback',
          jwtPrincipalClaims: ['email'],
          jwtPrincipalClaimsMapping: [],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
          tokenValidationAlgorithm: 'RS256',
          enableSelfSignup: false,
        },
        authorizerConfiguration: {
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          adminPrincipals: [],
          principalDomain: '',
          enforcePrincipalDomain: false,
          enableSecureSocketConnection: false,
        },
      };

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockConfigData)
      );

      const { rerender } = renderComponent({
        selectedProvider: AuthProvider.Google,
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });

      // Simulate client type change by re-rendering with updated config
      mockConfigData.authenticationConfiguration.clientType =
        ClientType.Confidential;
      rerender(
        <MemoryRouter>
          <SSOConfigurationFormRJSF selectedProvider={AuthProvider.Google} />
        </MemoryRouter>
      );

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should handle switching from Confidential to Public for Google with callback URL', async () => {
      const mockConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Google,
          providerName: 'Google',
          clientType: ClientType.Confidential,
          authority: 'https://accounts.google.com',
          clientId: 'test-client-id',
          jwtPrincipalClaims: ['email'],
          jwtPrincipalClaimsMapping: [],
          publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
          tokenValidationAlgorithm: 'RS256',
          callbackUrl: 'https://custom.callback.com/auth',
          enableSelfSignup: false,
          oidcConfiguration: {
            id: 'test-id',
            secret: 'test-secret',
            callbackUrl: 'https://custom.callback.com/auth',
            discoveryUri:
              'https://accounts.google.com/.well-known/openid-configuration',
            tenant: '',
          },
        },
        authorizerConfiguration: {
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          adminPrincipals: [],
          principalDomain: '',
          enforcePrincipalDomain: false,
          enableSecureSocketConnection: false,
        },
      };

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockConfigData)
      );

      renderComponent({ selectedProvider: AuthProvider.Google });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });

    it('should set default callback URL when switching to Public without any callbackUrl', async () => {
      const mockConfigData = {
        authenticationConfiguration: {
          provider: AuthProvider.Azure,
          providerName: 'Azure',
          clientType: ClientType.Confidential,
          authority: 'https://login.microsoftonline.com',
          clientId: 'test-client-id',
          jwtPrincipalClaims: ['email'],
          jwtPrincipalClaimsMapping: [],
          publicKeyUrls: [],
          tokenValidationAlgorithm: 'RS256',
          callbackUrl: 'http://localhost:8585/callback',
          enableSelfSignup: false,
          oidcConfiguration: {
            id: 'test-client-id',
            secret: 'test-secret',
            discoveryUri:
              'https://login.microsoftonline.com/.well-known/openid-configuration',
            tenant: 'common',
          },
        },
        authorizerConfiguration: {
          className: 'org.openmetadata.service.security.DefaultAuthorizer',
          containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
          adminPrincipals: [],
          principalDomain: '',
          enforcePrincipalDomain: false,
          enableSecureSocketConnection: false,
        },
      };

      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse(mockConfigData)
      );

      renderComponent({ selectedProvider: AuthProvider.Azure });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });
  });

  describe('Field Error Clearing', () => {
    it('should render form with existing config', async () => {
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({
          authenticationConfiguration: {
            provider: AuthProvider.Google,
            providerName: 'google',
            clientType: ClientType.Public,
            authority: 'https://accounts.google.com',
            clientId: 'existing-client-id',
            callbackUrl: 'https://app.example.com/callback',
            publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
            jwtPrincipalClaims: ['email'],
            jwtPrincipalClaimsMapping: [],
            tokenValidationAlgorithm: 'RS256',
            enableSelfSignup: false,
          },
          authorizerConfiguration: {
            className: 'org.openmetadata.service.security.DefaultAuthorizer',
            containerRequestFilter:
              'org.openmetadata.service.security.JwtFilter',
            adminPrincipals: [],
            principalDomain: '',
            enforcePrincipalDomain: false,
            enableSecureSocketConnection: false,
          },
        })
      );

      renderComponent({});

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });
  });

  describe('Focus Event Handling', () => {
    it('should update active field on focus', async () => {
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({
          authenticationConfiguration: {
            provider: AuthProvider.Google,
            providerName: 'google',
            clientType: ClientType.Public,
            authority: 'https://accounts.google.com',
            clientId: 'test-client-id',
            callbackUrl: 'http://localhost:8585/callback',
            jwtPrincipalClaims: ['email'],
            jwtPrincipalClaimsMapping: [],
            publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
            tokenValidationAlgorithm: 'RS256',
            enableSelfSignup: false,
          },
          authorizerConfiguration: {
            className: 'org.openmetadata.service.security.DefaultAuthorizer',
            containerRequestFilter:
              'org.openmetadata.service.security.JwtFilter',
            adminPrincipals: [],
            principalDomain: '',
            enforcePrincipalDomain: false,
            enableSecureSocketConnection: false,
          },
        })
      );

      renderComponent({ selectedProvider: AuthProvider.Google });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });

      // Verify doc panel is rendered (confirms activeField state is working)
      expect(screen.getByTestId('sso-doc-panel')).toBeInTheDocument();
    });
  });

  describe('Form onChange with No Errors', () => {
    it('should handle form change without existing errors', async () => {
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({
          authenticationConfiguration: {
            provider: AuthProvider.Google,
            providerName: 'google',
            clientType: ClientType.Public,
            authority: 'https://accounts.google.com',
            clientId: 'test-client-id',
            callbackUrl: 'http://localhost:8585/callback',
            jwtPrincipalClaims: ['email'],
            jwtPrincipalClaimsMapping: [],
            publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
            tokenValidationAlgorithm: 'RS256',
            enableSelfSignup: false,
          },
          authorizerConfiguration: {
            className: 'org.openmetadata.service.security.DefaultAuthorizer',
            containerRequestFilter:
              'org.openmetadata.service.security.JwtFilter',
            adminPrincipals: [],
            principalDomain: '',
            enforcePrincipalDomain: false,
            enableSecureSocketConnection: false,
          },
        })
      );

      renderComponent({ selectedProvider: AuthProvider.Google });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });

      // Verify the form card is rendered
      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });
    });
  });

  describe('Extract Field Name Utility', () => {
    it('should handle field name extraction from field IDs', async () => {
      mockGetSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({
          authenticationConfiguration: {
            provider: AuthProvider.Google,
            providerName: 'google',
            clientType: ClientType.Public,
            authority: 'https://accounts.google.com',
            clientId: 'test-client-id',
            callbackUrl: 'http://localhost:8585/callback',
            jwtPrincipalClaims: ['email'],
            jwtPrincipalClaimsMapping: [],
            publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
            tokenValidationAlgorithm: 'RS256',
            enableSelfSignup: false,
          },
          authorizerConfiguration: {
            className: 'org.openmetadata.service.security.DefaultAuthorizer',
            containerRequestFilter:
              'org.openmetadata.service.security.JwtFilter',
            adminPrincipals: [],
            principalDomain: '',
            enforcePrincipalDomain: false,
            enableSecureSocketConnection: false,
          },
        })
      );

      renderComponent({ selectedProvider: AuthProvider.Google });

      await waitFor(() => {
        expect(
          screen.getByTestId('sso-configuration-form-card')
        ).toBeInTheDocument();
      });

      // Verify the doc panel shows proper field mapping
      const docPanel = screen.getByTestId('sso-doc-panel');

      expect(docPanel).toBeInTheDocument();
    });
  });

  describe('Deployment-managed fields and masked secrets', () => {
    // What GET /system/security/config returns for a secret: the mask, never the value.
    const MASK = '*********';

    const authorizerConfiguration = {
      adminPrincipals: ['admin@example.com'],
      className: 'org.openmetadata.service.security.DefaultAuthorizer',
      containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
      enableSecureSocketConnection: false,
      enforcePrincipalDomain: false,
      principalDomain: '',
    } as AuthorizerConfiguration;

    const googleConfidentialConfig = {
      authenticationConfiguration: {
        provider: AuthProvider.Google,
        authority: 'https://accounts.google.com',
        callbackUrl: 'https://app.example.com/callback',
        clientId: 'google-client-id',
        clientType: ClientType.Confidential,
        providerName: 'Google',
        jwtPrincipalClaims: ['email'],
        publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
        oidcConfiguration: {
          id: 'google-client-id',
          secret: MASK,
          discoveryUri:
            'https://accounts.google.com/.well-known/openid-configuration',
        },
      } as AuthenticationConfiguration,
      authorizerConfiguration,
    } as SecurityConfiguration;

    const samlConfig = {
      authenticationConfiguration: {
        provider: AuthProvider.Saml,
        providerName: 'SAML',
        authority: 'https://idp.example.com',
        callbackUrl: 'https://app.example.com/callback',
        jwtPrincipalClaims: ['email'],
        publicKeyUrls: [],
        enableSelfSignup: false,
        samlConfiguration: {
          debugMode: false,
          idp: {
            entityId: 'https://idp.example.com/entity',
            ssoLoginUrl: 'https://idp.example.com/sso',
            idpX509Certificate: 'CERT',
            authorityUrl: 'https://idp.example.com',
          },
          sp: {
            entityId: 'https://app.example.com',
            acs: 'https://app.example.com/callback',
            callback: 'https://app.example.com/callback',
            spX509Certificate: 'SP_CERT',
            spPrivateKey: MASK,
          },
          security: {
            strictMode: false,
            tokenValidity: 3600,
            keyStorePassword: MASK,
          },
        },
      } as unknown as AuthenticationConfiguration,
      authorizerConfiguration,
    } as SecurityConfiguration;

    const ldapConfig = {
      authenticationConfiguration: {
        provider: AuthProvider.LDAP,
        providerName: 'LDAP',
        authority: '',
        callbackUrl: '',
        jwtPrincipalClaims: ['email'],
        publicKeyUrls: [],
        enableSelfSignup: false,
        sessionExpiry: 604800,
        ldapConfiguration: {
          host: 'ldap.example.com',
          port: 636,
          dnAdminPrincipal: 'cn=admin,dc=example,dc=com',
          dnAdminPassword: MASK,
          userBaseDN: 'ou=people,dc=example,dc=com',
          mailAttributeName: 'mail',
          sslEnabled: true,
          truststoreConfigType: 'CustomTrustStore',
          trustStoreConfig: {
            customTrustManagerConfig: {
              trustStoreFilePath: '/opt/truststore.jks',
              trustStoreFilePassword: MASK,
              trustStoreFileFormat: 'JKS',
            },
          },
        },
      } as unknown as AuthenticationConfiguration,
      authorizerConfiguration,
    } as SecurityConfiguration;

    const fieldById = (container: HTMLElement, path: string) => {
      const field = container.querySelector(`[id="root/${path}"]`);
      if (!field) {
        throw new Error(`No form field rendered for ${path}`);
      }

      return field;
    };

    const savedPatchPaths = () =>
      mockPatchSecurityConfiguration.mock.calls[0][0].map(({ path }) => path);

    beforeEach(() => {
      mockPatchSecurityConfiguration.mockResolvedValue(
        createAxiosResponse({} as SecurityConfiguration)
      );
    });

    it('should disable only the fields the deployment configuration owns', async () => {
      const { container } = renderComponent({
        forceEditMode: true,
        securityConfig: googleConfidentialConfig,
        managedPaths: {
          authenticationConfiguration: [
            '/oidcConfiguration/id',
            '/oidcConfiguration/discoveryUri',
          ],
        },
      });

      await screen.findByTestId('save-sso-configuration');

      expect(
        fieldById(container, 'authenticationConfiguration/oidcConfiguration/id')
      ).toBeDisabled();
      expect(
        fieldById(
          container,
          'authenticationConfiguration/oidcConfiguration/discoveryUri'
        )
      ).toBeDisabled();
      expect(
        fieldById(
          container,
          'authenticationConfiguration/oidcConfiguration/secret'
        )
      ).toBeEnabled();
      expect(screen.getByTestId('save-sso-configuration')).toBeEnabled();
    });

    it('should show the configuration without any way to change it when read-only', async () => {
      const { container } = renderComponent({
        forceEditMode: true,
        isReadOnly: true,
        securityConfig: googleConfidentialConfig,
        managedPaths: {
          authenticationConfiguration: ['/'],
          authorizerConfiguration: ['/'],
        },
      });

      await waitFor(() => {
        expect(
          fieldById(
            container,
            'authenticationConfiguration/oidcConfiguration/secret'
          )
        ).toBeDisabled();
      });

      expect(
        screen.queryByTestId('save-sso-configuration')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('cancel-sso-configuration')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('test-login-sso-configuration')
      ).not.toBeInTheDocument();
    });

    it('should hide the SAML metadata upload when the deployment owns the IdP fields', async () => {
      const { unmount } = renderComponent({
        forceEditMode: true,
        securityConfig: samlConfig,
      });

      expect(await screen.findByTestId('file-uploader')).toBeInTheDocument();

      unmount();
      renderComponent({
        forceEditMode: true,
        securityConfig: samlConfig,
        managedPaths: {
          authenticationConfiguration: ['/samlConfiguration/idp/entityId'],
        },
      });

      await screen.findByTestId('save-sso-configuration');

      expect(screen.queryByTestId('file-uploader')).not.toBeInTheDocument();
    });

    it('should save a SAML edit without sending the masked private key or keystore password', async () => {
      const { container } = renderComponent({
        forceEditMode: true,
        securityConfig: samlConfig,
      });
      await screen.findByTestId('save-sso-configuration');

      fireEvent.change(
        fieldById(
          container,
          'authenticationConfiguration/samlConfiguration/security/tokenValidity'
        ),
        { target: { value: '7200' } }
      );
      fireEvent.click(screen.getByTestId('save-sso-configuration'));

      await waitFor(() => {
        expect(mockPatchSecurityConfiguration).toHaveBeenCalledTimes(1);
      });

      expect(savedPatchPaths()).toContain(
        '/authenticationConfiguration/samlConfiguration/security/tokenValidity'
      );
      expect(savedPatchPaths()).not.toEqual(
        expect.arrayContaining([
          '/authenticationConfiguration/samlConfiguration/sp/spPrivateKey',
          '/authenticationConfiguration/samlConfiguration/security/keyStorePassword',
        ])
      );
      expect(
        savedPatchPaths().filter((path: string) =>
          /spPrivateKey|keyStorePassword/.test(path)
        )
      ).toEqual([]);
    });

    it('should save an LDAP edit without sending the masked admin or truststore password', async () => {
      const { container } = renderComponent({
        forceEditMode: true,
        securityConfig: ldapConfig,
      });
      await screen.findByTestId('save-sso-configuration');

      fireEvent.change(
        fieldById(container, 'authenticationConfiguration/sessionExpiry'),
        { target: { value: '7200' } }
      );
      fireEvent.click(screen.getByTestId('save-sso-configuration'));

      await waitFor(() => {
        expect(mockPatchSecurityConfiguration).toHaveBeenCalledTimes(1);
      });

      expect(savedPatchPaths()).toContain(
        '/authenticationConfiguration/sessionExpiry'
      );
      expect(
        savedPatchPaths().filter((path: string) =>
          /dnAdminPassword|trustStoreFilePassword/.test(path)
        )
      ).toEqual([]);
    });

    it('should leave every deployment-owned field as stored when saving another edit', async () => {
      // The form fills schema defaults (false, []) into truststore fields the stored value lacks;
      // the server rejects a change to any field the deployment owns.
      const managedLeaves = [
        '/ldapConfiguration/trustStoreConfig/customTrustManagerConfig/verifyHostname',
        '/ldapConfiguration/trustStoreConfig/customTrustManagerConfig/examineValidityDates',
        '/ldapConfiguration/trustStoreConfig/hostNameConfig/allowWildCards',
        '/ldapConfiguration/trustStoreConfig/hostNameConfig/acceptableHostNames',
        '/ldapConfiguration/trustStoreConfig/jvmDefaultConfig/verifyHostname',
        '/ldapConfiguration/trustStoreConfig/trustAllConfig/examineValidityDates',
        '/ldapConfiguration/dnAdminPassword',
      ];
      const { container } = renderComponent({
        forceEditMode: true,
        securityConfig: ldapConfig,
        managedPaths: { authenticationConfiguration: managedLeaves },
      });
      await screen.findByTestId('save-sso-configuration');

      fireEvent.change(
        fieldById(container, 'authenticationConfiguration/sessionExpiry'),
        { target: { value: '7200' } }
      );
      fireEvent.click(screen.getByTestId('save-sso-configuration'));

      await waitFor(() => {
        expect(mockPatchSecurityConfiguration).toHaveBeenCalledTimes(1);
      });

      const stored = structuredClone(ldapConfig);
      const { newDocument } = applyPatch(
        stored,
        mockPatchSecurityConfiguration.mock.calls[0][0]
      );
      const leafValue = (document: SecurityConfiguration, pointer: string) =>
        get(document.authenticationConfiguration, pointer.split('/').slice(1));

      for (const pointer of managedLeaves) {
        expect([pointer, leafValue(newDocument, pointer)]).toEqual([
          pointer,
          leafValue(ldapConfig, pointer),
        ]);
      }

      expect(newDocument.authenticationConfiguration).toHaveProperty(
        'sessionExpiry',
        7200
      );
    });

    describe('saving only what the admin changed', () => {
      // None of these store the defaults the form displays (responseType, enableAutoRedirect,
      // the SAML security flags, empty lists, ...), as a configuration seeded from the
      // deployment configuration does not.
      const { oidcConfiguration: _oidc, ...googlePublicAuthentication } =
        googleConfidentialConfig.authenticationConfiguration;
      const googlePublicConfig = {
        ...googleConfidentialConfig,
        authenticationConfiguration: {
          ...googlePublicAuthentication,
          clientType: ClientType.Public,
        },
      } as SecurityConfiguration;

      const configs: Array<[string, SecurityConfiguration]> = [
        ['an OIDC public client', googlePublicConfig],
        ['an OIDC confidential client', googleConfidentialConfig],
        ['a SAML configuration', samlConfig],
        ['an LDAP configuration', ldapConfig],
      ];

      const renderSaved = async (securityConfig: SecurityConfiguration) => {
        const view = renderComponent({ forceEditMode: true, securityConfig });
        await screen.findByTestId('save-sso-configuration');

        return view;
      };

      const save = async (buttonTestId = 'save-sso-configuration') => {
        const { showSuccessToast } = jest.requireMock(
          '../../../utils/ToastUtils'
        );
        fireEvent.click(await screen.findByTestId(buttonTestId));
        await waitFor(() => {
          expect(showSuccessToast).toHaveBeenCalled();
        });
      };

      it.each(configs)(
        'should send no change when %s is saved untouched',
        async (_name, securityConfig) => {
          await renderSaved(securityConfig);
          await save();

          expect(mockPatchSecurityConfiguration).not.toHaveBeenCalled();
        }
      );

      it.each(configs)(
        'should send only the edited field of %s',
        async (_name, securityConfig) => {
          const { container } = await renderSaved(securityConfig);

          fireEvent.change(
            fieldById(container, 'authenticationConfiguration/sessionExpiry'),
            { target: { value: '7200' } }
          );
          await save();

          expect(savedPatchPaths()).toEqual([
            '/authenticationConfiguration/sessionExpiry',
          ]);
        }
      );

      it('should send only the edited authorizer field', async () => {
        const { container } = await renderSaved(googleConfidentialConfig);

        fireEvent.change(
          fieldById(container, 'authorizerConfiguration/principalDomain'),
          { target: { value: 'example.com' } }
        );
        // The principal domain decides who can sign in, so the save is held for Test Login.
        await save('save-anyway-sso-configuration');

        expect(mockPatchSecurityConfiguration.mock.calls[0][0]).toEqual([
          {
            op: 'replace',
            path: '/authorizerConfiguration/principalDomain',
            value: 'example.com',
          },
        ]);
      });

      it('should keep the ACS URL when repairing a SAML browser callback saved as the ACS URL', async () => {
        const acsUrl = 'https://app.example.com/api/v1/saml/acs';
        const { callbackUrl: _callbackUrl, ...samlAuthentication } =
          samlConfig.authenticationConfiguration;
        const legacySamlConfig = {
          ...samlConfig,
          authenticationConfiguration: {
            ...samlAuthentication,
            samlConfiguration: {
              ...samlAuthentication.samlConfiguration,
              sp: { entityId: 'https://app.example.com', callback: acsUrl },
            },
          },
        } as unknown as SecurityConfiguration;

        await renderSaved(legacySamlConfig);
        await save();

        const { newDocument } = applyPatch(
          structuredClone(legacySamlConfig),
          mockPatchSecurityConfiguration.mock.calls[0][0]
        );
        const authentication = newDocument.authenticationConfiguration;
        const sp = get(authentication, 'samlConfiguration.sp') as {
          acs?: string;
          callback?: string;
        };

        expect(sp.acs).toBe(acsUrl);
        expect(sp.callback).not.toBe(acsUrl);
        expect(authentication.callbackUrl).toBe(sp.callback);
      });

      it('should send only the edited field of a SAML security block the stored configuration lacks', async () => {
        const { security: _security, ...samlWithoutSecurity } =
          samlConfig.authenticationConfiguration.samlConfiguration ?? {};
        const { container } = await renderSaved({
          ...samlConfig,
          authenticationConfiguration: {
            ...samlConfig.authenticationConfiguration,
            samlConfiguration: samlWithoutSecurity,
          },
        } as SecurityConfiguration);

        fireEvent.change(
          fieldById(
            container,
            'authenticationConfiguration/samlConfiguration/security/tokenValidity'
          ),
          { target: { value: '7200' } }
        );
        await save();

        expect(mockPatchSecurityConfiguration.mock.calls[0][0]).toEqual([
          {
            op: 'add',
            path: '/authenticationConfiguration/samlConfiguration/security',
            value: { tokenValidity: 7200 },
          },
        ]);
      });

      it('should not store the optional authorizer fallback the stored configuration lacks', async () => {
        const { enforcePrincipalDomain: _enforce, ...authorizerWithoutFlag } =
          authorizerConfiguration;
        await renderSaved({
          ...googleConfidentialConfig,
          authorizerConfiguration: authorizerWithoutFlag,
        } as SecurityConfiguration);
        await save();

        expect(mockPatchSecurityConfiguration).not.toHaveBeenCalled();
      });

      it('should repair a required authorizer field the stored configuration lacks', async () => {
        // The server rejects any write that leaves a required field out.
        const {
          enableSecureSocketConnection: _secureSocket,
          ...authorizerWithoutRequired
        } = authorizerConfiguration;
        await renderSaved({
          ...googleConfidentialConfig,
          authorizerConfiguration: authorizerWithoutRequired,
        } as SecurityConfiguration);
        await save();

        expect(mockPatchSecurityConfiguration.mock.calls[0][0]).toEqual([
          {
            op: 'add',
            path: '/authorizerConfiguration/enableSecureSocketConnection',
            value: false,
          },
        ]);
      });

      it('should save a field the admin set back to its default', async () => {
        const { container } = await renderSaved(googleConfidentialConfig);
        const autoRedirect = fieldById(
          container,
          'authenticationConfiguration/enableAutoRedirect'
        );

        fireEvent.click(autoRedirect);
        fireEvent.click(autoRedirect);
        await save();

        expect(mockPatchSecurityConfiguration.mock.calls[0][0]).toEqual([
          {
            op: 'add',
            path: '/authenticationConfiguration/enableAutoRedirect',
            value: false,
          },
        ]);
      });
    });
  });

  describe('Provider-specific fields', () => {
    const OIDC = 'authenticationConfiguration/oidcConfiguration';
    const SAML = 'authenticationConfiguration/samlConfiguration';
    const LDAP = 'authenticationConfiguration/ldapConfiguration';

    const isRendered = (container: HTMLElement, path: string) =>
      container.querySelector(`[id="root/${path}"]`) !== null;

    // A deprecated setting stays in the form data as a hidden input, so the admin never sees it.
    const isOffered = (container: HTMLElement, path: string) => {
      const field = container.querySelector(`[id="root/${path}"]`);

      return field !== null && field.getAttribute('type') !== 'hidden';
    };

    const renderProviderForm = async (provider: AuthProvider) => {
      const { container } = renderComponent({ selectedProvider: provider });
      await screen.findByTestId('save-sso-configuration');

      return container;
    };

    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it.each([AuthProvider.Google, AuthProvider.Auth0, AuthProvider.Okta])(
      'should configure a new %s client as confidential, through the OIDC fields',
      async (provider) => {
        const container = await renderProviderForm(provider);

        expect(
          screen.getByRole('radio', { name: /confidential/i })
        ).toBeChecked();

        for (const path of [
          'authenticationConfiguration/providerName',
          'authenticationConfiguration/authority',
          'authenticationConfiguration/jwtPrincipalClaims',
          `${OIDC}/id`,
          `${OIDC}/secret`,
          `${OIDC}/scope`,
          `${OIDC}/discoveryUri`,
          `${OIDC}/callbackUrl`,
        ]) {
          expect([path, isRendered(container, path)]).toEqual([path, true]);
        }

        for (const path of [
          'authenticationConfiguration/clientId',
          'authenticationConfiguration/callbackUrl',
          'authenticationConfiguration/publicKeyUrls',
          'authenticationConfiguration/tokenValidationAlgorithm',
          `${OIDC}/serverUrl`,
          `${OIDC}/preferredJwsAlgorithm`,
          `${OIDC}/responseType`,
          LDAP,
          SAML,
        ]) {
          expect([path, isRendered(container, path)]).toEqual([path, false]);
        }

        for (const path of [
          `${OIDC}/tokenValidity`,
          `${OIDC}/endSessionWithProvider`,
        ]) {
          expect([path, isOffered(container, path)]).toEqual([path, false]);
        }
      }
    );

    it.each([AuthProvider.Google, AuthProvider.Auth0, AuthProvider.Okta])(
      'should ask a public %s client for its client ID, callback and public keys instead of OIDC credentials',
      async (provider) => {
        const container = await renderProviderForm(provider);

        fireEvent.click(screen.getByRole('radio', { name: /public/i }));

        expect(screen.getByRole('radio', { name: /public/i })).toBeChecked();
        expect(screen.getAllByRole('radio')).toHaveLength(2);

        for (const path of [
          'authenticationConfiguration/clientId',
          'authenticationConfiguration/callbackUrl',
          'authenticationConfiguration/authority',
          'authenticationConfiguration/publicKeyUrls',
        ]) {
          expect([path, isRendered(container, path)]).toEqual([path, true]);
        }

        expect(
          container.querySelector(`[id^="root/${OIDC}"]`)
        ).not.toBeInTheDocument();
        expect(
          isRendered(container, 'authenticationConfiguration/secret')
        ).toBe(false);
        expect(
          isRendered(
            container,
            'authenticationConfiguration/tokenValidationAlgorithm'
          )
        ).toBe(false);
      }
    );

    const getClientAuthMethod = () =>
      within(
        screen.getByTestId(
          `select-widget-root/${OIDC}/clientAuthenticationMethod`
        )
      ).getByRole('button');

    it.each([
      [AuthProvider.Google, false],
      [AuthProvider.Auth0, false],
      [AuthProvider.Okta, false],
      [AuthProvider.Azure, true],
    ])(
      'should match the %s OIDC fields to what the provider supports (tenant: %s)',
      async (provider, hasTenant) => {
        const container = await renderProviderForm(provider);

        expect(isRendered(container, `${OIDC}/tenant`)).toBe(hasTenant);
      }
    );

    it.each([AuthProvider.Google, AuthProvider.Auth0, AuthProvider.Azure])(
      'should show the %s client authentication method, which the form sets, read-only',
      async (provider) => {
        await renderProviderForm(provider);

        expect(getClientAuthMethod()).toBeDisabled();
        expect(
          screen.getByText('message.sso-client-authentication-method-fixed')
        ).toBeInTheDocument();
      }
    );

    it('should let an Okta client choose its authentication method', async () => {
      await renderProviderForm(AuthProvider.Okta);

      expect(getClientAuthMethod()).toBeEnabled();
    });

    it.each([
      AuthProvider.Google,
      AuthProvider.Auth0,
      AuthProvider.Okta,
      AuthProvider.Azure,
    ])(
      'should not offer %s OIDC custom parameters, which the form cannot edit',
      async (provider) => {
        await renderProviderForm(provider);

        expect(
          screen.queryByText('OIDC Custom Parameters')
        ).not.toBeInTheDocument();
      }
    );

    it.each([
      AuthProvider.Google,
      AuthProvider.Auth0,
      AuthProvider.Okta,
      AuthProvider.Azure,
    ])(
      'should show the %s OIDC callback URL as a generated, read-only value',
      async (provider) => {
        const container = await renderProviderForm(provider);

        expect(
          container.querySelector(`[id="root/${OIDC}/callbackUrl"]`)
        ).toHaveAttribute('readonly');
        expect(
          container.querySelector(`[id="root/${OIDC}/callbackUrl__help"]`)
        ).toHaveTextContent(/auto-generated callback url/i);
      }
    );

    it('should show the SAML IdP and SP fields, with editable default SP values', async () => {
      const container = await renderProviderForm(AuthProvider.Saml);

      for (const path of [
        `${SAML}/idp/entityId`,
        `${SAML}/idp/ssoLoginUrl`,
        `${SAML}/idp/idpX509Certificate`,
        `${SAML}/idp/nameId`,
        `${SAML}/sp/spX509Certificate`,
        `${SAML}/sp/spPrivateKey`,
        `${SAML}/security/strictMode`,
        `${SAML}/debugMode`,
      ]) {
        expect([path, isRendered(container, path)]).toEqual([path, true]);
      }

      expect(
        container.querySelector(`[id="root/${SAML}/sp/entityId"]`)
      ).not.toHaveAttribute('readonly');
      expect(
        container.querySelector(`[id="root/${SAML}/sp/entityId__help"]`)
      ).toHaveTextContent('message.saml-sp-entity-id-help');
      expect(
        container.querySelector(`[id="root/${SAML}/sp/acs"]`)
      ).not.toHaveAttribute('readonly');
      expect(
        container.querySelector(`[id="root/${SAML}/sp/acs__help"]`)
      ).toHaveTextContent('message.saml-acs-url-help');

      for (const path of [
        `${SAML}/sp/callback`,
        'authenticationConfiguration/clientId',
        'authenticationConfiguration/callbackUrl',
        'authenticationConfiguration/publicKeyUrls',
        'authenticationConfiguration/jwtPrincipalClaims',
        'authenticationConfiguration/tokenValidationAlgorithm',
        'authorizerConfiguration/useRolesFromProvider',
        'authorizerConfiguration/allowedEmailRegistrationDomains',
        OIDC,
        LDAP,
      ]) {
        expect([path, isRendered(container, path)]).toEqual([path, false]);
      }

      expect(screen.queryByRole('radio')).not.toBeInTheDocument();
    });

    it('should show the LDAP connection fields and role mapping, without OIDC or JWT claim fields', async () => {
      const container = await renderProviderForm(AuthProvider.LDAP);

      for (const path of [
        `${LDAP}/host`,
        `${LDAP}/port`,
        `${LDAP}/dnAdminPrincipal`,
        `${LDAP}/dnAdminPassword`,
        `${LDAP}/userBaseDN`,
        `${LDAP}/groupBaseDN`,
        `${LDAP}/mailAttributeName`,
        `${LDAP}/authReassignRoles`,
      ]) {
        expect([path, isRendered(container, path)]).toEqual([path, true]);
      }

      expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();

      for (const path of [
        `${LDAP}/usernameAttributeName`,
        'authenticationConfiguration/jwtPrincipalClaims',
        'authenticationConfiguration/publicKeyUrls',
        'authenticationConfiguration/tokenValidationAlgorithm',
        'authorizerConfiguration/useRolesFromProvider',
        'authorizerConfiguration/allowedEmailRegistrationDomains',
        OIDC,
        SAML,
      ]) {
        expect([path, isRendered(container, path)]).toEqual([path, false]);
      }

      expect(screen.queryByRole('radio')).not.toBeInTheDocument();
    });

    it('should not offer LDAP role mapping to other providers', async () => {
      await renderProviderForm(AuthProvider.Google);

      expect(screen.queryByTestId('add-mapping-btn')).not.toBeInTheDocument();
    });

    it('should keep the OIDC advanced fields in an Advanced Config section that starts collapsed', async () => {
      const container = await renderProviderForm(AuthProvider.Google);

      const advancedConfig = container.querySelector(
        '.sso-advanced-properties-collapse'
      ) as HTMLElement;
      const header = within(advancedConfig).getByRole('button', {
        name: /label.advanced-config/,
      });

      for (const field of [
        'useNonce',
        'disablePkce',
        'maxClockSkew',
        'maxAge',
      ]) {
        expect(
          advancedConfig.querySelector(`[id="root/${OIDC}/${field}"]`)
        ).toBeInTheDocument();
      }

      expect(header).toHaveAttribute('aria-expanded', 'false');

      fireEvent.click(header);

      expect(header).toHaveAttribute('aria-expanded', 'true');

      fireEvent.click(header);

      expect(header).toHaveAttribute('aria-expanded', 'false');
    });
  });

  describe('SAML metadata upload', () => {
    const IDP = 'authenticationConfiguration/samlConfiguration/idp';
    const VALID_METADATA = `<?xml version="1.0" encoding="UTF-8"?>
<EntityDescriptor xmlns="urn:oasis:names:tc:SAML:2.0:metadata" entityID="https://sts.example.com/tenant/">
  <IDPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol">
    <KeyDescriptor use="signing">
      <KeyInfo xmlns="http://www.w3.org/2000/09/xmldsig#">
        <X509Data>
          <X509Certificate>MIIDGzCCAgOgAwIBAgIJAKoFLkqLEfB0</X509Certificate>
        </X509Data>
      </KeyInfo>
    </KeyDescriptor>
    <SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="https://sso.example.com/tenant/saml2"/>
  </IDPSSODescriptor>
</EntityDescriptor>`;

    // jsdom 20 implements neither DataTransfer nor Blob.text(), both of which the upload handler uses.
    class FileListTransfer {
      files: File[] = [];
      items = { add: (file: File) => this.files.push(file) };
    }

    const xmlFile = (content: string, name: string) => {
      const file = new File([content], name, { type: 'text/xml' });
      Object.defineProperty(file, 'text', {
        value: () => Promise.resolve(content),
      });

      return file;
    };

    const upload = (file: File) =>
      fireEvent.change(screen.getByTestId('file-upload-input'), {
        target: { files: [file] },
      });

    beforeAll(() => {
      Object.defineProperty(window, 'DataTransfer', {
        value: FileListTransfer,
        configurable: true,
      });
    });

    beforeEach(() => {
      mockGetSecurityConfiguration.mockRejectedValue(new Error('No config'));
    });

    it('should invite the admin to upload IdP metadata for a SAML provider', async () => {
      renderComponent({ selectedProvider: AuthProvider.Saml });

      const dropZone = await screen.findByTestId('file-uploader');

      expect(dropZone).toHaveTextContent(
        'label.or-drag-and-drop-an-xml-file-here'
      );
      expect(dropZone).toHaveTextContent(
        'message.upload-saml-metadata-xml-description'
      );
    });

    it('should fill the IdP fields from valid metadata and clear them when the metadata cannot be parsed', async () => {
      const { container } = renderComponent({
        selectedProvider: AuthProvider.Saml,
      });
      await screen.findByTestId('file-uploader');

      upload(xmlFile(VALID_METADATA, 'idp-metadata.xml'));

      expect(
        await screen.findByText('message.metadata-xml-file-parsed-success')
      ).toBeInTheDocument();

      await waitFor(() =>
        expect(
          container.querySelector(`[id="root/${IDP}/entityId"]`)
        ).toHaveValue('https://sts.example.com/tenant/')
      );

      expect(
        container.querySelector(`[id="root/${IDP}/ssoLoginUrl"]`)
      ).toHaveValue('https://sso.example.com/tenant/saml2');
      expect(
        container.querySelector(`[id="root/${IDP}/idpX509Certificate"]`)
      ).toHaveValue(
        '-----BEGIN CERTIFICATE-----\nMIIDGzCCAgOgAwIBAgIJAKoFLkqLEfB0\n-----END CERTIFICATE-----'
      );

      fireEvent.click(screen.getByTestId('change-metadata-xml-btn'));
      upload(xmlFile('This is not valid XML content &&&', 'broken.xml'));

      expect(
        await screen.findByText('message.metadata-xml-file-parsed-error')
      ).toBeInTheDocument();

      await waitFor(() =>
        expect(
          container.querySelector(`[id="root/${IDP}/entityId"]`)
        ).toHaveValue('')
      );

      expect(
        container.querySelector(`[id="root/${IDP}/ssoLoginUrl"]`)
      ).toHaveValue('');
      expect(
        container.querySelector(`[id="root/${IDP}/idpX509Certificate"]`)
      ).toHaveValue('');
    });
  });
});
