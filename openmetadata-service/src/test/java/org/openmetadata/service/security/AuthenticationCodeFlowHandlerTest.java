package org.openmetadata.service.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.ADMIN_ROLE;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.token.BearerAccessToken;
import com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.AuthenticationException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.session.SessionService;
import org.openmetadata.service.security.session.UserSession;
import org.openmetadata.service.util.RestUtil.PutResponse;
import org.pac4j.core.exception.TechnicalException;
import org.pac4j.oidc.client.OidcClient;
import org.pac4j.oidc.config.OidcConfiguration;
import org.pac4j.oidc.credentials.OidcCredentials;
import org.pac4j.oidc.metadata.IOidcOpMetadataResolver;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuthenticationCodeFlowHandlerTest {

  private static final String TEST_SERVER_URL = "https://om.test";
  private static final String MCP_CALLBACK = "/mcp/callback";

  @Mock private SessionService sessionService;
  @Mock private HttpServletRequest request;
  @Mock private HttpServletResponse response;
  @Mock private OidcClient oidcClient;
  @Mock private OidcConfiguration oidcConfiguration;

  private CaptureServletOutputStream captureOutputStream;

  @BeforeEach
  void setUp() throws IOException {
    captureOutputStream = new CaptureServletOutputStream();
    when(response.getOutputStream()).thenReturn(captureOutputStream);
    AuthenticationCodeFlowHandler.setMcpStateChecker(null);
    AuthenticationCodeFlowHandler.setMcpPendingStatePersister(null);
  }

  @AfterEach
  void tearDown() {
    AuthenticationCodeFlowHandler.setMcpStateChecker(null);
    AuthenticationCodeFlowHandler.setMcpPendingStatePersister(null);
  }

  @Test
  void getErrorMessage_setsStatus500AndWritesErrorBody() throws IOException {
    Exception error = new TechnicalException("Something went wrong");

    AuthenticationCodeFlowHandler.getErrorMessage(response, error);

    verify(response).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    String body = captureOutputStream.getCapturedOutput();
    assertTrue(body.contains("Something went wrong"));
  }

  @Test
  void getErrorMessage_handlesNullMessage() throws IOException {
    Exception error = new TechnicalException((String) null);

    AuthenticationCodeFlowHandler.getErrorMessage(response, error);

    verify(response).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
  }

  @Test
  void handleCallback_noPendingSession_redirectsToSignin() throws Exception {
    when(sessionService.getPendingSession(request, response)).thenReturn(Optional.empty());

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);
    setField(handler, "serverUrl", TEST_SERVER_URL);

    handler.handleCallback(request, response);

    verify(response).sendRedirect(TEST_SERVER_URL + "/signin");
    verify(response, never()).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
  }

  @Test
  void handleCallback_silentAuthError_redirectsToSignin() throws Exception {
    UserSession pendingSession =
        UserSession.builder().id("pending-session").state("state-abc").build();
    when(sessionService.getPendingSession(request, response))
        .thenReturn(Optional.of(pendingSession));
    when(oidcClient.getCallbackUrl()).thenReturn(TEST_SERVER_URL + "/callback");
    when(request.getParameterMap())
        .thenReturn(
            Map.of(
                "state", new String[] {"state-abc"},
                "error", new String[] {"login_required"},
                "error_description",
                    new String[] {
                      "The client specified not to prompt, but the user is not logged in."
                    }));

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);
    setField(handler, "serverUrl", TEST_SERVER_URL);

    handler.handleCallback(request, response);

    verify(response).sendRedirect(TEST_SERVER_URL + "/signin");
    verify(response, never()).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
  }

  @Test
  void handleCallback_nonSilentAuthError_writesErrorResponse() throws Exception {
    UserSession pendingSession =
        UserSession.builder().id("pending-session").state("state-abc").build();
    when(sessionService.getPendingSession(request, response))
        .thenReturn(Optional.of(pendingSession));
    when(oidcClient.getCallbackUrl()).thenReturn(TEST_SERVER_URL + "/callback");
    when(request.getParameterMap())
        .thenReturn(
            Map.of(
                "state", new String[] {"state-abc"},
                "error", new String[] {"server_error"}));

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);
    setField(handler, "serverUrl", TEST_SERVER_URL);

    handler.handleCallback(request, response);

    verify(response).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    String body = captureOutputStream.getCapturedOutput();
    assertTrue(body.contains("Bad authentication response"));
    verify(response, never()).sendRedirect(anyString());
  }

  @Test
  void validateStateIfRequired_mismatchedStates_throwsTechnicalException() throws Exception {
    when(oidcClient.getConfiguration()).thenReturn(oidcConfiguration);
    when(oidcConfiguration.isWithState()).thenReturn(true);

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);

    UserSession pendingSession =
        UserSession.builder().id("test-session").state("expected-state-abc").build();

    com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse successResponse =
        new com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse(
            java.net.URI.create("https://example.com/callback"),
            new com.nimbusds.oauth2.sdk.AuthorizationCode("test-code"),
            null,
            null,
            new com.nimbusds.oauth2.sdk.id.State("different-state-xyz"),
            null,
            null);

    Method validateMethod =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "validateStateIfRequired",
            UserSession.class,
            HttpServletResponse.class,
            com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse.class);
    validateMethod.setAccessible(true);

    TechnicalException thrown =
        assertThrows(
            TechnicalException.class,
            () -> {
              try {
                validateMethod.invoke(handler, pendingSession, response, successResponse);
              } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
              }
            });

    assertEquals(
        "State parameter is different from the one sent in authentication request.",
        thrown.getMessage());
  }

  @Test
  void validateStateIfRequired_matchingStates_doesNotThrow() throws Exception {
    when(oidcClient.getConfiguration()).thenReturn(oidcConfiguration);
    when(oidcConfiguration.isWithState()).thenReturn(true);

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);

    UserSession pendingSession =
        UserSession.builder().id("test-session").state("matching-state").build();

    com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse successResponse =
        new com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse(
            java.net.URI.create("https://example.com/callback"),
            new com.nimbusds.oauth2.sdk.AuthorizationCode("test-code"),
            null,
            null,
            new com.nimbusds.oauth2.sdk.id.State("matching-state"),
            null,
            null);

    Method validateMethod =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "validateStateIfRequired",
            UserSession.class,
            HttpServletResponse.class,
            com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse.class);
    validateMethod.setAccessible(true);

    validateMethod.invoke(handler, pendingSession, response, successResponse);
  }

  @Test
  void validateStateIfRequired_stateDisabled_doesNotThrow() throws Exception {
    when(oidcClient.getConfiguration()).thenReturn(oidcConfiguration);
    when(oidcConfiguration.isWithState()).thenReturn(false);

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);

    UserSession pendingSession =
        UserSession.builder().id("test-session").state("some-state").build();

    com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse successResponse =
        new com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse(
            java.net.URI.create("https://example.com/callback"),
            new com.nimbusds.oauth2.sdk.AuthorizationCode("test-code"),
            null,
            null,
            new com.nimbusds.oauth2.sdk.id.State("different-state"),
            null,
            null);

    Method validateMethod =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "validateStateIfRequired",
            UserSession.class,
            HttpServletResponse.class,
            com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse.class);
    validateMethod.setAccessible(true);

    validateMethod.invoke(handler, pendingSession, response, successResponse);
  }

  @Test
  void validateStateIfRequired_blankStateInSession_throwsTechnicalException() throws Exception {
    when(oidcClient.getConfiguration()).thenReturn(oidcConfiguration);
    when(oidcConfiguration.isWithState()).thenReturn(true);

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);

    UserSession pendingSession = UserSession.builder().id("test-session").state("").build();

    com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse successResponse =
        new com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse(
            java.net.URI.create("https://example.com/callback"),
            new com.nimbusds.oauth2.sdk.AuthorizationCode("test-code"),
            null,
            null,
            new com.nimbusds.oauth2.sdk.id.State("attacker-state"),
            null,
            null);

    Method validateMethod =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "validateStateIfRequired",
            UserSession.class,
            HttpServletResponse.class,
            com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse.class);
    validateMethod.setAccessible(true);

    TechnicalException thrown =
        assertThrows(
            TechnicalException.class,
            () -> {
              try {
                validateMethod.invoke(handler, pendingSession, response, successResponse);
              } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
              }
            });

    assertTrue(thrown.getMessage().contains("Missing state parameter"));
  }

  @Test
  void isMcpState_returnsFalse_whenCheckerIsNull() {
    AuthenticationCodeFlowHandler.setMcpStateChecker(null);

    assertFalse(AuthenticationCodeFlowHandler.isMcpState("some-state"));
  }

  @Test
  void isMcpState_returnsFalse_whenStateIsNull() {
    AuthenticationCodeFlowHandler.setMcpStateChecker(s -> true);

    assertFalse(AuthenticationCodeFlowHandler.isMcpState(null));
  }

  @Test
  void isMcpState_returnsTrue_whenCheckerReturnsTrue() {
    AuthenticationCodeFlowHandler.setMcpStateChecker(s -> s.startsWith("mcp-"));

    assertTrue(AuthenticationCodeFlowHandler.isMcpState("mcp-abc123"));
  }

  @Test
  void isMcpState_returnsFalse_whenCheckerReturnsFalse() {
    AuthenticationCodeFlowHandler.setMcpStateChecker(s -> s.startsWith("mcp-"));

    assertFalse(AuthenticationCodeFlowHandler.isMcpState("regular-state"));
  }

  @Test
  void isMcpState_returnsFalse_whenCheckerThrowsException() {
    AuthenticationCodeFlowHandler.setMcpStateChecker(
        s -> {
          throw new RuntimeException("checker failed");
        });

    assertFalse(AuthenticationCodeFlowHandler.isMcpState("some-state"));
  }

  @Test
  void validatePrincipalClaimsMapping_throwsWhenMissingUsername() {
    java.util.Map<String, String> mapping = new java.util.HashMap<>();
    mapping.put("email", "mail");

    assertThrows(
        IllegalArgumentException.class,
        () -> AuthenticationCodeFlowHandler.validatePrincipalClaimsMapping(mapping));
  }

  @Test
  void validatePrincipalClaimsMapping_throwsWhenMissingEmail() {
    java.util.Map<String, String> mapping = new java.util.HashMap<>();
    mapping.put("username", "preferred_username");

    assertThrows(
        IllegalArgumentException.class,
        () -> AuthenticationCodeFlowHandler.validatePrincipalClaimsMapping(mapping));
  }

  @Test
  void validatePrincipalClaimsMapping_allowsEmptyMapping() {
    AuthenticationCodeFlowHandler.validatePrincipalClaimsMapping(java.util.Collections.emptyMap());
  }

  @Test
  void validatePrincipalClaimsMapping_allowsValidMapping() {
    java.util.Map<String, String> mapping = new java.util.HashMap<>();
    mapping.put("username", "preferred_username");
    mapping.put("email", "mail");

    AuthenticationCodeFlowHandler.validatePrincipalClaimsMapping(mapping);
  }

  @Test
  void isJWT_returnsTrueForThreePartToken() {
    assertTrue(AuthenticationCodeFlowHandler.isJWT("header.payload.signature"));
  }

  @Test
  void isJWT_returnsFalseForTwoPartToken() {
    assertFalse(AuthenticationCodeFlowHandler.isJWT("header.payload"));
  }

  @Test
  void isJWT_returnsFalseForPlainString() {
    assertFalse(AuthenticationCodeFlowHandler.isJWT("not-a-jwt"));
  }

  @Test
  void getOrCreateOidcUser_selfSignup_persistsMappedEmailNotDerivedFromUsername() throws Exception {
    AuthenticationCodeFlowHandler handler = createSelfSignupHandler(null);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubUserNotFoundAndEchoCreate(mockedEntity);

      User created =
          invokeGetOrCreateOidcUser(handler, "shortid", "firstname.lastname@example.com");

      assertEquals("shortid", created.getName());
      assertEquals("firstname.lastname@example.com", created.getEmail());
    }
  }

  @Test
  void getOrCreateOidcUser_selfSignup_preservesEmailWhenUsernameMatchesLocalPart()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createSelfSignupHandler(null);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubUserNotFoundAndEchoCreate(mockedEntity);

      User created = invokeGetOrCreateOidcUser(handler, "john.doe", "john.doe@example.com");

      assertEquals("john.doe", created.getName());
      assertEquals("john.doe@example.com", created.getEmail());
    }
  }

  @Test
  void getOrCreateOidcUser_selfSignup_allowsConfiguredDomainAndPersistsMappedEmail()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createSelfSignupHandler(Set.of("example.com"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubUserNotFoundAndEchoCreate(mockedEntity);

      User created =
          invokeGetOrCreateOidcUser(handler, "shortid", "firstname.lastname@example.com");

      assertEquals("shortid", created.getName());
      assertEquals("firstname.lastname@example.com", created.getEmail());
    }
  }

  @Test
  void getOrCreateOidcUser_selfSignup_rejectsDisallowedEmailDomain() throws Exception {
    AuthenticationCodeFlowHandler handler = createSelfSignupHandler(Set.of("allowed.com"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubUserNotFoundAndEchoCreate(mockedEntity);

      AuthenticationException thrown =
          assertThrows(
              AuthenticationException.class,
              () ->
                  invokeGetOrCreateOidcUser(handler, "shortid", "firstname.lastname@example.com"));

      assertTrue(thrown.getMessage().contains("example.com"));
    }
  }

  @Test
  void requireRedirectUri_allowsConfiguredBrowserExtensionRedirect() throws Exception {
    String extensionRedirect = "https://ndjnpiadedlmgddlpeklbnobebkpkdgb.chromiumapp.org/auth0";
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler("https://app.example.com", "", List.of(extensionRedirect));

    assertEquals(extensionRedirect, invokeRequireRedirectUri(handler, extensionRedirect));
  }

  @Test
  void requireRedirectUri_rejectsUnconfiguredBrowserExtensionRedirect() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler("https://app.example.com", "", List.of());

    IllegalArgumentException thrown =
        assertThrows(
            IllegalArgumentException.class,
            () -> invokeRequireRedirectUri(handler, "https://evil.chromiumapp.org/auth0"));

    assertEquals("Redirect URI must exactly match a trusted redirect URI", thrown.getMessage());
  }

  private AuthenticationCodeFlowHandler createRedirectHandler(
      String serverUrl, String callbackUrl, List<String> additionalTrustedRedirectUris)
      throws Exception {
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getCallbackUrl()).thenReturn(callbackUrl);
    when(authConfig.getAdditionalTrustedRedirectUris()).thenReturn(additionalTrustedRedirectUris);

    AuthenticationCodeFlowHandler handler =
        (AuthenticationCodeFlowHandler)
            getUnsafe().allocateInstance(AuthenticationCodeFlowHandler.class);
    setField(handler, "authenticationConfiguration", authConfig);
    setField(handler, "serverUrl", serverUrl);
    return handler;
  }

  private String invokeRequireRedirectUri(AuthenticationCodeFlowHandler handler, String redirectUri)
      throws Exception {
    Method method =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod("requireRedirectUri", String.class);
    method.setAccessible(true);
    String result;
    try {
      result = (String) method.invoke(handler, redirectUri);
    } catch (InvocationTargetException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw e;
    }
    return result;
  }

  private AuthenticationCodeFlowHandler createSelfSignupHandler(Set<String> allowedDomains)
      throws Exception {
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getEnableSelfSignup()).thenReturn(true);

    AuthorizerConfiguration authzConfig = mock(AuthorizerConfiguration.class);
    when(authzConfig.getAdminPrincipals()).thenReturn(Set.of());
    when(authzConfig.getAllowedEmailRegistrationDomains()).thenReturn(allowedDomains);
    when(authzConfig.getDefaultOAuthRole()).thenReturn(null);

    sun.misc.Unsafe unsafe = getUnsafe();
    AuthenticationCodeFlowHandler handler =
        (AuthenticationCodeFlowHandler)
            unsafe.allocateInstance(AuthenticationCodeFlowHandler.class);
    setField(handler, "authenticationConfiguration", authConfig);
    setField(handler, "authorizerConfiguration", authzConfig);
    return handler;
  }

  private void stubUserNotFoundAndEchoCreate(MockedStatic<Entity> mockedEntity) {
    UserRepository userRepository = mock(UserRepository.class);
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    CollectionDAO.ChangeEventDAO changeEventDAO = mock(CollectionDAO.ChangeEventDAO.class);

    mockedEntity
        .when(
            () ->
                Entity.getEntityByName(
                    eq(Entity.USER), anyString(), anyString(), any(Include.class)))
        .thenThrow(new EntityNotFoundException("user not found"));
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
    mockedEntity.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

    when(collectionDAO.changeEventDAO()).thenReturn(changeEventDAO);
    when(userRepository.findByNameOrNull(any(), any())).thenReturn(null);
    when(userRepository.createOrUpdate(eq(null), any(User.class), any()))
        .thenAnswer(
            invocation ->
                new PutResponse<>(
                    Response.Status.CREATED,
                    invocation.getArgument(1, User.class),
                    EventType.ENTITY_CREATED));
  }

  private User invokeGetOrCreateOidcUser(
      AuthenticationCodeFlowHandler handler, String userName, String email) throws Exception {
    Method method =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "getOrCreateOidcUser", String.class, String.class, Map.class);
    method.setAccessible(true);
    User result;
    try {
      result = (User) method.invoke(handler, userName, email, new HashMap<String, Object>());
    } catch (InvocationTargetException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw e;
    }
    return result;
  }

  @Test
  void handleLogin_mcpFlow_skipsActiveSessionShortcut() throws Exception {
    stubOidcConfigForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + MCP_CALLBACK);

    createLoginHandler().handleLogin(request, response);

    // MCP must always run the full OIDC round-trip so the id_token is provider-issued; taking the
    // active-session shortcut would mint an OpenMetadata JWT and fail the MCP issuer check.
    verify(sessionService, never()).getActiveSession(any(), any());
  }

  @Test
  void handleLogin_webFlow_stillUsesActiveSessionShortcut() throws Exception {
    stubOidcConfigForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + "/auth/callback");
    when(sessionService.getActiveSession(request, response)).thenReturn(Optional.empty());

    createLoginHandler().handleLogin(request, response);

    verify(sessionService).getActiveSession(request, response);
  }

  @Test
  void handleLogin_mcpFlow_persistsPendingStateBeforeProviderRedirect() throws Exception {
    stubOidcConfigForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + MCP_CALLBACK);

    Map<String, String> persisted = new HashMap<>();
    AtomicBoolean redirectAlreadySent = new AtomicBoolean(false);
    AuthenticationCodeFlowHandler.setMcpPendingStatePersister(
        (req, state, nonce, codeVerifier) -> {
          redirectAlreadySent.set(
              mockingDetails(response).getInvocations().stream()
                  .anyMatch(invocation -> "sendRedirect".equals(invocation.getMethod().getName())));
          persisted.put("state", state);
          persisted.put("nonce", nonce);
          persisted.put("codeVerifier", codeVerifier);
        });

    createLoginHandler().handleLogin(request, response);

    assertFalse(persisted.isEmpty(), "persister must run for the MCP flow");
    assertNotNull(persisted.get("state"), "state must be linked to the pending MCP request");
    assertNotNull(persisted.get("nonce"));
    assertNotNull(persisted.get("codeVerifier"));
    assertFalse(
        redirectAlreadySent.get(),
        "state must be persisted BEFORE the provider redirect, otherwise a fast round-trip "
            + "can return to /callback before the state is resolvable");
  }

  @Test
  void handleLogin_webFlow_doesNotPersistMcpPendingState() throws Exception {
    stubOidcConfigForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + "/auth/callback");
    when(sessionService.getActiveSession(request, response)).thenReturn(Optional.empty());

    AtomicBoolean persisterCalled = new AtomicBoolean(false);
    AuthenticationCodeFlowHandler.setMcpPendingStatePersister(
        (req, state, nonce, codeVerifier) -> persisterCalled.set(true));

    createLoginHandler().handleLogin(request, response);

    assertFalse(persisterCalled.get(), "web login must not touch MCP pending state");
  }

  @Test
  void handleLogin_mcpFlow_withNoPersisterRegistered_doesNotThrow() throws Exception {
    stubOidcConfigForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + MCP_CALLBACK);
    AuthenticationCodeFlowHandler.setMcpPendingStatePersister(null);

    AuthenticationCodeFlowHandler handler = createLoginHandler();

    assertDoesNotThrow(() -> handler.handleLogin(request, response));
  }

  @Test
  void normalizeMaxAge_treatsBlankAsUnsetAndKeepsZero() {
    assertNull(AuthenticationCodeFlowHandler.normalizeMaxAge(null));
    assertNull(AuthenticationCodeFlowHandler.normalizeMaxAge("  "));
    assertEquals("0", AuthenticationCodeFlowHandler.normalizeMaxAge(" 0 "));
    assertEquals("3600", AuthenticationCodeFlowHandler.normalizeMaxAge(" 3600 "));
  }

  @Test
  void normalizePrompt_treatsBlankAndNoneAsUnset() {
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt(null));
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt(" "));
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt("none"));
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt(" NONE "));
    assertEquals("login", AuthenticationCodeFlowHandler.normalizePrompt(" login "));
  }

  @ParameterizedTest
  @ValueSource(strings = {MCP_CALLBACK, "/auth/callback"})
  void handleLogin_configuredPromptNone_isNotSentButMaxAgeZeroIs(String redirectPath)
      throws Exception {
    stubOidcConfigForLogin();
    stubProviderMetadataForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + redirectPath);
    when(sessionService.getActiveSession(request, response)).thenReturn(Optional.empty());
    AuthenticationCodeFlowHandler handler = createLoginHandler();
    handler.readPromptAndMaxAge(new OidcClientConfig().withPrompt("none").withMaxAge("0"));

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertFalse(location.contains("prompt="), location);
    assertTrue(location.contains("max_age=0"), location);
  }

  @Test
  void handleLogin_sendsAConfiguredPromptAndPositiveMaxAge() throws Exception {
    stubOidcConfigForLogin();
    stubProviderMetadataForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + "/auth/callback");
    when(sessionService.getActiveSession(request, response)).thenReturn(Optional.empty());
    AuthenticationCodeFlowHandler handler = createLoginHandler();
    handler.readPromptAndMaxAge(new OidcClientConfig().withPrompt(" login ").withMaxAge(" 3600 "));

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertTrue(location.contains("prompt=login"), location);
    assertTrue(location.contains("max_age=3600"), location);
  }

  @Test
  void isMcpRedirectUri_matchesOnlyTheMcpCallback() throws Exception {
    AuthenticationCodeFlowHandler handler = createLoginHandler();
    Method method =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod("isMcpRedirectUri", String.class);
    method.setAccessible(true);

    // Drives the handleCallback gate that decides whether provider credentials are handed to MCP.
    assertTrue((Boolean) method.invoke(handler, TEST_SERVER_URL + MCP_CALLBACK));
    assertFalse((Boolean) method.invoke(handler, TEST_SERVER_URL + "/auth/callback"));
    assertFalse((Boolean) method.invoke(handler, "https://evil.example.com" + MCP_CALLBACK));
    assertFalse((Boolean) method.invoke(handler, (Object) null));
  }

  @Test
  void resolveProviderMetadata_initializesResolverAndReturnsLoadedMetadata() throws Exception {
    IOidcOpMetadataResolver resolver = mock(IOidcOpMetadataResolver.class);
    OIDCProviderMetadata metadata = mock(OIDCProviderMetadata.class);
    when(oidcConfiguration.getOpMetadataResolver()).thenReturn(resolver);
    when(resolver.load()).thenReturn(metadata);

    Method method =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "resolveProviderMetadata", OidcConfiguration.class);
    method.setAccessible(true);

    Object result = method.invoke(null, oidcConfiguration);

    // pac4j 6 removed getProviderMetadata(); the helper must initialize the resolver, then load().
    assertEquals(metadata, result);
    verify(oidcConfiguration).ensuresMetadataResolverInitialized();
    verify(resolver).load();
  }

  private void stubOidcConfigForLogin() {
    when(oidcClient.getConfiguration()).thenReturn(oidcConfiguration);
    when(oidcClient.getCallbackUrl()).thenReturn(TEST_SERVER_URL + "/callback");
    when(oidcConfiguration.getScope()).thenReturn("openid email profile");
    when(oidcConfiguration.getResponseType()).thenReturn("code");
    when(oidcConfiguration.getCustomParams()).thenReturn(new HashMap<>());
    when(oidcConfiguration.getClientId()).thenReturn("test-client-id");
    when(oidcConfiguration.isWithState()).thenReturn(true);
    when(oidcConfiguration.isUseNonce()).thenReturn(true);
    when(oidcConfiguration.isDisablePkce()).thenReturn(false);
  }

  private void stubProviderMetadataForLogin() {
    IOidcOpMetadataResolver resolver = mock(IOidcOpMetadataResolver.class);
    OIDCProviderMetadata metadata = mock(OIDCProviderMetadata.class);
    when(oidcConfiguration.getOpMetadataResolver()).thenReturn(resolver);
    when(resolver.load()).thenReturn(metadata);
    when(metadata.getAuthorizationEndpointURI())
        .thenReturn(URI.create("https://idp.example.com/authorize"));
  }

  private String capturedLoginRedirect() throws IOException {
    ArgumentCaptor<String> location = ArgumentCaptor.forClass(String.class);
    verify(response).sendRedirect(location.capture());
    return location.getValue();
  }

  /** Handler wired up far enough to drive handleLogin() through state generation. */
  private AuthenticationCodeFlowHandler createLoginHandler() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getCallbackUrl()).thenReturn(TEST_SERVER_URL + "/callback");
    when(authConfig.getProvider()).thenReturn(AuthProvider.GOOGLE);
    setField(handler, "serverUrl", TEST_SERVER_URL);
    setField(handler, "authenticationConfiguration", authConfig);
    return handler;
  }

  /**
   * Allocates an AuthenticationCodeFlowHandler without invoking its constructor (which requires a
   * real OIDC provider for discovery), then injects the mocked collaborators via reflection.
   */

  // Regression coverage for issue #32960: the callback mints an OpenMetadata token
  // carrying OpenMetadata's own roles, so unless the provider's roles are applied here they are
  // never seen again and the downstream sync just compares the database against itself.

  @Test
  void syncRolesFromProvider_assignsProviderRolesToTheUser() throws Exception {
    User user = userWithRoles("alice");
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository, "DataSteward");

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(true), user, claims("roles", List.of("DataSteward")));
    }

    assertEquals(List.of("DataSteward"), roleNames(user));
  }

  @Test
  void syncRolesFromProvider_revokesRolesWhenProviderSendsAnEmptyClaim() throws Exception {
    User user = userWithRoles("alice", "DataSteward");
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository);

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(true), user, claims("roles", List.of()));

      verify(userRepository).patch(eq(null), eq(user.getId()), eq("alice"), any());
    }

    assertEquals(List.of(), roleNames(user));
  }

  @Test
  void syncRolesFromProvider_replacesStaleRolesWhenTheProviderChangesThem() throws Exception {
    User user = userWithRoles("alice", "DataSteward");
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository, "DataConsumer");

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(true), user, claims("roles", List.of("DataConsumer")));
    }

    assertEquals(List.of("DataConsumer"), roleNames(user));
  }

  @Test
  void syncRolesFromProvider_revokesEverythingWhenTheIdTokenHasNoRolesClaim() throws Exception {
    // Entra ID's shape once the Admin and DataSteward app roles are both unassigned: the id_token
    // carries no roles claim at all.
    User user = userWithRoles("alice", "DataSteward").withIsAdmin(true);
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository);

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(true), user, claims("email", "alice@om.test"));

      verify(userRepository).patch(eq(null), eq(user.getId()), eq("alice"), any());
    }

    assertEquals(List.of(), roleNames(user));
    assertFalse(user.getIsAdmin());
  }

  @Test
  void syncRolesFromProvider_keepsAdminForAnAdminTheConfigurationNames() throws Exception {
    User user = userWithRoles("alice", "DataSteward").withIsAdmin(true);
    UserRepository userRepository = mock(UserRepository.class);
    AuthenticationCodeFlowHandler handler =
        handlerWithAuthorizer(
            new AuthorizerConfiguration()
                .withUseRolesFromProvider(true)
                .withAdminPrincipals(Set.of("alice")));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository);

      invokeSyncRolesFromProvider(handler, user, claims("roles", List.of()));
    }

    assertEquals(List.of(), roleNames(user));
    assertTrue(user.getIsAdmin());
  }

  @Test
  void syncRolesFromProvider_doesNothingWhenUseRolesFromProviderIsOff() throws Exception {
    User user = userWithRoles("alice", "DataSteward");
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository, "DataConsumer");

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(false), user, claims("roles", List.of("DataConsumer")));

      verifyNoInteractions(userRepository);
    }

    assertEquals(List.of("DataSteward"), roleNames(user));
  }

  @Test
  void syncRolesFromProvider_matchesTheRolesClaimCaseInsensitively() throws Exception {
    User user = userWithRoles("alice");
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository, "DataSteward");

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(true), user, claims("Roles", List.of("DataSteward")));
    }

    assertEquals(List.of("DataSteward"), roleNames(user));
  }

  @Test
  void syncRolesFromProvider_promotesToAdminWhenTheProviderSendsTheAdminRole() throws Exception {
    User user = userWithRoles("alice");
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository);

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(true), user, claims("roles", List.of(ADMIN_ROLE)));
    }

    assertTrue(user.getIsAdmin());
  }

  @Test
  void syncRolesFromProvider_demotesAnAdminWhenTheProviderDropsTheAdminRole() throws Exception {
    User user = userWithRoles("alice", "DataSteward").withIsAdmin(true);
    UserRepository userRepository = mock(UserRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubRoleLookup(mockedEntity, userRepository, "DataSteward");

      invokeSyncRolesFromProvider(
          handlerWithRolesFromProvider(true), user, claims("roles", List.of("DataSteward")));
    }

    assertEquals(List.of("DataSteward"), roleNames(user));
    assertFalse(user.getIsAdmin());
  }

  private AuthenticationCodeFlowHandler handlerWithRolesFromProvider(boolean useRolesFromProvider)
      throws Exception {
    return handlerWithAuthorizer(
        new AuthorizerConfiguration().withUseRolesFromProvider(useRolesFromProvider));
  }

  private AuthenticationCodeFlowHandler handlerWithAuthorizer(
      AuthorizerConfiguration authorizerConfiguration) throws Exception {
    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);
    setField(handler, "authorizerConfiguration", authorizerConfiguration);
    return handler;
  }

  private static void invokeSyncRolesFromProvider(
      AuthenticationCodeFlowHandler handler, User user, Map<String, Object> claims)
      throws Exception {
    Method method =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            "syncRolesFromProvider", User.class, Map.class);
    method.setAccessible(true);
    try {
      method.invoke(handler, user, claims);
    } catch (InvocationTargetException e) {
      throw (Exception) e.getCause();
    }
  }

  // The callback builds its claims map case-insensitively; mirror that here so the tests exercise
  // the same lookup behaviour the real flow has.
  private static Map<String, Object> claims(String key, Object value) {
    Map<String, Object> claims = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    claims.put(key, value);
    return claims;
  }

  private static void stubRoleLookup(
      MockedStatic<Entity> mockedEntity, UserRepository userRepository, String... roleNames) {
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
    for (String roleName : roleNames) {
      mockedEntity
          .when(() -> Entity.getEntityByName(Entity.ROLE, roleName, "id", NON_DELETED, true))
          .thenReturn(
              new Role()
                  .withId(java.util.UUID.randomUUID())
                  .withName(roleName)
                  .withFullyQualifiedName(roleName));
    }
  }

  private static User userWithRoles(String name, String... roleNames) {
    return new User()
        .withId(java.util.UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(name)
        .withIsAdmin(false)
        .withRoles(
            java.util.Arrays.stream(roleNames)
                .map(roleName -> new EntityReference().withName(roleName))
                .toList());
  }

  private static List<String> roleNames(User user) {
    return user.getRoles().stream().map(EntityReference::getName).toList();
  }

  @Test
  void handleCallback_codeFlowFrontChannelTokenWithoutCode_rejectedWithoutActivatingSession()
      throws Exception {
    assertCodelessCallbackRejectedWithoutActivatingSession("code");
  }

  @Test
  void handleCallback_implicitResponseTypeWithoutCode_rejectedWithoutActivatingSession()
      throws Exception {
    assertCodelessCallbackRejectedWithoutActivatingSession("id_token");
  }

  @Test
  void buildCredentials_keepsOnlyTheAuthorizationCode() {
    AuthenticationSuccessResponse callback =
        new AuthenticationSuccessResponse(
            URI.create(TEST_SERVER_URL + "/callback"),
            new AuthorizationCode("authorization-code-1"),
            new PlainJWT(new JWTClaimsSet.Builder().subject("admin").build()),
            new BearerAccessToken("front-channel-access-token"),
            new State("state-abc"),
            null,
            null);

    OidcCredentials credentials = AuthenticationCodeFlowHandler.buildCredentials(callback);

    assertEquals("authorization-code-1", credentials.getCode());
    assertNull(credentials.getIdToken());
    assertNull(credentials.toAccessToken());
  }

  private void assertCodelessCallbackRejectedWithoutActivatingSession(String responseType)
      throws Exception {
    UserSession pendingSession =
        UserSession.builder()
            .id("pending-session")
            .state("state-abc")
            .redirectUri(TEST_SERVER_URL + "/auth/callback")
            .build();
    when(sessionService.getPendingSession(request, response))
        .thenReturn(Optional.of(pendingSession));
    when(oidcClient.getCallbackUrl()).thenReturn(TEST_SERVER_URL + "/callback");
    when(oidcClient.getConfiguration()).thenReturn(oidcConfiguration);
    when(oidcConfiguration.isWithState()).thenReturn(false);
    when(oidcConfiguration.getResponseType()).thenReturn(responseType);
    OIDCProviderMetadata metadata = mock(OIDCProviderMetadata.class);
    when(metadata.supportsAuthorizationResponseIssuerParam()).thenReturn(false);
    IOidcOpMetadataResolver metadataResolver = mock(IOidcOpMetadataResolver.class);
    when(metadataResolver.load()).thenReturn(metadata);
    when(oidcConfiguration.getOpMetadataResolver()).thenReturn(metadataResolver);
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getCallbackUrl()).thenReturn(TEST_SERVER_URL + "/callback");

    // The callback carries a token but no authorization code.
    String frontChannelToken = new PlainJWT(new JWTClaimsSet.Builder().build()).serialize();
    when(request.getParameterMap())
        .thenReturn(
            Map.of(
                "state", new String[] {"state-abc"},
                "id_token", new String[] {frontChannelToken}));

    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);
    setField(handler, "serverUrl", TEST_SERVER_URL);
    setField(handler, "authenticationConfiguration", authConfig);

    handler.handleCallback(request, response);

    verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    assertTrue(captureOutputStream.getCapturedOutput().contains("Authorization code is required"));
    verify(sessionService, never())
        .activatePendingSession(any(), any(), any(), any(), any(), any());
  }

  private AuthenticationCodeFlowHandler createHandlerWithMockedInternals(
      SessionService sessionService, OidcClient client) throws Exception {
    sun.misc.Unsafe unsafe = getUnsafe();
    AuthenticationCodeFlowHandler handler =
        (AuthenticationCodeFlowHandler)
            unsafe.allocateInstance(AuthenticationCodeFlowHandler.class);

    setField(handler, "sessionService", sessionService);
    setField(handler, "client", client);

    return handler;
  }

  private static sun.misc.Unsafe getUnsafe() throws Exception {
    Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
    unsafeField.setAccessible(true);
    return (sun.misc.Unsafe) unsafeField.get(null);
  }

  private static void setField(Object target, String fieldName, Object value) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }

  private static class CaptureServletOutputStream extends ServletOutputStream {
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    @Override
    public void write(int b) {
      buffer.write(b);
    }

    @Override
    public void print(String s) {
      try {
        buffer.write(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    }

    @Override
    public boolean isReady() {
      return true;
    }

    @Override
    public void setWriteListener(jakarta.servlet.WriteListener writeListener) {}

    String getCapturedOutput() {
      return buffer.toString(java.nio.charset.StandardCharsets.UTF_8);
    }
  }
}
