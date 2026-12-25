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

import { removeSession } from '@analytics/session-utils';
import type {
  Configuration,
  IPublicClientApplication,
} from '@azure/msal-browser';
import {
  AxiosError,
  AxiosRequestHeaders,
  InternalAxiosRequestConfig,
} from 'axios';
import { CookieStorage } from 'cookie-storage';
import { isNil } from 'lodash';
import type { WebStorageStateStore } from 'oidc-client';
import {
  ComponentType,
  createContext,
  Fragment,
  ReactNode,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import {
  APP_ROUTER_ROUTES as ROUTES,
  REDIRECT_PATHNAME,
} from '../../../constants/router.constants';
import { TabSpecificField } from '../../../enums/entity.enum';
import {
  AuthenticationConfiguration,
  ClientType,
} from '../../../generated/configuration/authenticationConfiguration';
import { User } from '../../../generated/entity/teams/user';
import { AuthProvider as AuthProviderEnum } from '../../../generated/settings/settings';
import { withActivePersonaHeader } from '../../../hoc/withActivePersonaHeader';
import { withDomainFilter } from '../../../hoc/withDomainFilter';
import { withLanguageHeader } from '../../../hoc/withLanguageHeader';
import {
  derivePreferencesFromList,
  hydrateBackendSyncedPreferences,
  resetBackendSyncState,
} from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  AppModeHint,
  AppModeSession,
  clearAppMode,
  isAppModeHintFresh,
  readAppModeHint,
  readAppModeSession,
  resolveEffectiveAppMode,
  resolvePersonaAppMode,
  setAppDefaultMode,
  translatePreferenceMode,
  translateWireMode,
  writeAppMode,
} from '../../../hooks/useAppMode';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useExploreCache } from '../../../hooks/useExploreCache';
import { useProductTourStore } from '../../../hooks/useProductTourStore';
import { queryClient } from '../../../queryClient';
import axiosClient from '../../../rest/axiosClient';
import { getDocumentByFQN } from '../../../rest/DocStoreAPI';
import { clearEtagCache } from '../../../rest/etagInterceptor';
import {
  fetchAuthenticationConfig,
  fetchAuthorizerConfig,
} from '../../../rest/miscAPI';
import { personaDocFqn } from '../../../rest/queries/docStoreQuery';
import { getAppConfiguration } from '../../../rest/settingConfigAPI';
import { getLoggedInUser, getUserPreferences } from '../../../rest/userAPI';
import applicationRoutesClass from '../../../utils/ApplicationRoutesClassBase';
import { authCoordinator } from '../../../utils/Auth/AuthCoordinator/AuthCoordinator';
import {
  decideReauth,
  hasReplacedToken,
  hasSignedOutSince,
  markReauthAttempt,
  markSignedOut,
  SIGNED_OUT_AT_KEY,
  waitForSiblingToken,
} from '../../../utils/Auth/AuthCoordinator/ReauthGuard';
import { isReauthRequiredError } from '../../../utils/Auth/AuthCoordinator/ReauthRequiredError';
import { isRefreshFailedError } from '../../../utils/Auth/AuthCoordinator/RefreshQueue';
import type { RefreshFailedPayload } from '../../../utils/Auth/AuthCoordinator/types';
import {
  getAuthConfig,
  getUrlPathnameExpiry,
  getUserManagerConfig,
  isRefreshableAuthError,
  isServerDrivenLogin,
  prepareUserProfileFromClaims,
  validateAuthFieldsDetailed,
} from '../../../utils/AuthProvider.util';
import { invalidateBootstrapRequest } from '../../../utils/BootstrapRequestCache';
import { clearPersonaSession } from '../../../utils/PersonaSessionUtils';
import {
  clearOidcToken,
  getOidcToken,
  setApiOnlyTokenListener,
} from '../../../utils/SwTokenStorageUtils';
import { showErrorToast, showInfoToast } from '../../../utils/ToastUtils';
import { checkIfUpdateRequired } from '../../../utils/UserDataUtils';
import { resetWebAnalyticSession } from '../../../utils/WebAnalyticsSessionUtils';
import Loader from '../../common/Loader/Loader';
import {
  LazyAuth0Authenticator,
  LazyBasicAuthAuthenticator,
  LazyGenericAuthenticator,
  LazyMsalAuthenticator,
  LazyOidcAuthenticator,
  LazyOktaAuthenticator,
} from '../AppAuthenticators/LazyAuthenticators';
import {
  AuthenticationConfigurationWithScope,
  AuthenticatorRef,
  OidcUser,
} from './AuthProvider.interface';
import {
  LazyAuth0ProviderWrapper,
  LazyBasicAuthProviderWrapper,
  LazyMsalProviderWrapper,
  LazyOktaAuthProviderWrapper,
} from './LazyAuthProviderWrappers';

interface AuthProviderProps {
  childComponentType: ComponentType;
  children: ReactNode;
}

const cookieStorage = new CookieStorage();

const userAPIQueryFields = [
  TabSpecificField.PROFILE,
  TabSpecificField.TEAMS,
  TabSpecificField.ROLES,
  TabSpecificField.PERSONAS,
  TabSpecificField.DEFAULT_PERSONA,
  TabSpecificField.DEFAULT_DOMAIN,
  TabSpecificField.DOMAINS,
];

const isEmailVerifyField = 'isEmailVerified';

// Only this tab's own renewer can say whether a redirect to the identity
// provider would help; a tripped circuit-breaker or a follower that ran out
// of retries carries no such verdict.
const isSilentReauthRecoverable = (payload: RefreshFailedPayload): boolean =>
  payload.source === 'renewer' && isReauthRequiredError(payload.error);

