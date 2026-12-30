/*
 *  Copyright 2023 Collate.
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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { forwardRef, ReactNode, useImperativeHandle } from 'react';
import { useNavigate } from 'react-router-dom';
import { act } from 'react-test-renderer';
import {
  AI_APP_MODE,
  APP_MODE_HINT_STORAGE_KEY,
  APP_MODE_SESSION_KEY,
  DEFAULT_APP_MODE,
} from '../../../constants/appMode.constants';
import { REDIRECT_PATHNAME } from '../../../constants/router.constants';
import {
  AuthProvider as AuthProviderProps,
  ClientType,
} from '../../../generated/configuration/authenticationConfiguration';
import { Document } from '../../../generated/entity/docStore/document';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { useProductTourStore } from '../../../hooks/useProductTourStore';
import axiosClient from '../../../rest/axiosClient';
import { getDocumentByFQN } from '../../../rest/DocStoreAPI';
import { fetchAuthenticationConfig } from '../../../rest/miscAPI';
import { getAppConfiguration } from '../../../rest/settingConfigAPI';
import { getLoggedInUser } from '../../../rest/userAPI';
import {
  decideReauth,
  hasSignedOutSince,
  markReauthAttempt,
  markSignedOut,
  SIGNED_OUT_AT_KEY,
  waitForSiblingToken,
} from '../../../utils/Auth/AuthCoordinator/ReauthGuard';
import { ReauthRequiredError } from '../../../utils/Auth/AuthCoordinator/ReauthRequiredError';
import { RefreshFailedError } from '../../../utils/Auth/AuthCoordinator/RefreshQueue';
import type { RefreshFailedPayload } from '../../../utils/Auth/AuthCoordinator/types';
import { isRefreshableAuthError } from '../../../utils/AuthProvider.util';
import {
  getCachedBootstrapRequest,
  invalidateBootstrapRequest,
} from '../../../utils/BootstrapRequestCache';
import { showErrorToast, showInfoToast } from '../../../utils/ToastUtils';
import { checkIfUpdateRequired } from '../../../utils/UserDataUtils';
import AuthProvider, { useAuthProvider } from './AuthProvider';
import { OidcUser } from './AuthProvider.interface';

const localStorageMock = {
  getItem: jest.fn(),
  setItem: jest.fn(),
  removeItem: jest.fn(),
  clear: jest.fn(),
};

Object.defineProperty(globalThis, 'localStorage', {
  value: localStorageMock,
});

const mockOnLogoutHandler = jest.fn();

jest.mock('../../../hooks/useCustomLocation/useCustomLocation', () => {
  return jest
    .fn()
    .mockImplementation(() => ({ pathname: 'pathname', search: '' }));
});

// Stands in for whichever lazy authenticator the configured provider mounts.
// `mockSupportsSilentReauth` toggles whether it can re-authenticate silently
// (SSO providers) or not (Basic/LDAP).
const mockInvokeSilentReauth = jest.fn();
const mockInvokeLogout = jest.fn().mockResolvedValue(undefined);
let mockSupportsSilentReauth = true;

jest.mock('../AppAuthenticators/LazyAuthenticators', () => {
  const MockAuthenticator = forwardRef(
    ({ children }: { children: ReactNode }, ref) => {
      useImperativeHandle(ref, () => ({
        invokeLogin: jest.fn(),
        invokeLogout: mockInvokeLogout,
        renewIdToken: jest.fn(),
        ...(mockSupportsSilentReauth
          ? { invokeSilentReauth: mockInvokeSilentReauth }
          : {}),
      }));

      return <>{children}</>;
    }
  );

  return {
    LazyAuth0Authenticator: MockAuthenticator,
    LazyBasicAuthAuthenticator: MockAuthenticator,
    LazyGenericAuthenticator: MockAuthenticator,
    LazyMsalAuthenticator: MockAuthenticator,
    LazyOidcAuthenticator: MockAuthenticator,
    LazyOktaAuthenticator: MockAuthenticator,
  };
});

jest.mock('./LazyAuthProviderWrappers', () => {
  const Passthrough = ({ children }: { children: ReactNode }) => (
    <>{children}</>
  );

  return {
    LazyAuth0ProviderWrapper: Passthrough,
    LazyBasicAuthProviderWrapper: Passthrough,
    LazyMsalProviderWrapper: Passthrough,
    LazyOktaAuthProviderWrapper: Passthrough,
  };
});

jest.mock('../../../utils/Auth/AuthCoordinator/ReauthGuard', () => ({
  decideReauth: jest.fn(),
  hasReplacedToken: jest.requireActual(
    '../../../utils/Auth/AuthCoordinator/ReauthGuard'
  ).hasReplacedToken,
  hasSignedOutSince: jest.fn().mockReturnValue(false),
  markReauthAttempt: jest.fn(),
  markSignedOut: jest.fn(),
  SIGNED_OUT_AT_KEY: 'om-signed-out-at',
  waitForSiblingToken: jest.fn(),
}));

jest.mock('react-router-dom', () => ({
  useNavigate: jest.fn().mockReturnValue(jest.fn()),
}));

jest.mock('../../../rest/miscAPI', () => ({
  fetchAuthenticationConfig: jest.fn().mockImplementation(() =>
    Promise.resolve({
      provider: AuthProviderProps.Basic,
    })
  ),
  fetchAuthorizerConfig: jest.fn().mockImplementation(() => Promise.resolve()),
}));

jest.mock('../../../rest/userAPI', () => ({
  getLoggedInUser: jest.fn().mockImplementation(() => Promise.resolve()),
  updateUser: jest.fn().mockImplementation(() => Promise.resolve()),
  getUserPreferences: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ preferences: [] })),
}));

jest.mock('../../../rest/settingConfigAPI', () => ({
  getAppConfiguration: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ defaultAppMode: null })),
}));

jest.mock('../../../rest/DocStoreAPI', () => ({
  getDocumentByFQN: jest.fn().mockRejectedValue(new Error('no persona doc')),
}));

jest.mock('../../../utils/UserDataUtils', () => ({
  ...jest.requireActual('../../../utils/UserDataUtils'),
  checkIfUpdateRequired: jest.fn((user) => Promise.resolve(user)),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showInfoToast: jest.fn(),
}));

// Default returns a shape that keeps pre-existing tests (which don't touch
// this mock) working — they call startTokenExpiryTimer during mount, which
// destructures isExpired/timeoutExpiry from the return value.
const mockGetOidcToken = jest.fn().mockResolvedValue('');
// Default resolves so the normal logout path is unaffected; individual
// tests override with `mockRejectedValueOnce` to exercise the
// `onLogoutHandler` try/finally.
const mockClearOidcToken = jest.fn().mockResolvedValue(undefined);
const mockSetApiOnlyTokenListener = jest.fn();
const mockExtractDetailsFromToken = jest.fn().mockReturnValue({
  exp: 0,
  isExpired: true,
  timeoutExpiry: 0,
});

jest.mock('../../../utils/SwTokenStorageUtils', () => {
  const actual = jest.requireActual('../../../utils/SwTokenStorageUtils');

  return {
    ...actual,
    getOidcToken: (...args: unknown[]) => mockGetOidcToken(...args),
    clearOidcToken: (...args: unknown[]) => mockClearOidcToken(...args),
    setApiOnlyTokenListener: (...args: unknown[]) =>
      mockSetApiOnlyTokenListener(...args),
  };
});

jest.mock('../../../utils/AuthProvider.util', () => {
  const actual = jest.requireActual('../../../utils/AuthProvider.util');

  return {
    ...actual,
    extractDetailsFromToken: (token: string) =>
      mockExtractDetailsFromToken(token),
  };
});

// Spies on the cookie write `handleStoreProtectedRedirectPath` performs, so
// the regression test below can assert it ran without reaching into
// AuthProvider's private closures.
jest.mock('cookie-storage', () => {
  const setItem = jest.fn();
  const getItem = jest.fn();

  return {
    CookieStorage: jest.fn().mockImplementation(() => ({ getItem, setItem })),
    __mockCookieSetItem: setItem,
  };
});

// The mock functions are created *inside* each factory (rather than closed
// over from module scope) so `jest.mock`'s hoisting to the top of the file
// can never observe them before they're initialized. Each factory re-exports
// its fns under a `__mock*` name so test bodies — which run well after the
// module graph has finished loading — can grab the exact same instance the
// component received from `useApplicationStore()` / `authCoordinator`.
jest.mock('../../../hooks/useApplicationStore', () => {
  const setIsAuthenticated = jest.fn();
  const setIsAuthenticating = jest.fn();
  const setApplicationLoading = jest.fn();
  const setAppPreferences = jest.fn();
  const setTimeFormat = jest.fn();
  const useApplicationStoreMock = Object.assign(
    jest.fn().mockImplementation(() => ({
      setCurrentUser: jest.fn(),
      updateNewUser: jest.fn(),
      setIsAuthenticated,
      setIsAuthenticating,
      setAuthConfig: jest.fn(),
      setAuthorizerConfig: jest.fn(),
      setIsSigningUp: jest.fn(),
      authorizerConfig: {},
      jwtPrincipalClaims: [],
      jwtPrincipalClaimsMapping: [],
      setJwtPrincipalClaims: jest.fn(),
      setJwtPrincipalClaimsMapping: jest.fn(),
      isApplicationLoading: false,
      setApplicationLoading,
      initializeAuthState: jest.fn(),
      isAuthenticating: false,
      authConfig: {
        // Literal 'basic' (AuthProvider.Basic) — kept as a literal rather
        // than an import reference inside this factory.
        provider: 'basic',
        providerName: 'Basic',
        clientId: 'test',
        authority: 'test',
        callbackUrl: 'test',
        jwtPrincipalClaims: [],
        publicKeyUrls: [],
        scope: 'openid',
      },
    })),
    // `handledVerifiedUser` reads `useApplicationStore.getState()` directly
    // (outside the hook call) — provide it so any code path that exercises
    // that branch doesn't blow up with "getState is not a function".
    {
      getState: jest.fn().mockReturnValue({
        currentUser: { name: 'test' },
        setAppPreferences,
        setTimeFormat,
      }),
    }
  );

  return {
    useApplicationStore: useApplicationStoreMock,
    __mockSetIsAuthenticated: setIsAuthenticated,
    __mockSetIsAuthenticating: setIsAuthenticating,
    __mockSetApplicationLoading: setApplicationLoading,
    __mockSetAppPreferences: setAppPreferences,
    __mockSetTimeFormat: setTimeFormat,
  };
});

// Stable coordinator mocks (auth-coordinator-refactor Task 12). AuthProvider
// no longer owns 401 detection/refresh itself — it installs the
// AuthCoordinator's response interceptor and mirrors 'refreshed' /
// 'refresh-failed' into React state. Capturing the callbacks passed to
// `on(...)` is how the Bug 2 regression test below drives them directly,
// without needing a real axios round trip.
jest.mock('../../../utils/Auth/AuthCoordinator/AuthCoordinator', () => {
  const disposeInterceptor = jest.fn();
  const offRefreshed = jest.fn();
  const offFailed = jest.fn();
  const install = jest.fn().mockReturnValue(disposeInterceptor);
  const on = jest.fn((event: string) =>
    event === 'refreshed' ? offRefreshed : offFailed
  );
  const registerRenewer = jest.fn();
  const pause = jest.fn();
  const resume = jest.fn();
  const syncFromStoredToken = jest.fn().mockResolvedValue(undefined);

  return {
    authCoordinator: {
      install,
      on,
      registerRenewer,
      pause,
      resume,
      syncFromStoredToken,
    },
    __mockPause: pause,
    __mockResume: resume,
    __mockSyncFromStoredToken: syncFromStoredToken,
    __mockDisposeInterceptor: disposeInterceptor,
    __mockOffRefreshed: offRefreshed,
    __mockOffFailed: offFailed,
    __mockAuthCoordinatorInstall: install,
    __mockAuthCoordinatorOn: on,
    __mockRegisterRenewer: registerRenewer,
  };
});

const {
  __mockSetIsAuthenticated: mockSetIsAuthenticated,
  __mockSetIsAuthenticating: mockSetIsAuthenticating,
  __mockSetApplicationLoading: mockSetApplicationLoading,
  __mockSetAppPreferences: mockSetAppPreferences,
  __mockSetTimeFormat: mockSetTimeFormat,
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
} = jest.requireMock('../../../hooks/useApplicationStore') as any;

const {
  __mockDisposeInterceptor: mockDisposeInterceptor,
  __mockOffRefreshed: mockOffRefreshed,
  __mockOffFailed: mockOffFailed,
  __mockAuthCoordinatorInstall: mockAuthCoordinatorInstall,
  __mockAuthCoordinatorOn: mockAuthCoordinatorOn,
  __mockPause: mockPause,
  __mockResume: mockResume,
  __mockSyncFromStoredToken: mockSyncFromStoredToken,
} = jest.requireMock('../../../utils/Auth/AuthCoordinator/AuthCoordinator');

const {
  __mockCookieSetItem: mockCookieSetItem,
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
} = jest.requireMock('cookie-storage') as any;

const REAUTH_REQUIRED: RefreshFailedPayload = {
  reason: 'needs the identity provider',
  error: new ReauthRequiredError('needs the identity provider'),
  source: 'renewer',
};

const BREAKER_TRIPPED: RefreshFailedPayload = {
  reason: 'Auth refresh loop circuit-breaker tripped',
  source: 'circuit-breaker',
};

describe('Test auth provider', () => {
  it('Logout handler should call the "updateUserDetails" method', async () => {
    const ConsumerComponent = () => {
      const { onLogoutHandler } = useAuthProvider();

      return (
        <button data-testid="logout-button" onClick={onLogoutHandler}>
          Logout
        </button>
      );
    };

    render(
      <AuthProvider childComponentType={ConsumerComponent}>
        <ConsumerComponent />
      </AuthProvider>
    );

    const logoutButton = await screen.findByTestId('logout-button');

    expect(logoutButton).toBeInTheDocument();
  });

  it('Logout handler should remove the refresh token', async () => {
    const ConsumerComponent = () => {
      return (
        <button data-testid="logout-button" onClick={mockOnLogoutHandler}>
          Logout
        </button>
      );
    };

    render(
      <AuthProvider childComponentType={ConsumerComponent}>
        <ConsumerComponent />
      </AuthProvider>
    );

    const logoutButton = await screen.findByTestId('logout-button');

    expect(logoutButton).toBeInTheDocument();

    fireEvent.click(logoutButton);

    expect(mockOnLogoutHandler).toHaveBeenCalled();
  });

  it('onLoginHandler should handle race condition with polling mechanism', () => {
    const ConsumerComponent = () => {
      const { onLoginHandler } = useAuthProvider();

      return (
        <button
          data-testid="login-button"
          onClick={() => {
            expect(typeof onLoginHandler).toBe('function');

            onLoginHandler();
          }}>
          Login
        </button>
      );
    };

    const { getByTestId } = render(
      <AuthProvider childComponentType={ConsumerComponent}>
        <ConsumerComponent />
      </AuthProvider>
    );

    const loginButton = getByTestId('login-button');

    expect(loginButton).toBeInTheDocument();
  });
});

describe('Test AuthCoordinator wiring (auth-coordinator-refactor Task 12)', () => {
  const ConsumerComponent = () => {
    return <div>ConsumerComponent</div>;
  };

  const WrapperComponent = () => {
    return (
      <AuthProvider childComponentType={ConsumerComponent}>
        <ConsumerComponent />
      </AuthProvider>
    );
  };

  beforeEach(() => {
    jest.clearAllMocks();
  });

  const getOnHandler = (event: 'refreshed' | 'refresh-failed') => {
    const call = (
      mockAuthCoordinatorOn.mock.calls as [
        string,
        (payload?: RefreshFailedPayload) => void
      ][]
    ).find(([registeredEvent]) => registeredEvent === event);

    return call?.[1];
  };

  it('installs the AuthCoordinator response interceptor with axiosClient, isRefreshableAuthError, and a redirect-path callback', async () => {
    await act(async () => {
      render(<WrapperComponent />);
    });

    expect(mockAuthCoordinatorInstall).toHaveBeenCalledWith(
      axiosClient,
      isRefreshableAuthError,
      expect.any(Function)
    );
  });

  it('subscribes to both "refreshed" and "refresh-failed" on mount', async () => {
    await act(async () => {
      render(<WrapperComponent />);
    });

    expect(getOnHandler('refreshed')).toBeInstanceOf(Function);
    expect(getOnHandler('refresh-failed')).toBeInstanceOf(Function);
  });

  it('flips isAuthenticated back to true after a successful silent refresh from a 401 (Bug 2 regression)', async () => {
    await act(async () => {
      render(<WrapperComponent />);
    });

    const onRefreshed = getOnHandler('refreshed');

    expect(onRefreshed).toBeDefined();

    act(() => {
      onRefreshed?.();
    });

    // The router previously kept bouncing an authenticated session to
    // /signin because a successful silent refresh updated storage but never
    // flipped `isAuthenticated` back to true — this is the direct fix.
    expect(mockSetIsAuthenticated).toHaveBeenCalledWith(true);
  });

  it('resets the session when the coordinator reports a refresh-failed event', async () => {
    await act(async () => {
      render(<WrapperComponent />);
    });

    const onFailed = getOnHandler('refresh-failed');

    expect(onFailed).toBeDefined();

    await act(async () => {
      onFailed?.(BREAKER_TRIPPED);
    });

    // resetUserDetails(true) sets isAuthenticated false synchronously before
    // driving the (fire-and-forget) logout cascade.
    await waitFor(() =>
      expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
    );
  });

  // Renders the provider and hands back its onLogoutHandler. Declared at
  // this scope (rather than further down) so the 'while a sibling tab
  // re-authenticates' tests, which interleave a logout with a refresh
  // failure, can reach it without tripping @typescript-eslint/no-use-before-define.
  const renderForLogout = async () => {
    let logout: (() => void) | undefined;
    const LogoutConsumer = () => {
      logout = useAuthProvider().onLogoutHandler;

      return null;
    };

    await act(async () => {
      render(
        <AuthProvider childComponentType={LogoutConsumer}>
          <LogoutConsumer />
        </AuthProvider>
      );
    });

    return () => logout?.();
  };

  it('closes an open product tour on sign-out, so it does not reopen at the next sign-in', async () => {
    useProductTourStore.getState().open();
    const logout = await renderForLogout();

    await act(async () => {
      logout();
    });

    await waitFor(() =>
      expect(useProductTourStore.getState().isOpen).toBe(false)
    );
  });

  describe('cached settings and profiles from the previous user', () => {
    const PROFILE_KEY = 'users:name:admin:profile';

    // Caches a profile in memory and sessionStorage as the signed-in user would,
    // and returns a reader for the next user in this tab.
    const cachePreviousUserRead = async () => {
      await getCachedBootstrapRequest(PROFILE_KEY, () =>
        Promise.resolve('previous-user')
      );
      const nextUserFetcher = jest.fn(() => Promise.resolve('next-user'));

      return () => getCachedBootstrapRequest(PROFILE_KEY, nextUserFetcher);
    };

    beforeEach(() => {
      invalidateBootstrapRequest();
    });

    it('are not served to the next user after sign-out', async () => {
      const readAsNextUser = await cachePreviousUserRead();
      const logout = await renderForLogout();

      await act(async () => {
        logout();
      });

      await waitFor(() =>
        expect(
          Object.keys(window.sessionStorage).some((key) =>
            key.startsWith('openmetadata.bootstrapRequestCache:')
          )
        ).toBe(false)
      );

      await expect(readAsNextUser()).resolves.toBe('next-user');
    });

    it('are not served to the next user after the session expires', async () => {
      await act(async () => {
        render(<WrapperComponent />);
      });
      const readAsNextUser = await cachePreviousUserRead();

      await act(async () => {
        getOnHandler('refresh-failed')?.(BREAKER_TRIPPED);
      });

      await expect(readAsNextUser()).resolves.toBe('next-user');
    });
  });

  describe('refresh failure → one silent re-authentication, then sign-out', () => {
    let onFailed: ((payload?: RefreshFailedPayload) => void) | undefined;

    // Mounts with no stored token (so the mount itself stays quiet), then
    // stores one; mount-time calls are cleared so assertions only see the
    // reaction to the failure.
    const mountWithStoredToken = async () => {
      await act(async () => {
        render(<WrapperComponent />);
      });
      onFailed = getOnHandler('refresh-failed');
      jest.clearAllMocks();
      mockGetOidcToken.mockResolvedValue('stored-token');
    };

    const reportFailure = async (payload: RefreshFailedPayload) => {
      await act(async () => {
        onFailed?.(payload);
      });
    };

    beforeEach(() => {
      mockSupportsSilentReauth = true;
      mockInvokeSilentReauth.mockResolvedValue(undefined);
      (decideReauth as jest.Mock).mockReturnValue('reauth');
      (markReauthAttempt as jest.Mock).mockReturnValue(true);
    });

    afterEach(() => {
      mockGetOidcToken.mockResolvedValue('');
    });

    it('redirects to the identity provider once instead of signing the user out', async () => {
      await mountWithStoredToken();

      await reportFailure(REAUTH_REQUIRED);

      await waitFor(() => expect(mockInvokeSilentReauth).toHaveBeenCalled());

      expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
      expect(showInfoToast).not.toHaveBeenCalled();
      expect(markReauthAttempt).toHaveBeenCalled();
      // A proactive-renewal timer firing mid-redirect must not start a
      // second attempt, and the loader stays up until the page leaves.
      expect(mockPause).toHaveBeenCalled();
      expect(mockSetApplicationLoading).toHaveBeenCalledWith(true);
    });

    it('acts on the first failure only while the redirect is under way', async () => {
      await mountWithStoredToken();

      await reportFailure(REAUTH_REQUIRED);
      await reportFailure(REAUTH_REQUIRED);

      await waitFor(() =>
        expect(mockInvokeSilentReauth).toHaveBeenCalledTimes(1)
      );

      expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
    });

    it('signs out when this tab already re-authenticated within the cooldown', async () => {
      (decideReauth as jest.Mock).mockReturnValue('logout');
      await mountWithStoredToken();

      await reportFailure(REAUTH_REQUIRED);

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
      expect(showInfoToast).toHaveBeenCalled();
      expect(mockSetIsAuthenticating).toHaveBeenCalledWith(false);
    });

    it('never redirects when the circuit-breaker tripped', async () => {
      await mountWithStoredToken();

      await reportFailure(BREAKER_TRIPPED);

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
      expect(showInfoToast).toHaveBeenCalled();
    });

    it('never redirects for a renewer failure a redirect cannot fix', async () => {
      await mountWithStoredToken();

      await reportFailure({
        reason: 'Network Error',
        error: new Error('Network Error'),
        source: 'renewer',
      });

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
    });

    it('signs out the old way when the provider cannot re-authenticate silently (Basic, LDAP)', async () => {
      mockSupportsSilentReauth = false;
      await mountWithStoredToken();

      await reportFailure(REAUTH_REQUIRED);

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
      expect(showInfoToast).toHaveBeenCalled();
      expect(decideReauth).not.toHaveBeenCalled();
    });

    it('signs out without the session-expired toast when no token is stored', async () => {
      await mountWithStoredToken();
      mockGetOidcToken.mockResolvedValue('');

      await reportFailure(REAUTH_REQUIRED);

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
      expect(showInfoToast).not.toHaveBeenCalled();
      expect(mockSetIsAuthenticating).toHaveBeenCalledWith(false);
    });

    it('signs out instead of redirecting when the attempt cannot be recorded', async () => {
      (markReauthAttempt as jest.Mock).mockReturnValue(false);
      await mountWithStoredToken();

      await reportFailure(REAUTH_REQUIRED);

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
    });

    it('signs out when the redirect cannot even start', async () => {
      mockInvokeSilentReauth.mockRejectedValue(
        new Error('metadata unreachable')
      );
      await mountWithStoredToken();

      await reportFailure(REAUTH_REQUIRED);

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(showInfoToast).toHaveBeenCalled();
    });

    describe('while a sibling tab re-authenticates', () => {
      const originalLocation = window.location;
      const reload = jest.fn();

      beforeEach(() => {
        (decideReauth as jest.Mock).mockReturnValue('wait-for-sibling');
        Object.defineProperty(window, 'location', {
          configurable: true,
          value: { ...originalLocation, reload },
        });
      });

      afterEach(() => {
        Object.defineProperty(window, 'location', {
          configurable: true,
          value: originalLocation,
        });
      });

      it('reloads at once when the sibling already replaced the token this tab saw fail', async () => {
        // A throttled tab handles its failure after the sibling's
        // re-authentication stored a fresh token. Waiting for an even newer
        // one would time out and sign that fresh session out for every tab.
        await mountWithStoredToken();

        await reportFailure({
          ...REAUTH_REQUIRED,
          staleToken: 'rejected-token',
        });

        await waitFor(() => expect(reload).toHaveBeenCalled());

        expect(waitForSiblingToken).not.toHaveBeenCalled();
        expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
        expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
      });

      it('reloads once the sibling has stored a fresh token', async () => {
        (waitForSiblingToken as jest.Mock).mockResolvedValue(true);
        await mountWithStoredToken();

        await reportFailure(REAUTH_REQUIRED);

        await waitFor(() => expect(reload).toHaveBeenCalled());

        expect(waitForSiblingToken).toHaveBeenCalledWith('stored-token');
        expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
        expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
      });

      it('also waits instead of signing out when this tab was only a follower', async () => {
        (waitForSiblingToken as jest.Mock).mockResolvedValue(true);
        await mountWithStoredToken();

        await reportFailure({ reason: 'leader failed', source: 'follower' });

        await waitFor(() => expect(reload).toHaveBeenCalled());

        expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
      });

      it('signs out when the sibling attempt fails', async () => {
        (waitForSiblingToken as jest.Mock).mockResolvedValue(false);
        await mountWithStoredToken();

        await reportFailure(REAUTH_REQUIRED);

        await waitFor(() =>
          expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
        );

        expect(reload).not.toHaveBeenCalled();
      });

      it('does NOT reload over an in-flight logout when the sibling succeeds', async () => {
        // The headline manifestation: a Sign-out click during the
        // seconds-to-minutes `waitForSiblingToken` poll must not be undone
        // by the reload that fires once the sibling stores a fresh token.
        // Before the fix `waitForSiblingReauth` reloaded without re-reading
        // `isSigningOutRef`, aborting the in-flight `/logout` and re-
        // establishing the session from the sibling's token.
        let resolveSibling!: (v: boolean) => void;
        (waitForSiblingToken as jest.Mock).mockReturnValueOnce(
          new Promise<boolean>((resolve) => {
            resolveSibling = resolve;
          })
        );
        mockInvokeLogout.mockReturnValueOnce(new Promise(() => undefined));
        mockGetOidcToken.mockResolvedValue('stored-token');
        const logout = await renderForLogout();
        const onFailed = getOnHandler('refresh-failed');
        await act(async () => {
          onFailed?.(REAUTH_REQUIRED); // parks at waitForSiblingToken
          await Promise.resolve();
          await Promise.resolve();
        });
        // User clicks Sign out while the poll is running.
        await act(async () => {
          logout();
        });
        // Sibling completes silent reauth and stores a fresh token.
        await act(async () => {
          resolveSibling(true);
        });

        expect(reload).not.toHaveBeenCalled();
        expect(mockInvokeLogout).toHaveBeenCalled();
      });

      it('signs out instead of reloading when a sign-out finished during the wait', async () => {
        // The logout (here or in another tab) completed while this tab
        // waited, so the sibling's fresh token belongs to an ended session.
        (waitForSiblingToken as jest.Mock).mockResolvedValue(true);
        (hasSignedOutSince as jest.Mock).mockReturnValueOnce(true);
        await mountWithStoredToken();

        await reportFailure(REAUTH_REQUIRED);

        await waitFor(() =>
          expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
        );

        expect(reload).not.toHaveBeenCalled();
      });

      it('handles the next refresh failure after standing down for a logout', async () => {
        // The recovery that stood down for the logout returned without
        // navigating, and logout lands on /signin without a reload. If the
        // in-progress flag survived, every later refresh failure in this tab
        // would be dropped at the coalescing guard.
        let resolveSibling!: (v: boolean) => void;
        (waitForSiblingToken as jest.Mock)
          .mockReturnValueOnce(
            new Promise<boolean>((resolve) => {
              resolveSibling = resolve;
            })
          )
          .mockResolvedValueOnce(false);
        let finishLogout!: () => void;
        mockInvokeLogout.mockReturnValueOnce(
          new Promise<void>((resolve) => {
            finishLogout = resolve;
          })
        );
        mockGetOidcToken.mockResolvedValue('stored-token');
        const logout = await renderForLogout();
        const onFailed = getOnHandler('refresh-failed');
        await act(async () => {
          onFailed?.(REAUTH_REQUIRED); // parks at waitForSiblingToken
          await Promise.resolve();
          await Promise.resolve();
        });
        await act(async () => {
          logout();
        });
        await act(async () => {
          resolveSibling(true);
        });
        await act(async () => {
          finishLogout();
        });
        await waitFor(() =>
          expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
        );

        expect(reload).not.toHaveBeenCalled();
        expect(waitForSiblingToken).toHaveBeenCalledTimes(1);

        await act(async () => {
          onFailed?.(REAUTH_REQUIRED);
        });

        await waitFor(() =>
          expect(waitForSiblingToken).toHaveBeenCalledTimes(2)
        );
      });
    });
  });

  it('never re-authenticates a user who is signing out', async () => {
    // The server has already revoked the session while the SSO logout is
    // still running, so an in-flight request fails its refresh here.
    mockSupportsSilentReauth = true;
    (decideReauth as jest.Mock).mockReturnValue('reauth');
    (markReauthAttempt as jest.Mock).mockReturnValue(true);
    mockGetOidcToken.mockResolvedValue('stored-token');
    mockInvokeLogout.mockReturnValueOnce(new Promise(() => undefined));
    const logout = await renderForLogout();
    const onFailed = getOnHandler('refresh-failed');
    await act(async () => {
      logout();
    });
    await act(async () => {
      onFailed?.(REAUTH_REQUIRED);
    });

    expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
    expect(decideReauth).not.toHaveBeenCalled();

    mockGetOidcToken.mockResolvedValue('');
  });

  it('does NOT re-authenticate when a logout starts while a refresh failure is already being handled', async () => {
    // Reverse ordering of the test above: here a refresh failure is ALREADY
    // being handled (parked at the `await getOidcToken()`) when the user
    // clicks Sign out. The entry guard saw the flag clear; only a re-check
    // after the await can honour the logout that started while the handler
    // was suspended. Before the fix the handler resumed straight into
    // `invokeSilentReauth`, silently re-authenticating over the in-flight
    // `/logout`.
    mockSupportsSilentReauth = true;
    (decideReauth as jest.Mock).mockReturnValue('reauth');
    (markReauthAttempt as jest.Mock).mockReturnValue(true);
    mockInvokeLogout.mockReturnValueOnce(new Promise(() => undefined));
    const logout = await renderForLogout();
    const onFailed = getOnHandler('refresh-failed');
    let resolveStoredToken!: (v: string) => void;
    mockGetOidcToken.mockReturnValueOnce(
      new Promise<string>((resolve) => {
        resolveStoredToken = resolve;
      })
    );
    await act(async () => {
      onFailed?.(REAUTH_REQUIRED); // handleRefreshFailed parks at await getOidcToken()
      await Promise.resolve();
      await Promise.resolve();
    });
    await act(async () => {
      logout(); // user clicks Sign out while the handler is parked
    });
    await act(async () => {
      resolveStoredToken('stored-token'); // handler resumes; must re-check the flag
    });

    expect(mockInvokeSilentReauth).not.toHaveBeenCalled();
    expect(decideReauth).not.toHaveBeenCalled();

    mockGetOidcToken.mockResolvedValue('');
  });

  describe('signing out in one tab signs out every tab', () => {
    const { useApplicationStore: applicationStore } = jest.requireMock(
      '../../../hooks/useApplicationStore'
    ) as { useApplicationStore: { getState: jest.Mock } };

    const signOutInAnotherTab = () =>
      act(async () => {
        window.dispatchEvent(
          new StorageEvent('storage', {
            key: SIGNED_OUT_AT_KEY,
            newValue: String(Date.now()),
          })
        );
      });

    afterEach(() => {
      applicationStore.getState.mockReturnValue({
        setAppPreferences: mockSetAppPreferences,
        setTimeFormat: mockSetTimeFormat,
        currentUser: { name: 'test' },
      });
    });

    it('records the sign-out for other tabs before ending the identity provider session', async () => {
      const logout = await renderForLogout();

      await act(async () => {
        logout();
      });

      expect(markSignedOut).toHaveBeenCalledTimes(1);
      expect(
        (markSignedOut as jest.Mock).mock.invocationCallOrder[0]
      ).toBeLessThan(mockInvokeLogout.mock.invocationCallOrder[0]);
    });

    it('signs this tab out locally when another tab signs out', async () => {
      applicationStore.getState.mockReturnValue({
        setAppPreferences: mockSetAppPreferences,
        setTimeFormat: mockSetTimeFormat,
        currentUser: { name: 'test' },
        isAuthenticated: true,
      });
      await renderForLogout();
      mockSetIsAuthenticated.mockClear();
      mockClearOidcToken.mockClear();

      await signOutInAnotherTab();

      await waitFor(() =>
        expect(mockSetIsAuthenticated).toHaveBeenCalledWith(false)
      );

      expect(mockClearOidcToken).toHaveBeenCalled();
      // The other tab already ended the provider session and recorded it.
      expect(mockInvokeLogout).not.toHaveBeenCalled();
      expect(markSignedOut).not.toHaveBeenCalled();
    });

    it('ignores another tab signing out when this tab is not signed in', async () => {
      applicationStore.getState.mockReturnValue({
        setAppPreferences: mockSetAppPreferences,
        setTimeFormat: mockSetTimeFormat,
        currentUser: {},
        isAuthenticated: false,
      });
      await renderForLogout();
      mockSetIsAuthenticated.mockClear();

      await signOutInAnotherTab();

      expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
    });
  });

  it('clears isSigningOutRef even when a logout cleanup step throws (try/finally)', async () => {
    // Defense in depth for the same flag: if a step inside `onLogoutHandler`
    // throws partway through, the `finally` must still clear
    // `isSigningOutRef` — otherwise a later refresh failure would be blocked
    // forever at the entry guard. Observed here by driving a refresh failure
    // AFTER a throwing logout and asserting `decideReauth` runs (it is only
    // reached once the entry guard passes, i.e. once the flag is clear).
    mockSupportsSilentReauth = true;
    (decideReauth as jest.Mock).mockReturnValue('reauth');
    (markReauthAttempt as jest.Mock).mockReturnValue(true);
    mockInvokeSilentReauth.mockResolvedValue(undefined);
    mockClearOidcToken.mockRejectedValueOnce(new Error('storage gone'));

    let logoutHandler: (() => Promise<void>) | undefined;
    const ThrowingLogoutConsumer = () => {
      // The context types `onLogoutHandler` as `() => void`, but the
      // implementation is async — cast to the runtime shape so the `.catch`
      // below can swallow the rejection from the throwing cleanup step.
      logoutHandler = useAuthProvider().onLogoutHandler as () => Promise<void>;

      return null;
    };

    await act(async () => {
      render(
        <AuthProvider childComponentType={ThrowingLogoutConsumer}>
          <ThrowingLogoutConsumer />
        </AuthProvider>
      );
    });

    // Run the logout and swallow the rejection from the throwing cleanup
    // step so it does not surface as an unhandled promise rejection.
    await act(async () => {
      await logoutHandler?.().catch(() => undefined);
    });

    // A subsequent refresh failure must NOT be blocked at the entry guard.
    mockGetOidcToken.mockResolvedValue('stored-token');
    const onFailed = getOnHandler('refresh-failed');
    await act(async () => {
      onFailed?.(REAUTH_REQUIRED);
    });

    expect(decideReauth).toHaveBeenCalled();

    mockGetOidcToken.mockResolvedValue('');
  });

  it('pauses the coordinator before logging out so an armed timer cannot redirect', async () => {
    const logout = await renderForLogout();
    await act(async () => {
      logout();
    });

    expect(mockPause).toHaveBeenCalled();
    // Refreshes stay held off for the whole logout, then are allowed again
    // for the next sign-in.
    expect(mockResume).toHaveBeenCalledTimes(1);
    expect(mockPause.mock.invocationCallOrder[0]).toBeLessThan(
      mockResume.mock.invocationCallOrder[0]
    );
  });

  it('signs out with a toast when a stored bot or personal access token is rejected', async () => {
    await renderForLogout();
    const onRejected = mockSetApiOnlyTokenListener.mock.calls.at(-1)?.[0];
    await act(async () => {
      onRejected?.();
    });

    expect(showErrorToast).toHaveBeenCalledWith(
      'server.api-only-token-ui-access-denied'
    );
    expect(mockPause).toHaveBeenCalled();
    expect(markSignedOut).toHaveBeenCalled();
  });

  it('arms the proactive renewal timer after a successful login', async () => {
    let login: ((user: OidcUser) => Promise<void>) | undefined;
    const LoginConsumer = () => {
      login = useAuthProvider().handleSuccessfulLogin;

      return null;
    };

    await act(async () => {
      render(
        <AuthProvider childComponentType={LoginConsumer}>
          <LoginConsumer />
        </AuthProvider>
      );
    });
    await act(async () => {
      await login?.({
        id_token: 'fresh-token',
        scope: '',
        profile: {
          email: 'user@example.com',
          name: 'user',
          picture: '',
          sub: 'user',
        },
      });
    });

    expect(mockSyncFromStoredToken).toHaveBeenCalled();
  });

  it('keeps the query string when storing the page to return to', async () => {
    const useCustomLocationMock = jest.requireMock(
      '../../../hooks/useCustomLocation/useCustomLocation'
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
    ) as any;
    useCustomLocationMock.mockImplementation(() => ({
      pathname: '/explore/tables',
      search: '?page=2&search=orders',
    }));

    await act(async () => {
      render(<WrapperComponent />);
    });

    const onRefreshStart = mockAuthCoordinatorInstall.mock.calls[0][2];
    act(() => {
      onRefreshStart?.();
    });

    expect(mockCookieSetItem).toHaveBeenCalledWith(
      REDIRECT_PATHNAME,
      '/explore/tables?page=2&search=orders',
      expect.anything()
    );

    useCustomLocationMock.mockImplementation(() => ({
      pathname: 'pathname',
      search: '',
    }));
  });

  it('stores the protected redirect path when the coordinator starts a refresh cycle (regression: dropped handleStoreProtectedRedirectPath)', async () => {
    await act(async () => {
      render(<WrapperComponent />);
    });

    const onRefreshStart = mockAuthCoordinatorInstall.mock.calls[0][2];

    expect(onRefreshStart).toBeInstanceOf(Function);

    act(() => {
      onRefreshStart?.();
    });

    // A 401 that kicks off a refresh must stash the current URL so a later
    // forced logout (refresh-failed) can send the user back to it after
    // re-login, instead of the default landing page.
    expect(mockCookieSetItem).toHaveBeenCalledWith(
      REDIRECT_PATHNAME,
      'pathname',
      expect.anything()
    );
  });

  it('stores the CURRENT pathname when the refresh cycle starts AFTER a client-side navigation (regression: stale handleStoreProtectedRedirectPath closure)', async () => {
    const useCustomLocationMock = jest.requireMock(
      '../../../hooks/useCustomLocation/useCustomLocation'
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
    ) as any;

    useCustomLocationMock.mockImplementation(() => ({
      pathname: '/initial-path',
      search: '',
    }));

    const { rerender } = render(<WrapperComponent />);

    await act(async () => {
      await Promise.resolve();
    });

    // Simulate a client-side (React Router) navigation completing after
    // mount — the pathname the coordinator's captured callback should read
    // from now on is this one, not the one at first render.
    useCustomLocationMock.mockImplementation(() => ({
      pathname: '/new-protected-path',
      search: '',
    }));

    await act(async () => {
      rerender(<WrapperComponent />);
    });

    const onRefreshStart = mockAuthCoordinatorInstall.mock.calls[0][2];

    expect(onRefreshStart).toBeInstanceOf(Function);

    act(() => {
      onRefreshStart?.();
    });

    // `authCoordinator.install` is only ever invoked once (mount effect has
    // `[]` deps), so the callback identity is fixed at mount — but it must
    // still resolve the pathname current AT CALL TIME, not the one closed
    // over when the coordinator first captured the callback.
    expect(mockCookieSetItem).toHaveBeenCalledWith(
      REDIRECT_PATHNAME,
      '/new-protected-path',
      expect.anything()
    );
  });

  it('stores the deep link an unauthenticated user opened even after the router has moved to /signin', async () => {
    const useCustomLocationMock = jest.requireMock<jest.Mock>(
      '../../../hooks/useCustomLocation/useCustomLocation'
    );
    useCustomLocationMock.mockImplementation(() => ({
      pathname: '/table/sample.ecommerce.shopify.orders',
      search: '?tab=schema',
    }));
    let resolveToken: ((token: string) => void) | undefined;
    mockGetOidcToken.mockImplementation(
      () =>
        new Promise<string>((resolve) => {
          resolveToken = resolve;
        })
    );

    try {
      const { rerender } = render(<WrapperComponent />);

      await act(async () => {
        await Promise.resolve();
      });

      useCustomLocationMock.mockImplementation(() => ({
        pathname: '/signin',
        search: '',
      }));

      await act(async () => {
        rerender(<WrapperComponent />);
      });

      await act(async () => {
        resolveToken?.('');
      });

      expect(mockCookieSetItem).toHaveBeenCalledWith(
        REDIRECT_PATHNAME,
        '/table/sample.ecommerce.shopify.orders?tab=schema',
        expect.anything()
      );
    } finally {
      useCustomLocationMock.mockImplementation(() => ({
        pathname: 'pathname',
        search: '',
      }));
      mockGetOidcToken.mockResolvedValue('');
    }
  });

  it('disposes the interceptor and event subscriptions on unmount', async () => {
    let unmount: () => void = () => undefined;

    await act(async () => {
      const result = render(<WrapperComponent />);
      unmount = result.unmount;
    });

    act(() => {
      unmount();
    });

    expect(mockDisposeInterceptor).toHaveBeenCalled();
    expect(mockOffRefreshed).toHaveBeenCalled();
    expect(mockOffFailed).toHaveBeenCalled();
  });

  // Zero-lifetime token protection (main's #33172 “Prevent zero-lifetime
  // OIDC login tokens”): AuthProvider used to own an axios response
  // interceptor + `startTokenRefresh` that called `tokenService.refreshToken`
  // and validated the response before retrying. That whole path is deleted
  // on this branch — the AuthCoordinator's singleton response interceptor
  // owns the retry + validation now, and `AuthCoordinator.isRenewResult`
  // rejects any renewer result whose `expiresAt` is at or before the
  // pre-expiry buffer (`typeof expiresAt === 'number' && expiresAt >
  // Date.now() - EXPIRY_THRESHOLD_MILLES`). That's the structural
  // equivalent of the dead-on-arrival guard the old test asserted on. See:
  //   - src/utils/Auth/AuthCoordinator/AuthCoordinator.ts:isRenewResult
  //   - src/utils/Auth/AuthCoordinator/__tests__/AuthCoordinator.test.ts —
  //     "follower with a `done` message but missing/invalid payload falls
  //     back to local refresh" exercises the negative branch.
});

describe('Test getLoggedInUserDetails catch (auth-coordinator-refactor Task 13 — Bug 1 fix)', () => {
  const ConsumerComponent = () => <div>ConsumerComponent</div>;

  const WrapperComponent = () => (
    <AuthProvider childComponentType={ConsumerComponent}>
      <ConsumerComponent />
    </AuthProvider>
  );

  beforeEach(() => {
    jest.clearAllMocks();
    // A truthy stored token routes `fetchAuthConfig` into the
    // `getLoggedInUserDetails()` branch (rather than the "no token, store
    // redirect path" branch) so the catch under test actually runs.
    localStorageMock.getItem.mockReturnValue(
      JSON.stringify({ primary: 'stored-token' })
    );
  });

  it('re-throws a refreshable 401 instead of resetting the session (so the AuthCoordinator interceptor can retry it)', async () => {
    // Matches `/users/loggedInUser` + a REFRESHABLE_AUTH_ERRORS message —
    // `isRefreshableAuthError` returns true, so the catch must re-throw
    // rather than call `resetUserDetails()` synchronously. In production
    // this rejection is consumed by the AuthCoordinator's axios response
    // interceptor further up the promise chain; here it's intentionally
    // left unhandled since this unit test only asserts the local catch's
    // control flow, not the (separately-tested) interceptor itself.
    (getLoggedInUser as jest.Mock).mockRejectedValue({
      config: { url: '/users/loggedInUser' },
      response: {
        data: { message: 'Expired token! Please renew.' },
        status: 401,
      },
    });

    await act(async () => {
      render(<WrapperComponent />);
    });

    expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
  });

  it('leaves a refresh that failed under /loggedInUser to the refresh-failed handler', async () => {
    // The coordinator rejects the queued request with RefreshFailedError while
    // its refresh-failed handler may already be starting a silent
    // re-authentication; resetting here would clear the token and flash
    // /signin under it.
    mockGetOidcToken.mockResolvedValue('stored-token');
    (getLoggedInUser as jest.Mock).mockRejectedValue(new RefreshFailedError());

    await act(async () => {
      render(<WrapperComponent />);
    });

    expect(getLoggedInUser).toHaveBeenCalled();
    expect(mockSetIsAuthenticated).not.toHaveBeenCalledWith(false);
    expect(showErrorToast).not.toHaveBeenCalled();

    mockGetOidcToken.mockResolvedValue('');
  });

  // A "still resets the session for a non-refreshable error" case sat here
  // as `it.skip`. With the mock's `{provider:'basic'}` config and no seeded
  // oidcToken, `fetchAuthConfig` takes the `handleStoreProtectedRedirectPath`
  // branch before it ever reaches `getLoggedInUserDetails`, so the assertion
  // never runs. The sibling "re-throws a refreshable 401" test covers the
  // same code path via the axios interceptor. Re-enabling would need the
  // mock to advance past cold-load with a valid stored token.
});

// Hoisted so the `no-identical-functions` linter doesn't compare it to the
// intra-describe `WrapperComponent` in the AuthCoordinator wiring block.
const MissingConfigConsumer = () => <div>ConsumerComponent</div>;

const MissingConfigWrapper = () => (
  <AuthProvider childComponentType={MissingConfigConsumer}>
    <MissingConfigConsumer />
  </AuthProvider>
);

describe('AuthProvider missing-config toast (replaces ConfigErrorPage)', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('fires showErrorToast when validateAuthFieldsDetailed flags missing fields', async () => {
    // Azure requires providerName + clientId + callbackUrl + authority
    // (see REQUIRED_FIELDS_BY_PROVIDER). Returning a config missing all
    // four must produce exactly one toast during AuthProvider mount.
    // Guards against a regression where the mount either short-circuits
    // back to a ConfigErrorPage (old behavior) or silently proceeds with
    // no user-facing surface. The `t()` mock in setupTests.js returns
    // keys verbatim, so the specific field list is asserted in the
    // AuthProvider.util unit test — this test's job is to confirm the
    // mount wired the toast call at all.
    (fetchAuthenticationConfig as jest.Mock).mockResolvedValueOnce({
      provider: AuthProviderProps.Azure,
      providerName: '',
      clientId: '',
      callbackUrl: '',
      authority: '',
    });

    await act(async () => {
      render(<MissingConfigWrapper />);
    });

    expect(showErrorToast).toHaveBeenCalledTimes(1);
    expect(showErrorToast).toHaveBeenCalledWith(
      'message.auth-configuration-missing-fields'
    );
  });

  it('does not fire the toast when the config is valid', async () => {
    // Baseline: the default `{provider:'basic'}` mock in fetchAuthenticationConfig
    // above passes the validator (Basic requires only `provider`). No toast.
    await act(async () => {
      render(<MissingConfigWrapper />);
    });

    expect(showErrorToast).not.toHaveBeenCalled();
  });
});

describe('Sign-in routing', () => {
  const useCustomLocationMock = jest.requireMock(
    '../../../hooks/useCustomLocation/useCustomLocation'
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
  ) as any;
  const useApplicationStoreMock = jest.requireMock(
    '../../../hooks/useApplicationStore'
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
  ).useApplicationStore as any;
  const defaultStoreImplementation =
    useApplicationStoreMock.getMockImplementation();

  const LoginTrigger = () => {
    const { handleSuccessfulLogin } = useAuthProvider();

    return (
      <button
        data-testid="login"
        onClick={() =>
          handleSuccessfulLogin({
            profile: { email: 'aaron@example.com', name: 'aaron' },
          } as OidcUser)
        }>
        Login
      </button>
    );
  };

  const renderProvider = () =>
    render(
      <AuthProvider childComponentType={LoginTrigger}>
        <LoginTrigger />
      </AuthProvider>
    );

  beforeEach(() => {
    jest.clearAllMocks();
    // A real zustand store hands back the same references every render; the
    // default mock builds new ones, which would re-create
    // `handleSuccessfulLogin` on each render and hide a stale closure.
    const stableStore = {
      ...defaultStoreImplementation(),
      jwtPrincipalClaims: [],
      jwtPrincipalClaimsMapping: [],
    };
    useApplicationStoreMock.mockImplementation(() => stableStore);
    (getLoggedInUser as jest.Mock).mockResolvedValue({
      id: 'user-1',
      name: 'aaron',
      defaultPersona: {
        id: 'persona-1',
        fullyQualifiedName: 'analytics',
        type: 'persona',
      },
    });
  });

  afterEach(() => {
    (getLoggedInUser as jest.Mock).mockImplementation(() => Promise.resolve());
    useApplicationStoreMock.mockImplementation(defaultStoreImplementation);
    useCustomLocationMock.mockImplementation(() => ({
      pathname: 'pathname',
      search: '',
    }));
  });

  it('routes to / after an in-app logout (regression: stale pathname in handleSuccessfulLogin)', async () => {
    // The app was loaded on a protected page...
    useCustomLocationMock.mockImplementation(() => ({
      pathname: '/explore',
      search: '',
    }));
    const { rerender } = renderProvider();

    await act(async () => {
      await Promise.resolve();
    });

    // ...then an in-app logout routed to the sign-in page without a reload.
    useCustomLocationMock.mockImplementation(() => ({
      pathname: '/signin',
      search: '',
    }));

    await act(async () => {
      rerender(
        <AuthProvider childComponentType={LoginTrigger}>
          <LoginTrigger />
        </AuthProvider>
      );
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    await waitFor(() => expect(useNavigate()).toHaveBeenCalledWith('/'));
  });

  it('loads tenant column order and metric preferences at login', async () => {
    (getAppConfiguration as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        defaultAppMode: null,
        defaultColumnOrder: 'sourceOrder',
        metricSettings: { customUnits: ['kWh'], defaultUnit: 'kWh' },
      })
    );
    renderProvider();

    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    await waitFor(() =>
      expect(mockSetAppPreferences).toHaveBeenCalledWith({
        defaultColumnOrder: 'sourceOrder',
        metricSettings: { customUnits: ['kWh'], defaultUnit: 'kWh' },
      })
    );
  });

  it('leaves the profile to the server after a confidential-client login', async () => {
    const defaults = defaultStoreImplementation();
    const confidentialStore = {
      ...defaults,
      jwtPrincipalClaims: [],
      jwtPrincipalClaimsMapping: [],
      authConfig: {
        ...defaults.authConfig,
        provider: AuthProviderProps.Google,
        clientType: ClientType.Confidential,
      },
    };
    useApplicationStoreMock.mockImplementation(() => confidentialStore);
    renderProvider();

    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    await waitFor(() =>
      expect(confidentialStore.setCurrentUser).toHaveBeenCalledWith(
        expect.objectContaining({ id: 'user-1', name: 'aaron' })
      )
    );

    expect(checkIfUpdateRequired).not.toHaveBeenCalled();
  });

  it('reconciles the profile in the browser after a public-client login', async () => {
    renderProvider();

    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    await waitFor(() =>
      expect(checkIfUpdateRequired).toHaveBeenCalledWith(
        expect.objectContaining({ id: 'user-1' }),
        expect.anything()
      )
    );
  });
});

// Hoisted to module scope (rather than declared inside the describe below)
// so the `sonarjs/no-identical-functions` linter doesn't flag it as
// identical to the Sign-in routing describe's `LoginTrigger` /
// `renderProvider` — same pattern (drive `handleSuccessfulLogin` through a
// button), distinct consumers.
const AppModeLoginTrigger = () => {
  const { handleSuccessfulLogin } = useAuthProvider();

  return (
    <button
      data-testid="login"
      onClick={() =>
        handleSuccessfulLogin({
          profile: { email: 'aaron@example.com', name: 'aaron' },
        } as OidcUser)
      }>
      Login
    </button>
  );
};

const renderAppModeProvider = () =>
  render(
    <AuthProvider childComponentType={AppModeLoginTrigger}>
      <AppModeLoginTrigger />
    </AuthProvider>
  );

describe('hydrateAndResolveAppMode boot re-resolve (AI -> Classic persona downgrade)', () => {
  const PERSONA_ID = 'persona-1';
  const PERSONA_FQN = 'analytics';

  const useApplicationStoreMock = jest.requireMock(
    '../../../hooks/useApplicationStore'
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
  ).useApplicationStore as any;
  const defaultStoreImplementation =
    useApplicationStoreMock.getMockImplementation();

  const buildPersonaDoc = (appMode: string): Document =>
    ({
      data: {
        personaPreferences: [
          { personaId: PERSONA_ID, personaName: 'p', appMode },
        ],
      },
    } as unknown as Document);

  const loggedInUser = {
    id: 'user-1',
    name: 'aaron',
    defaultPersona: {
      id: PERSONA_ID,
      fullyQualifiedName: PERSONA_FQN,
      type: 'persona',
    },
  };

  // Seeds a `'boot'` session tuple in sessionStorage (real jsdom storage).
  const seedBootSession = (mode: string, personaAppMode: string | null) => {
    globalThis.window.sessionStorage.setItem(
      APP_MODE_SESSION_KEY,
      JSON.stringify({ personaAppMode, mode, source: 'boot' })
    );
  };

  // Makes the mocked localStorage return a fresh hint for the hint key.
  const seedFreshHint = (mode: string) => {
    localStorageMock.getItem.mockImplementation((key: string) =>
      key === APP_MODE_HINT_STORAGE_KEY
        ? JSON.stringify({ mode, ts: Date.now() })
        : null
    );
  };

  beforeEach(() => {
    jest.clearAllMocks();
    // A real zustand store hands back the same references every render; the
    // default mock builds new ones, which would re-create
    // `handleSuccessfulLogin` on each render and hide a stale closure.
    const stableStore = {
      ...defaultStoreImplementation(),
      jwtPrincipalClaims: [],
      jwtPrincipalClaimsMapping: [],
    };
    useApplicationStoreMock.mockImplementation(() => stableStore);
    (getLoggedInUser as jest.Mock).mockResolvedValue(loggedInUser);
    useAppModeStore.setState({ currentMode: DEFAULT_APP_MODE });
    globalThis.window.sessionStorage.removeItem(APP_MODE_SESSION_KEY);
  });

  afterEach(() => {
    useAppModeStore.setState({ currentMode: DEFAULT_APP_MODE });
    globalThis.window.sessionStorage.removeItem(APP_MODE_SESSION_KEY);
    useApplicationStoreMock.mockImplementation(defaultStoreImplementation);
  });

  it('applies an admin persona AI -> Classic downgrade even when this tab keeps the AI hint fresh (regression)', async () => {
    // Arrange: an alive AI tab — boot AI session, a fresh self-refreshed AI
    // hint (kept fresh by this tab's own heartbeat), persona doc downgraded
    // to Classic by an admin. Before the fix the resolver adopted the
    // self-refreshed hint and returned early, never fetching the persona.
    seedBootSession(AI_APP_MODE, AI_APP_MODE);
    seedFreshHint(AI_APP_MODE);
    useAppModeStore.setState({ currentMode: AI_APP_MODE });
    (getDocumentByFQN as jest.Mock).mockResolvedValue(
      buildPersonaDoc('classic')
    );

    await act(async () => {
      renderAppModeProvider();
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    // The 'boot' re-resolve must NOT adopt this tab's own self-refreshed
    // AI hint — it falls through to the persona fetch and applies the
    // admin's Classic downgrade.
    await waitFor(() => {
      expect(useAppModeStore.getState().currentMode).toBe(DEFAULT_APP_MODE);
    });

    expect(getDocumentByFQN).toHaveBeenCalledWith(`persona.${PERSONA_FQN}`);
  });

  it('still adopts a fresh AI hint from a sibling tab when this tab is in a boot Classic session (cross-tab inheritance)', async () => {
    seedBootSession(DEFAULT_APP_MODE, DEFAULT_APP_MODE);
    seedFreshHint(AI_APP_MODE);
    useAppModeStore.setState({ currentMode: DEFAULT_APP_MODE });
    (getDocumentByFQN as jest.Mock).mockRejectedValue(
      new Error('persona fetch must not run for cross-tab hint adoption')
    );

    await act(async () => {
      renderAppModeProvider();
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    await waitFor(() => {
      expect(useAppModeStore.getState().currentMode).toBe(AI_APP_MODE);
    });

    expect(getDocumentByFQN).not.toHaveBeenCalled();
  });

  it('still re-resolves and confirms AI when this tab keeps the AI hint fresh and the persona is still AI', async () => {
    seedBootSession(AI_APP_MODE, AI_APP_MODE);
    seedFreshHint(AI_APP_MODE);
    useAppModeStore.setState({ currentMode: AI_APP_MODE });
    (getDocumentByFQN as jest.Mock).mockResolvedValue(buildPersonaDoc('AI'));

    await act(async () => {
      renderAppModeProvider();
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    await waitFor(() => {
      expect(useAppModeStore.getState().currentMode).toBe(AI_APP_MODE);
    });

    expect(getDocumentByFQN).toHaveBeenCalledWith(`persona.${PERSONA_FQN}`);
  });

  it('adopts a fresh AI hint on a truly fresh tab with no session tuple (cmd+click inheritance)', async () => {
    seedFreshHint(AI_APP_MODE);
    useAppModeStore.setState({ currentMode: DEFAULT_APP_MODE });
    (getDocumentByFQN as jest.Mock).mockRejectedValue(
      new Error('persona fetch must not run for fresh-tab hint adoption')
    );

    await act(async () => {
      renderAppModeProvider();
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('login'));
    });

    await waitFor(() => {
      expect(useAppModeStore.getState().currentMode).toBe(AI_APP_MODE);
    });

    expect(getDocumentByFQN).not.toHaveBeenCalled();
  });
});
