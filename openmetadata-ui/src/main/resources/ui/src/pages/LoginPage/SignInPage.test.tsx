/*
 *  Copyright 2022 Collate.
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
  findByTestId,
  findByText,
  render,
  screen,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';

import { useAuthProvider } from '../../components/Auth/AuthProviders/AuthProvider';
import { CarouselLayout } from '../../components/Layout/CarouselLayout/CarouselLayout';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import SignInPage from './SignInPage';

const mockuseApplicationStore = useApplicationStore as unknown as jest.Mock;
const mockUseAuthProvider = useAuthProvider as unknown as jest.Mock;

jest.mock('../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockImplementation(() => ({
    applicationConfig: {
      customLogoConfig: {
        customLogoUrlPath: 'https://custom-logo.png',
        customMonogramUrlPath: 'https://custom-monogram.png',
      },
    },
    getOidcToken: jest.fn(),
  })),
}));

jest.mock('../../components/Auth/AuthProviders/AuthProvider', () => ({
  useAuthProvider: jest.fn().mockImplementation(() => ({
    onLoginHandler: jest.fn(),
  })),
}));

jest.mock('../../components/Auth/AuthProviders/BasicAuthContext', () => ({
  useBasicAuth: jest.fn().mockImplementation(() => ({
    handleLogin: jest.fn(),
  })),
}));

jest.mock('./LoginCarousel', () =>
  jest.fn().mockReturnValue(<p>LoginCarousel</p>)
);

jest.mock('../../components/common/BrandImage/BrandImage', () => {
  return jest.fn().mockReturnValue(<p>testBrandLogo</p>);
});

jest.mock('../../components/common/DocumentTitle/DocumentTitle', () => {
  return jest.fn().mockReturnValue(<p>DocumentTitle</p>);
});

jest.mock('../../components/Layout/CarouselLayout/CarouselLayout', () => ({
  CarouselLayout: jest.fn().mockImplementation(({ children }) => children),
}));

jest.mock('../../components/common/Loader/Loader', () => {
  return jest.fn().mockReturnValue(<div data-testid="loader">Loading...</div>);
});

describe('Test SignInPage Component', () => {
  afterEach(() => {
    jest.clearAllMocks();
    jest.useRealTimers();
  });

  afterAll(() => {
    jest.resetAllMocks();
  });

  it('Component should render for Basic auth provider', async () => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'basic' },
      onLoginHandler: jest.fn(),
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });
    const { container } = render(<SignInPage />, {
      wrapper: MemoryRouter,
    });
    const signInPage = await findByTestId(container, 'login-form-container');

    expect(signInPage).toBeInTheDocument();
    expect(CarouselLayout).toHaveBeenCalledWith(
      expect.objectContaining({
        pageTitle: 'label.sign-in',
      }),
      {}
    );
  });

  it.each([
    ['google', 'Sign in with google'],
    ['okta', 'Sign in with okta'],
    ['auth0', 'Sign in with auth0'],
    ['azure', 'Sign in with azure'],
    ['custom-oidc', 'Sign in with sso'],
    ['aws-cognito', 'Sign in with aws cognito'],
    ['unknown-provider', 'SSO Provider unknown-provider is not supported'],
  ])('Sign in button should render correctly for %s', async (provider) => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider },
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });
    const { container } = render(<SignInPage />, {
      wrapper: MemoryRouter,
    });
    const isUnknow = provider === 'unknown-provider';
    const signinButton = await findByText(
      container,
      isUnknow
        ? /message.sso-provider-not-supported/i
        : /label.sign-in-with-sso/i
    );

    expect(signinButton).toBeInTheDocument();
  });

  it('SSO providers should auto-redirect when enableAutoRedirect is true', async () => {
    const onLoginHandler = jest.fn();
    mockUseAuthProvider.mockReturnValue({ onLoginHandler });

    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'google', enableAutoRedirect: true },
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });

    const { container } = render(<SignInPage />, {
      wrapper: MemoryRouter,
    });

    const loader = await findByTestId(container, 'loader');

    expect(loader).toBeInTheDocument();

    expect(onLoginHandler).toHaveBeenCalled();
  });

  it('Basic auth provider should show login form', async () => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'basic' },
      onLoginHandler: jest.fn(),
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });
    const { container } = render(<SignInPage />, {
      wrapper: MemoryRouter,
    });

    const emailInput = await findByTestId(container, 'email');

    expect(emailInput).toBeInTheDocument();
  });

  it('Forgot password opens the forgot-password page', async () => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'basic' },
      onLoginHandler: jest.fn(),
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });
    render(
      <MemoryRouter initialEntries={['/signin']}>
        <Routes>
          <Route element={<SignInPage />} path="/signin" />
          <Route
            element={<div>forgot-password-page</div>}
            path="/forgot-password"
          />
        </Routes>
      </MemoryRouter>
    );

    await userEvent.click(await screen.findByTestId('forgot-password'));

    expect(await screen.findByText('forgot-password-page')).toBeInTheDocument();
  });

  it('Custom OIDC provider should show sign-in button by default', async () => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'custom-oidc', providerName: 'Custom OIDC' },
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });
    const { container } = render(<SignInPage />, {
      wrapper: MemoryRouter,
    });

    const signinButton = await findByText(container, /label.sign-in-with-sso/i);

    expect(signinButton).toBeInTheDocument();
  });

  it.each([
    ['provider_refused', 'message.sso-sign-in-provider-refused'],
    ['token_exchange_failed', 'message.sso-sign-in-token-exchange-failed'],
    ['account_not_allowed', 'message.sso-sign-in-account-not-allowed'],
    ['<b>anything else</b>', 'message.sso-sign-in-failed'],
  ])(
    'tells the person why an SSO sign-in failed with %s',
    async (code, messageKey) => {
      mockuseApplicationStore.mockReturnValue({
        isAuthDisabled: false,
        authConfig: { provider: 'google' },
        onLogoutHandler: jest.fn(),
        getOidcToken: jest.fn(),
      });

      render(
        <MemoryRouter
          initialEntries={[`/signin?error=${encodeURIComponent(code)}`]}>
          <SignInPage />
        </MemoryRouter>
      );

      const signInError = await screen.findByTestId('sign-in-error');

      expect(signInError).toHaveTextContent(messageKey);
      expect(signInError).not.toHaveTextContent(code);
    }
  );

  it('shows no sign-in error when the sign-in did not fail', async () => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'google' },
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });

    render(<SignInPage />, { wrapper: MemoryRouter });

    expect(
      await screen.findByText(/label.sign-in-with-sso/i)
    ).toBeInTheDocument();
    expect(screen.queryByTestId('sign-in-error')).not.toBeInTheDocument();
  });

  it('does not redirect to the provider again while it shows why a sign-in failed', async () => {
    const onLoginHandler = jest.fn();
    mockUseAuthProvider.mockReturnValue({ onLoginHandler });
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'google', enableAutoRedirect: true },
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });

    render(
      <MemoryRouter initialEntries={['/signin?error=provider_refused']}>
        <SignInPage />
      </MemoryRouter>
    );

    expect(await screen.findByTestId('sign-in-error')).toBeInTheDocument();
    expect(onLoginHandler).not.toHaveBeenCalled();
  });

  it('Page should render the correct logo image for Basic auth', async () => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'basic' },
      onLoginHandler: jest.fn(),
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
      applicationConfig: {
        customLogoConfig: {
          customLogoUrlPath: 'https://custom-logo.png',
          customMonogramUrlPath: 'https://custom-monogram.png',
        },
      },
    });
    render(<SignInPage />, {
      wrapper: MemoryRouter,
    });

    const brandLogoImage = await screen.findByText('testBrandLogo');

    expect(brandLogoImage).toBeInTheDocument();
  });

  // #41662: the card clips overflow, so a heading forced onto one line was cut
  // off in locales with a longer welcome text, such as Russian.
  it('lets the welcome heading wrap onto more lines', async () => {
    mockuseApplicationStore.mockReturnValue({
      isAuthDisabled: false,
      authConfig: { provider: 'basic' },
      onLoginHandler: jest.fn(),
      onLogoutHandler: jest.fn(),
      getOidcToken: jest.fn(),
    });
    render(<SignInPage />, {
      wrapper: MemoryRouter,
    });

    const heading = await screen.findByRole('heading', { level: 1 });

    expect(heading).toHaveTextContent('label.welcome-to label.brand-name');
    expect(heading).toHaveClass('tw:text-balance');
    expect(heading).not.toHaveClass('tw:whitespace-nowrap');
  });
});