/**
 * Decide whether the boot resolver should adopt a fresh cross-tab
 * `omAppModeHint` (returning early) instead of falling through to the
 * persona-doc fetch. The hint is a single shared `localStorage` key with
 * no per-tab identity, and `refreshHint` writes it from THIS tab's own
 * `currentMode` on a fixed interval + on every `visibilitychange`/`focus`.
 *
 * A `'boot'` session whose mode MATCHES the hint almost certainly means the
 * hint is a self-refresh from this tab's own heartbeat — adopting it would
 * skip the persona-doc fetch the `'boot'` re-resolve is documented to
 * perform, so an admin's persona-`appMode` downgrade (AI → Classic) would
 * never reach an alive AI tab on reload. Only adopt a hint that represents
 * a *different* mode than the existing boot session (genuine cross-tab
 * inheritance — e.g. cmd+click opened a tab whose sibling is in a different
 * mode), or when there's no existing session at all (a truly fresh tab).
 */
const shouldAdoptHint = (
  hint: AppModeHint | null,
  existingSession: AppModeSession | null
): boolean =>
  isAppModeHintFresh(hint) &&
  hint?.mode !== undefined &&
  hint.mode !== existingSession?.mode;

/**
 * Checks if we should skip the full persona/preference resolution chain
 * because we already have a sticky session or a fresh cross-tab hint.
 */
const shouldSkipResolution = (
  existingSession: AppModeSession | null,
  hint: AppModeHint | null
): boolean => {
  if (existingSession?.mode && existingSession.source !== 'boot') {
    return true;
  }
  if (shouldAdoptHint(hint, existingSession) && hint?.mode) {
    writeAppMode(hint.mode, null, { source: 'boot' });

    return true;
  }

  return false;
};

/**
 * Fetches the persona document and resolves the forced app mode.
 * Extracted to reduce cyclomatic complexity of the boot resolver.
 */
const resolvePersonaMode = async (
  defaultPersona: User['defaultPersona']
): Promise<string | null> => {
  const personaFqn = personaDocFqn(defaultPersona ?? null);
  if (!personaFqn) {
    return null;
  }
  const personaDoc = await getDocumentByFQN(personaFqn).catch(() => undefined);

  return resolvePersonaAppMode(personaDoc, defaultPersona?.id);
};

/**
 * Boot-time app-mode plumbing, run once `currentUser` is known (both the
 * returning-session path and the fresh-login path need it). Fetches the
 * user's own preferences bag and the tenant-wide app-mode default in
 * parallel — neither depends on the other, only on `user.id` being
 * resolved already, so a true 3-way `Promise.all` alongside
 * `getLoggedInUser` isn't possible (the preferences fetch needs the id
 * `getLoggedInUser` itself returns).
 *
 * Hydrates the local preferences store from the server (or migrates a
 * local-only value up, on first boot after this feature ships), then
 * resolves and writes the effective app mode via the fallback chain:
 * user preference -> persona -> tenant default -> `DEFAULT_APP_MODE`.
 *
 * Persona resolution is authoritative at boot: when the chain actually
 * needs to run (no sticky session tuple, no fresh cross-tab hint) we
 * fetch the persona's UICustomization doc and translate its forced
 * `appMode` via {@link resolvePersonaAppMode}. This replaces the
 * now-deleted `useResolvedAppMode` hook, which used to refine the mode
 * asynchronously after boot — there is no post-boot resolver anymore, so
 * the write below is final rather than provisional.
 */
const hydrateAndResolveAppMode = async (user: User): Promise<void> => {
  const [prefsRes, appConfig] = await Promise.all([
    getUserPreferences(user.id).catch(() => ({ preferences: [] })),
    getAppConfiguration().catch(() => null),
  ]);
  hydrateBackendSyncedPreferences(user, prefsRes);
  const appDefault = translateWireMode(appConfig?.defaultAppMode ?? null);
  setAppDefaultMode(appDefault);
  useApplicationStore.getState().setAppPreferences({
    metricSettings: appConfig?.metricSettings,
    defaultColumnOrder: appConfig?.defaultColumnOrder ?? undefined,
  });

  // Hydrate tenant-wide time format after authentication
  useApplicationStore
    .getState()
    .setTimeFormat(appConfig?.defaultTimeFormat === '24h' ? '24h' : '12h');

  const existingSession = readAppModeSession();
  const hint = readAppModeHint();

  if (shouldSkipResolution(existingSession, hint)) {
    return;
  }

  const userPref = translatePreferenceMode(
    derivePreferencesFromList(prefsRes.preferences).appMode ?? null
  );

  const personaMode = await resolvePersonaMode(user.defaultPersona);

  writeAppMode(
    resolveEffectiveAppMode(userPref, personaMode, appDefault),
    personaMode,
    { source: 'boot' }
  );
};

let requestInterceptor: number | null = null;

type AuthContextType = {
  onLoginHandler: () => void;
  onLogoutHandler: () => void;
  handleSuccessfulLogin: (user: OidcUser) => Promise<void>;
  handleFailedLogin: () => void;
  handleSuccessfulLogout: () => void;
  updateAxiosInterceptors: () => void;
};

const AuthContext = createContext<AuthContextType>({} as AuthContextType);

export const AuthProvider = ({
  childComponentType,
  children,
}: AuthProviderProps) => {
  const {
    setCurrentUser,
    updateNewUser: setNewUserProfile,
    setIsAuthenticated,
    authConfig,
    setAuthConfig,
    setAuthorizerConfig,
    setIsSigningUp,
    authorizerConfig,
    jwtPrincipalClaims,
    jwtPrincipalClaimsMapping,
    setJwtPrincipalClaims,
    setJwtPrincipalClaimsMapping,
    isApplicationLoading,
    setApplicationLoading,
    isAuthenticating,
    setIsAuthenticating,
  } = useApplicationStore();
  const location = useCustomLocation();
  const navigate = useNavigate();
  const { t } = useTranslation();

  const [msalInstance, setMsalInstance] = useState<IPublicClientApplication>();
  // False when `validateAuthFieldsDetailed` flagged any required field
  // as missing on the last `fetchAuthConfig` run. Used to short-circuit
  // the Azure-specific `!msalInstance` gate below — with an empty
  // clientId MSAL's PublicClientApplication.initialize() rejects and
  // `msalInstance` never sets, so the whole shell would sit on Loader.
  // Falling through to `getProtectedApp()` renders SignInPage instead
  // (matches the invalid-config path every other provider already takes).
  const [hasValidConfig, setHasValidConfig] = useState<boolean>(true);

  const authenticatorRef = useRef<AuthenticatorRef>(null);

  const userConfig = useMemo(
    () =>
      authConfig
        ? getUserManagerConfig(authConfig)
        : ({} as Record<string, string | boolean | WebStorageStateStore>),
    [authConfig]
  );

  const clientType = authConfig?.clientType ?? ClientType.Public;

  const onLoginHandler = () => {
    setApplicationLoading(true);

    let attempts = 0;
    const maxAttempts = 100;

    const invokeLogin = () => {
      if (authenticatorRef.current) {
        authenticatorRef.current.invokeLogin?.();
        resetWebAnalyticSession();
      } else if (attempts < maxAttempts) {
        // Polling mechanism to wait for authenticator ref to be available.
        // This handles race conditions in production builds where onLoginHandler
        // may be called before the authenticator component has mounted and set the ref.
        // Retry every 50ms until ref is available (max 100 attempts = 5 seconds).
        attempts++;
        setTimeout(invokeLogin, 50);
      } else {
        // Max attempts reached, stop loading and silently fail
        setApplicationLoading(false);
      }
    };

    invokeLogin();
  };

  // True while a logout runs. The server revokes the session before the
  // stored token is cleared, so a request in flight in between fails its
  // refresh; that failure must not start a silent re-authentication, which
  // would sign the user straight back in.
  const isSigningOutRef = useRef(false);

  // Set while this tab is acting on a refresh failure. Requests still in
  // flight fail their own refreshes meanwhile; the first failure decides for
  // all of them, so a second redirect (or a sign-out racing the redirect)
  // never starts.
  const isHandlingRefreshFailureRef = useRef(false);

  // Signs this tab out. `endIdpSession` is false when another tab already
  // signed out: that tab ended the identity provider session and recorded the
  // sign-out, so this one only clears its own state.
  const signOut = useCallback(async (endIdpSession: boolean) => {
    isSigningOutRef.current = true;
    if (endIdpSession) {
      // Before anything else: some providers' logout navigates this page
      // away, and the other tabs must still see the sign-out.
      markSignedOut();
    }
    // Same reason for an armed proactive-renewal timer firing after logout.
    authCoordinator.pause();
    try {
      // Let SSO complete the logout process. Swallow failures so local
      // cleanup always runs — a rejected OIDC end-session call must not
      // leave the user half-logged-out with a stale persona session key.
      if (endIdpSession) {
        try {
          await authenticatorRef.current?.invokeLogout();
        } catch {
          // SSO logout failed; proceed with local cleanup anyway
        }
      }

      clearPersonaSession();

      setIsAuthenticated(false);

      // reset the user details on logout
      setCurrentUser({} as User);

      // remove analytics session on logout
      removeSession();

      // Clear tokens properly during logout
      await clearOidcToken();

      // Drop every in-memory client-side cache keyed by the current principal so the next user
      // that signs in within this SPA session cannot see the previous user's cached responses.
      // The app navigates to /signin without a hard reload, so global Zustand / module-level
      // caches would otherwise survive across users.
      //
      // Four caches need clearing:
      //   * useExploreCache — SWR cache for Explore search results (Zustand store)
      //   * clearEtagCache() — ETag interceptor's response cache; without it, a freshly-
      //     authenticated user could pick up another principal's cached body via 304.
      //   * queryClient.clear() — React Query cache. Entries are keyed without the principal
      //     in the key (auth comes from the Authorization header), so without an explicit
      //     clear the next user would see the previous user's bodies until staleTime + gcTime.
      //   * invalidateBootstrapRequest() — config and profile reads kept in sessionStorage and
      //     app-load settings kept in memory; what the previous principal could read is not
      //     necessarily readable by the next one.
      useExploreCache.getState().clearCache();
      clearEtagCache();
      queryClient.clear();
      invalidateBootstrapRequest();

      // A tour this user left open must not reopen for whoever signs in next.
      useProductTourStore.getState().close();

      // Drop the tab-scoped app-mode session so the next user boots into
      // their own persona/preference-resolved mode rather than inheriting
      // this user's transient mode.
      clearAppMode();

      // Reset the debounced backend-sync bookkeeping so a pending PATCH
      // from user A cannot be flushed with user B's value/id when the SPA
      // logs out + back in within the 300ms window.
      resetBackendSyncState();

      setApplicationLoading(false);

      // Upon logout, redirect to the login page
      navigate(ROUTES.SIGNIN);
    } finally {
      // From here the stored token is gone, which stops any silent
      // re-authentication on its own. The `finally` guarantees the flag is
      // cleared even if a cleanup step above throws — otherwise a parked
      // `handleRefreshFailed` recovery would never see the logout finish and
      // the SPA would be left half-logged-out with the flag stuck armed.
      isSigningOutRef.current = false;
      // Refreshes were held off for the logout; the next sign-in needs them.
      authCoordinator.resume();
      // A recovery that stood down for this logout returned without
      // navigating, so nothing reset this. Logout lands on /signin without a
      // reload; left set, it would swallow every refresh failure after the
      // next sign-in in this tab.
      isHandlingRefreshFailureRef.current = false;
    }
  }, []);

  // Handler to perform logout within application
  const onLogoutHandler = useCallback(() => signOut(true), [signOut]);

  // Bot and personal access tokens are API-only: a full sign-out pauses the
  // AuthCoordinator, so a silent renewal cannot restore the session.
  useEffect(() => {
    setApiOnlyTokenListener(() => {
      showErrorToast(t('server.api-only-token-ui-access-denied'));
      onLogoutHandler();
    });

    return () => setApiOnlyTokenListener();
  }, [onLogoutHandler, t]);

  // Signing out in one tab signs every tab out. Without this the others kept
  // showing a signed-in app until their next request failed.
  useEffect(() => {
    const handleStorage = (event: StorageEvent) => {
      if (
        event.key === SIGNED_OUT_AT_KEY &&
        event.newValue &&
        !isSigningOutRef.current &&
        useApplicationStore.getState().isAuthenticated
      ) {
        signOut(false);
      }
    };
    window.addEventListener('storage', handleStorage);

    return () => window.removeEventListener('storage', handleStorage);
  }, [signOut]);

  /**
   * Stores redirect URL for successful login
   */
  const storeRedirectPath = useCallback((path?: string) => {
    if (!path) {
      return;
    }
    cookieStorage.setItem(REDIRECT_PATHNAME, path, {
      expires: getUrlPathnameExpiry(),
      path: '/',
    });
  }, []);

  // Tracks the CURRENT location for `handleStoreProtectedRedirectPath` below.
  // That callback is captured once by `authCoordinator.install` in the
  // mount-only effect further down, so it must read the location via a ref
  // rather than closing over `location` directly — otherwise a 401 firing
  // after any client-side navigation would store the pathname from the FIRST
  // render instead of the page the user is actually on (see the install
  // effect's comment for why the callback identity itself must stay stable).
  // `window.location.pathname` isn't a substitute here: unlike `location`
  // (from `useCustomLocation`), it isn't stripped of the deploy-time base
  // path, so it would mismatch what `isProtectedRoute` and the post-login
  // `navigate(urlPathname)` call both expect.
  // `handledVerifiedUser` reads it for the same reason: the memoized
  // `handleSuccessfulLogin` keeps the copy from the render it was created in,
  // so after an in-app logout it would still see the page the user left.
  const locationRef = useRef({
    pathname: location.pathname,
    search: location.search,
  });

  useEffect(() => {
    locationRef.current = {
      pathname: location.pathname,
      search: location.search,
    };
  }, [location.pathname, location.search]);

  const handledVerifiedUser = () => {
    if (
      !applicationRoutesClass.isProtectedRoute(locationRef.current.pathname)
    ) {
      // Route to `/` and let the (mode-specific) route tree render its
      // own landing page. Rendering in place at `/` is provider-agnostic
      // and lets non-default app modes (e.g. AskCollate's AI) own their
      // own landing page without racing an early client-side redirect.
      // PersonaLandingRedirect then sends `/` to the persona's landing page.
      navigate(ROUTES.HOME);
    }
  };

  /**
   * Stores redirect URL for successful login. The query string is kept so a
   * re-authentication lands back on the same view (filters, tabs, search).
   */
  const handleStoreProtectedRedirectPath = useCallback(
    ({ pathname, search } = locationRef.current) => {
      if (applicationRoutesClass.isProtectedRoute(pathname)) {
        storeRedirectPath(`${pathname}${search}`);
      }
    },
    [storeRedirectPath]
  );

  const resetUserDetails = (forceLogout = false) => {
    clearPersonaSession();
    invalidateBootstrapRequest();
    setCurrentUser({} as User);
    clearOidcToken();
    setIsAuthenticated(false);
    setApplicationLoading(false);
    if (forceLogout) {
      onLogoutHandler();
      showInfoToast(t('message.session-expired'));
    } else {
      navigate(ROUTES.SIGNIN);
    }
  };

  const signOutAfterRefreshFailure = (showSessionExpired: boolean) => {
    isHandlingRefreshFailureRef.current = false;
    // A cold-load refresh that failed with ReauthRequiredError leaves
    // isAuthenticating for this handler to settle (see initializeAuthState).
    setIsAuthenticating(false);
    resetUserDetails(showSessionExpired);
  };

  const startSilentReauth = async (invokeSilentReauth: () => Promise<void>) => {
    // Without a persisted attempt nothing could stop a redirect that keeps
    // failing from looping.
    if (!markReauthAttempt()) {
      signOutAfterRefreshFailure(true);

      return;
    }
    // Not resumed here: invokeSilentReauth leaves the page, and its failure
    // signs out, which resumes.
    // ADR:2026-10-28-auth-coordinator-pause-is-always-resumed-or-unloaded
    authCoordinator.pause();
    setApplicationLoading(true);
    try {
      await invokeSilentReauth();
    } catch {
      signOutAfterRefreshFailure(true);
    }
  };

  const waitForSiblingReauth = async (staleToken: string) => {
    const waitStartedAt = Date.now();
    setApplicationLoading(true);
    if (await waitForSiblingToken(staleToken)) {
      // The sibling stored a fresh token, but a Sign-out click during the
      // poll (a window of seconds-to-minutes) started a `/logout` that is
      // still in flight. Reloading now would abort that logout and re-
      // establish the session from the sibling's token, silently undoing
      // the user's explicit Sign out. Let the logout finish instead.
      if (isSigningOutRef.current) {
        return;
      }
      // A sign-out, here or in another tab, finished while this tab waited
      // (the wait can last minutes). The sibling's token belongs to a session
      // the user already ended: sign out rather than reload into it.
      if (hasSignedOutSince(waitStartedAt)) {
        signOutAfterRefreshFailure(false);

        return;
      }
      window.location.reload();

      return;
    }
    signOutAfterRefreshFailure(true);
  };

  // Recover a refresh failure once a stored token is known to still exist.
  // Extracted from `handleRefreshFailed` to keep that entry under the
  // `sonarjs/cyclomatic-complexity` limit. Nothing here awaits before the
  // `reauth` redirect, so the sign-out check after `await getOidcToken()` in
  // `handleRefreshFailed` still holds; only the sibling wait needs its own.
  const recoverRefreshFailure = async (
    storedToken: string,
    payload: RefreshFailedPayload,
    invokeSilentReauth: () => Promise<void>
  ) => {
    const staleToken = payload.staleToken ?? storedToken;
    if (hasReplacedToken(storedToken, staleToken)) {
      // A sibling tab re-established the session while this (possibly
      // throttled) tab's failure was in flight. Signing out now would end
      // that fresh session for every tab.
      window.location.reload();

      return;
    }
    const decision = decideReauth();
    if (decision === 'wait-for-sibling') {
      await waitForSiblingReauth(staleToken);
    } else if (decision === 'reauth' && isSilentReauthRecoverable(payload)) {
      await startSilentReauth(invokeSilentReauth);
    } else {
      signOutAfterRefreshFailure(true);
    }
  };

  // A failed silent renewal does not mean the identity provider session is
  // gone: third-party cookie blocking, blocked popups, or an ended
  // OpenMetadata session all fail here while the provider would still sign
  // the user straight back in. Try one top-level redirect with prompt=none
  // before signing out; ReauthGuard bounds it to one attempt per tab per
  // cooldown and to one tab at a time.
  const handleRefreshFailed = async (payload: RefreshFailedPayload) => {
    if (isSigningOutRef.current) {
      return;
    }
    const invokeSilentReauth = authenticatorRef.current?.invokeSilentReauth;
    if (!invokeSilentReauth) {
      signOutAfterRefreshFailure(true);

      return;
    }
    if (isHandlingRefreshFailureRef.current) {
      return;
    }
    isHandlingRefreshFailureRef.current = true;
    handleStoreProtectedRedirectPath();
    const storedToken = await getOidcToken().catch(() => '');
    // A Sign-out click during the `await getOidcToken()` above started a
    // `/logout`. The entry guard only saw the flag before the await, so
    // re-check here: proceeding would fire a terminal navigation that
    // aborts the in-flight logout. Reset the handling flag so a future
    // failure (after the logout finishes) is not left parked.
    if (isSigningOutRef.current) {
      isHandlingRefreshFailureRef.current = false;

      return;
    }
    if (!storedToken) {
      // Signed out elsewhere (e.g. in another tab): nothing to re-establish.
      signOutAfterRefreshFailure(false);

      return;
    }
    await recoverRefreshFailure(storedToken, payload, invokeSilentReauth);
  };

  const getLoggedInUserDetails = async () => {
    setApplicationLoading(true);
    try {
      // Bug 1: on cold-load with an expired token, /loggedInUser 401s and
      // the AuthCoordinator's axios response interceptor drives a refresh.
      // Each authenticator registers its renewer from its own mount effect
      // (see the corresponding *Authenticator.tsx), so the coordinator has
      // a renewer as soon as the lazy authenticator mounts — no race with
      // the first 401. This catch just needs to make sure we don't swallow
      // the recovered response — the interceptor drains the queued request
      // itself and getLoggedInUser resolves normally on success.
      const res = await getLoggedInUser({ fields: userAPIQueryFields });
      if (res) {
        setCurrentUser(res);
        setIsAuthenticated(true);
        await hydrateAndResolveAppMode(res);
      } else {
        resetUserDetails();
      }
    } catch (error) {
      const err = error as AxiosError;
      const status = err.response?.status ?? 0;
      const url = err.config?.url ?? '';

      // A 401 the AuthCoordinator can silently refresh must propagate to its
      // axios response interceptor instead of being swallowed here — the old
      // unconditional `resetUserDetails()` bounced the user straight to
      // /signin on a cold-load expired token instead of ever attempting a
      // silent refresh (Bug 1). When that refresh fails, the queued request
      // rejects with RefreshFailedError: the coordinator's `refresh-failed`
      // handler owns the outcome (see the mount effect above), and resetting
      // here would clear the token and flash /signin under a silent
      // re-authentication it has already started.
      if (
        isRefreshableAuthError(status, url, err.response?.data) ||
        isRefreshFailedError(error)
      ) {
        throw error;
      }

      resetUserDetails();
      if (status !== 404) {
        showErrorToast(
          err,
          t('server.entity-fetch-error', {
            entity: t('label.logged-in-user-lowercase'),
          })
        );
      }
    } finally {
      setApplicationLoading(false);
    }
  };

  // Renewer registration for the AuthCoordinator lives in each authenticator's
  // own mount effect (BasicAuthAuthenticator, GenericAuthenticator,
  // OidcAuthenticator, MsalAuthenticator, OktaAuthenticator,
  // Auth0Authenticator). Doing it there — instead of via a parent-side effect
  // that reads authenticatorRef.current?.getRenewer — avoids a race: ref
  // changes don't schedule a re-render, so a parent-side effect keyed on the
  // ref can register late (or never, on some render paths). Each authenticator
  // knows exactly when its useImperativeHandle has run and owns the register/
  // unregister lifecycle for its own renewer.

  // Installs the coordinator's axios response interceptor and mirrors its
  // outcome into React state (auth-coordinator-refactor Task 12 — Bug 2 fix).
  // The coordinator owns 401 detection, the refresh call, cross-tab
  // coordination, and the same-tab proactive timer (previously duplicated
  // here via `pendingRequests`/`isRefreshDriverActive`/`startTokenExpiryTimer`/
  // a local `visibilitychange` listener — all deleted, including the hotfix
  // v2 visibility guard from #31819 which the coordinator's VisibilityWatcher
  // now handles more thoroughly). Without the `refreshed` subscription, a
  // silent refresh would update storage but never tell the router the user
  // was authenticated again, so a route guard reading stale `isAuthenticated`
  // kept bouncing to /signin even though the retried request had already
  // succeeded.
  //
  // `handleStoreProtectedRedirectPath` is passed as the third argument so it
  // fires the moment a 401 kicks off a refresh cycle — matching the timing
  // of the old inline interceptor. Without it, a user bounced to /signin
  // after a failed refresh loses their current URL and lands on the default
  // page after re-login instead of back where they were.
  useEffect(() => {
    // Full token lifecycle now lives in the AuthCoordinator singleton:
    // the axios 401 interceptor, the ProactiveTimer, the CrossTabLock,
    // and the VisibilityWatcher (tab-focus refresh with freshness gating)
    // all run inside `install()`. Origin/main is still on the pre-
    // AuthCoordinator inline shape (per-provider `tokenService.current`
    // + a document-level `visibilitychange` listener that duplicates the
    // coordinator's own path); on this branch that role transferred to
    // the coordinator so keeping the HEAD side.
    const disposeInterceptor = authCoordinator.install(
      axiosClient,
      isRefreshableAuthError,
      handleStoreProtectedRedirectPath
    );
    const offRefreshed = authCoordinator.on('refreshed', () => {
      setIsAuthenticated(true);
    });
    const offFailed = authCoordinator.on('refresh-failed', (payload) => {
      handleRefreshFailed(payload).catch(() =>
        signOutAfterRefreshFailure(true)
      );
    });

    return () => {
      disposeInterceptor();
      offRefreshed();
      offFailed();
    };
  }, []);

  const handleFailedLogin = () => {
    setIsSigningUp(false);
    setIsAuthenticated(false);
    setApplicationLoading(false);
    // A failed silent re-authentication returns here with the pre-redirect
    // token still stored. Clearing it stops a later cold load from trying the
    // same dead session again and tells tabs waiting on this one to give up.
    clearOidcToken();
    navigate(ROUTES.SIGNIN);
  };

  const handleSuccessfulLogin = useCallback(
    async (user: OidcUser) => {
      setApplicationLoading(true);
      setIsAuthenticated(true);
      // The proactive renewal timer is otherwise armed only by a completed
      // refresh, which would leave the first renewal to a request that 401s.
      authCoordinator.syncFromStoredToken().catch(() => undefined);
      const fields =
        authConfig?.provider === AuthProviderEnum.Basic
          ? userAPIQueryFields + ',' + isEmailVerifyField
          : userAPIQueryFields;
      try {
        const res = await getLoggedInUser({ fields });
        if (res) {
          // A server-driven login has already synced the profile, and the name it handed the
          // browser is the username, which must not become the display name.
          const userDetails = isServerDrivenLogin(
            clientType,
            authConfig?.provider
          )
            ? res
            : await checkIfUpdateRequired(
                res,
                prepareUserProfileFromClaims({
                  user,
                  jwtPrincipalClaims,
                  principalDomain: authorizerConfig?.principalDomain ?? '',
                  jwtPrincipalClaimsMapping,
                  clientType,
                })
              );
          setCurrentUser(userDetails);
          await hydrateAndResolveAppMode(userDetails);

          handledVerifiedUser();
        }
      } catch (error) {
        const err = error as AxiosError;
        if (err?.response?.status === 404) {
          if (authConfig?.enableSelfSignup) {
            setNewUserProfile(user.profile);
            setCurrentUser({} as User);
            setIsSigningUp(true);
            navigate(ROUTES.SIGNUP);
          } else {
            resetUserDetails();
            navigate(ROUTES.UNAUTHORISED);
            showErrorToast(err);
          }
        } else {
          // eslint-disable-next-line no-console
          console.error(err);
          showErrorToast(err);
          resetUserDetails();
          navigate(ROUTES.SIGNIN);
        }
      } finally {
        setApplicationLoading(false);
      }
    },
    [
      authConfig?.enableSelfSignup,
      authConfig?.provider,
      clientType,
      authorizerConfig?.principalDomain,
      jwtPrincipalClaims,
      jwtPrincipalClaimsMapping,
      setIsSigningUp,
      setIsAuthenticated,
      setApplicationLoading,
      setCurrentUser,
      setNewUserProfile,
    ]
  );

  const updateAuthInstance = async (
    configJson: AuthenticationConfiguration
  ) => {
    const { provider, ...otherConfigs } = configJson;
    if (provider === AuthProviderEnum.Azure) {
      const AzureBrowser = await import('@azure/msal-browser');
      const { PublicClientApplication } = AzureBrowser;
      const instance = new PublicClientApplication(
        otherConfigs as unknown as Configuration
      );

      // Need to initialize the instance before setting it
      await instance.initialize();

      setMsalInstance(instance);
    }
  };

  // The `drainPendingRequests` / `startTokenRefresh` helpers (and the
  // module-level `pendingRequests` / `isRefreshDriverActive` bindings) are
  // no longer needed on this branch — the AuthCoordinator's RefreshQueue
  // and CrossTabLock own the "coalesce concurrent 401s → one refresh →
  // retry queued requests" flow now, driven from `authCoordinator.install`
  // in the mount effect above. Dropped along with the response interceptor
  // that used to call `startTokenRefresh`.

  /**
   * Initialize the Axios request interceptor to attach Bearer tokens (and
   * the language/persona/domain headers) to every outgoing request. This
   * should be called only when security is enabled.
   *
   * The response side (401 detection + silent refresh) is no longer owned
   * here — it's installed once by the AuthCoordinator (see the mount effect
   * below), which also handles cross-tab coordination and the proactive
   * refresh timer.
   */
  const initializeAxiosInterceptors = async () => {
    // Axios Request interceptor to add Bearer tokens in Header
    if (requestInterceptor != null) {
      axiosClient.interceptors.request.eject(requestInterceptor);
    }

    requestInterceptor = axiosClient.interceptors.request.use(async function (
      config: InternalAxiosRequestConfig<unknown>
    ) {
      // Need to read token from local storage as it might have been updated with refresh
      const token: string = await getOidcToken();
      if (token) {
        if (config.headers) {
          config.headers['Authorization'] = `Bearer ${token}`;
        } else {
          config.headers = {
            Authorization: `Bearer ${token}`,
          } as AxiosRequestHeaders;
        }
      }

      if (config.method === 'patch' && config.headers) {
        config.headers['Content-type'] = 'application/json-patch+json';
      }

      return withLanguageHeader(
        withActivePersonaHeader(withDomainFilter(config))
      );
    });
    // The old response interceptor (401 → queue + drive one refresh with a
    // cross-tab localStorage flag) is gone on this branch — that role
    // transferred to `authCoordinator.install()` above, which owns the
    // 401 interceptor, the pending-request queue, and the CrossTabLock
    // that coalesces concurrent refreshes across tabs. Origin/main is
    // still on that pre-coordinator shape (see the parallel edit in the
    // useEffect block earlier in this file); dropping its block here so
    // the two paths don't fight each other.
  };

  type AuthConfigResponse = NonNullable<
    Awaited<ReturnType<typeof fetchAuthenticationConfig>>
  >;
  type AuthorizerConfigResponse = Awaited<
    ReturnType<typeof fetchAuthorizerConfig>
  >;

  // Signed-in session: load the user unless this is the SSO callback route.
  const resumeSignedInSession = async () => {
    const entryLocation = locationRef.current;
    const oidcToken = await getOidcToken();
    if (!oidcToken) {
      handleStoreProtectedRedirectPath(entryLocation);
      setApplicationLoading(false);

      return;
    }

    // Get the user details if a token is present, unless this is a login
    // callback: the callback loads the user itself once it has stored the
    // fresh token, and fetching with a token left over from before a silent
    // re-authentication would 401 into a refresh that races it.
    if (
      ![ROUTES.AUTH_CALLBACK, ROUTES.CALLBACK, ROUTES.SILENT_CALLBACK].some(
        (route) => route === location.pathname
      )
    ) {
      // Fire-and-forget: `getLoggedInUserDetails` now re-throws a
      // refreshable 401 (Task 13 — Bug 1 fix) so the AuthCoordinator's
      // axios response interceptor can retry it. Before that change
      // this call could never reject; now that it can, the rejection
      // needs a handler here or it surfaces as an uncaught promise.
      // If the interceptor's own refresh attempt ultimately fails, the
      // coordinator's `refresh-failed` subscription (mount effect
      // above) already drives `resetUserDetails(true)` — this catch
      // only silences the otherwise-unhandled rejection.
      getLoggedInUserDetails().catch(() => undefined);
    }
  };

  const applySupportedAuthConfig = async (
    authConfig: AuthConfigResponse,
    authorizerConfig: AuthorizerConfigResponse
  ) => {
    // Validate against the RAW server response, not the transformed
    // configJson. `getAuthConfig` reshapes into per-SDK payloads —
    // Azure/Basic nest fields under `auth.*`, Okta renames
    // `authority` → `issuer`, several providers omit `providerName`
    // — so validating the transformed shape falsely reported every
    // Azure/Auth0 config as broken (fields "missing" that were only
    // nested-away). REQUIRED_FIELDS_BY_PROVIDER lists the fields the
    // /system/config/auth public endpoint actually exposes, which is
    // what `authConfig` is.
    const validation = validateAuthFieldsDetailed(
      authConfig as AuthenticationConfigurationWithScope
    );
    const configJson = getAuthConfig(authConfig);
    setHasValidConfig(validation.valid);
    if (!validation.valid) {
      // Surface the misconfiguration with a toast — the SPA still
      // proceeds to render whatever the current provider allows so
      // the admin isn't locked out of the shell entirely (per
      // conductor review). Any downstream SDK failure with the
      // empty fields surfaces its own error.
      const missing = validation.errors.map((error) => error.field).join(', ');
      showErrorToast(
        t('message.auth-configuration-missing-fields', {
          fields: missing,
        })
      );
    }
    setJwtPrincipalClaims(authConfig.jwtPrincipalClaims);
    setJwtPrincipalClaimsMapping(authConfig.jwtPrincipalClaimsMapping);
    setAuthConfig(configJson);
    setAuthorizerConfig(authorizerConfig);
    // RDF enabled status is already set from system config in App.tsx.
    //
    // Gate the SDK-instance wiring on validation.valid: MSAL's
    // PublicClientApplication.initialize() rejects an empty
    // clientId, and setMsalInstance never runs, leaving
    // isConfigLoading true forever — the whole shell sits on
    // <Loader /> instead of falling through to SignInPage like the
    // other providers do. Skip the SDK boot when required fields
    // are missing so Azure matches Basic/LDAP/OIDC/Auth0/Okta:
    // toast fires, SignInPage renders, admin can retry after the
    // config is fixed on the server.
    if (validation.valid) {
      updateAuthInstance(configJson);
    }
    await resumeSignedInSession();
  };

  const fetchAuthConfig = async () => {
    try {
      const [authConfig, authorizerConfig] = await Promise.all([
        fetchAuthenticationConfig(),
        fetchAuthorizerConfig(),
      ]);
      if (isNil(authConfig)) {
        setApplicationLoading(false);
        showErrorToast(t('message.auth-configuration-missing'));

        return;
      }

      const provider = authConfig.provider;
      // show an error toast if provider is null or not supported
      if (!provider || !Object.values(AuthProviderEnum).includes(provider)) {
        // provider is either null or not supported
        setApplicationLoading(false);
        showErrorToast(
          t('message.configured-sso-provider-is-not-supported', {
            provider: authConfig?.provider,
          })
        );

        return;
      }

      await applySupportedAuthConfig(authConfig, authorizerConfig);
    } catch (error) {
      setApplicationLoading(false);
      showErrorToast(
        error as AxiosError,
        t('server.entity-fetch-error', {
          entity: t('label.auth-config-lowercase-plural'),
        })
      );
    }
  };

  const getAuth0ProviderConfig = () => ({
    clientId: authConfig?.clientId?.toString() ?? '',
    domain: authConfig?.authority?.toString() ?? '',
    redirectUri: authConfig?.callbackUrl?.toString() ?? '',
  });

  // Extracted so `renderAuthenticatorForProvider` stays under the
  // sonarjs/cyclomatic-complexity threshold: the Azure branch's two
  // nested guards (msalInstance / hasValidConfig) each contribute a +1
  // that pushed the parent function over 10.
  const renderAzureAuthenticator = (childElement: ReactNode) => {
    if (msalInstance) {
      return (
        <LazyMsalProviderWrapper instance={msalInstance}>
          <LazyMsalAuthenticator ref={authenticatorRef}>
            {childElement}
          </LazyMsalAuthenticator>
        </LazyMsalProviderWrapper>
      );
    }

    // No msalInstance because the config validator flagged fields
    // missing and updateAuthInstance was skipped. Render children
    // (SignInPage / AppRouter) directly so the shell isn't locked
    // to Loader with an unrecoverable state.
    if (!hasValidConfig) {
      return <Fragment>{childElement}</Fragment>;
    }

    return <Loader fullScreen />;
  };

  const renderAuthenticatorForProvider = (childElement: ReactNode) => {
    switch (authConfig?.provider) {
      case AuthProviderEnum.LDAP:
      case AuthProviderEnum.Basic: {
        return (
          <LazyBasicAuthProviderWrapper>
            <LazyBasicAuthAuthenticator ref={authenticatorRef}>
              {childElement}
            </LazyBasicAuthAuthenticator>
          </LazyBasicAuthProviderWrapper>
        );
      }
      case AuthProviderEnum.Auth0: {
        const { clientId, domain, redirectUri } = getAuth0ProviderConfig();

        return (
          <LazyAuth0ProviderWrapper
            useRefreshTokens
            cacheLocation="memory"
            clientId={clientId}
            domain={domain}
            redirectUri={redirectUri}>
            <LazyAuth0Authenticator ref={authenticatorRef}>
              {childElement}
            </LazyAuth0Authenticator>
          </LazyAuth0ProviderWrapper>
        );
      }
      case AuthProviderEnum.Okta: {
        return (
          <LazyOktaAuthProviderWrapper>
            <LazyOktaAuthenticator ref={authenticatorRef}>
              {childElement}
            </LazyOktaAuthenticator>
          </LazyOktaAuthProviderWrapper>
        );
      }
      case AuthProviderEnum.Google:
      case AuthProviderEnum.CustomOidc:
      case AuthProviderEnum.AwsCognito: {
        return (
          <LazyOidcAuthenticator
            childComponentType={childComponentType}
            ref={authenticatorRef}
            userConfig={userConfig}>
            {childElement}
          </LazyOidcAuthenticator>
        );
      }
      case AuthProviderEnum.Azure: {
        return renderAzureAuthenticator(childElement);
      }
      default: {
        return null;
      }
    }
  };

  const getProtectedApp = () => {
    // Show loader if application is loading or authenticating
    const childElement =
      isApplicationLoading || isAuthenticating ? (
        <Loader fullScreen />
      ) : (
        children
      );

    // Handling for SAML moved to GenericAuthenticator
    if (isServerDrivenLogin(clientType, authConfig?.provider)) {
      return (
        <LazyGenericAuthenticator ref={authenticatorRef}>
          {childElement}
        </LazyGenericAuthenticator>
      );
    }

    return renderAuthenticatorForProvider(childElement);
  };

  useEffect(() => {
    fetchAuthConfig();
    initializeAxiosInterceptors();
  }, []);

  const contextValues = useMemo(() => {
    return {
      onLoginHandler,
      onLogoutHandler,
      handleSuccessfulLogin,
      handleFailedLogin,
      handleSuccessfulLogout: resetUserDetails,
      updateAxiosInterceptors: initializeAxiosInterceptors,
    };
  }, [
    onLoginHandler,
    onLogoutHandler,
    handleSuccessfulLogin,
    handleFailedLogin,
    resetUserDetails,
    initializeAxiosInterceptors,
  ]);

  const isConfigLoading =
    !authConfig ||
    (authConfig.provider === AuthProviderEnum.Azure &&
      hasValidConfig &&
      !msalInstance);

  return (
    <AuthContext.Provider value={contextValues}>
      {isConfigLoading ? <Loader fullScreen /> : getProtectedApp()}
    </AuthContext.Provider>
  );
};

export default AuthProvider;

export const useAuthProvider = () => {
  return useContext(AuthContext);
};
