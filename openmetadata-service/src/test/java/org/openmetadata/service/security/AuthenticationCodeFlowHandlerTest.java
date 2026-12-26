package org.openmetadata.service.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.ADMIN_ROLE;

import com.nimbusds.common.contenttype.ContentType;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.proc.BadJWTException;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic;
import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.http.HTTPResponse;
import com.nimbusds.oauth2.sdk.id.ClientID;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openmetadata.schema.TokenInterface;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.auth.RefreshToken;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Profile;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.type.profile.SubscriptionConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.AuthenticationException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TokenRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.session.SessionService;
import org.openmetadata.service.security.session.SessionStatus;
import org.openmetadata.service.security.session.UserSession;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.RestUtil.PutResponse;
import org.pac4j.core.context.HttpConstants;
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
  private static final URI PROVIDER_PICTURE =
      URI.create("https://lh3.googleusercontent.com/a/ACg8ocJ=s96-c");
  private static final String DISCOVERY_DOCUMENT =
      """
      {
        "issuer": "https://idp.test",
        "authorization_endpoint": "https://idp.test/authorize",
        "token_endpoint": "https://idp.test/token",
        "jwks_uri": "https://idp.test/keys",
        "response_types_supported": ["code"],
        "subject_types_supported": ["public"],
        "id_token_signing_alg_values_supported": ["RS256"],
        "token_endpoint_auth_methods_supported": ["client_secret_post"]
      }
      """;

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
  void handleCallback_providerRefusal_returnsToSignInWithTheReason() throws Exception {
    AuthenticationCodeFlowHandler handler =
        handlerAnsweringProviderError(TEST_SERVER_URL + "/auth/callback", "access_denied");

    handler.handleCallback(request, response);

    verify(response).sendRedirect(TEST_SERVER_URL + "/signin?error=provider_refused");
    verify(response, never()).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    assertTrue(captureOutputStream.getCapturedOutput().isEmpty(), "no detail in the response");
  }

  @Test
  void handleCallback_failedMcpSignIn_keepsTheErrorStatusItsCallbackReads() throws Exception {
    AuthenticationCodeFlowHandler handler =
        handlerAnsweringProviderError(TEST_SERVER_URL + MCP_CALLBACK, "server_error");

    handler.handleCallback(request, response);

    verify(response).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    verify(response, never()).sendRedirect(anyString());
  }

  @Test
  void handleCallback_failedMcpSignIn_tellsItsCallbackWhy() throws Exception {
    AuthenticationCodeFlowHandler handler =
        handlerAnsweringProviderError(TEST_SERVER_URL + MCP_CALLBACK, "server_error");

    handler.handleCallback(request, response);

    verify(request)
        .setAttribute(
            AuthenticationCodeFlowHandler.SIGN_IN_FAILURE_ATTRIBUTE,
            SignInFailure.PROVIDER_REFUSED);
  }

  @Test
  void handleCallback_refusedCodeExchange_returnsToSignInWithTheReason() throws Exception {
    try (FakeOidcProvider provider = FakeOidcProvider.start()) {
      provider.rejectTokenRequests(401, "invalid_client", "client authentication failed");
      AuthenticationCodeFlowHandler handler =
          new AuthenticationCodeFlowHandler(
              FakeOidcProvider.securityConfigFor(provider.confidentialClient())
                  .getAuthenticationConfiguration(),
              new AuthorizerConfiguration(),
              sessionService);
      UserSession pendingSession =
          UserSession.builder()
              .id("pending-session")
              .state("state-abc")
              .redirectUri("http://localhost:8585/auth/callback")
              .build();
      when(sessionService.getPendingSession(request, response))
          .thenReturn(Optional.of(pendingSession));
      when(request.getParameterMap())
          .thenReturn(Map.of("state", new String[] {"state-abc"}, "code", new String[] {"code-1"}));

      handler.handleCallback(request, response);

      verify(response).sendRedirect("http://localhost:8585/signin?error=token_exchange_failed");
      verify(sessionService, never())
          .activatePendingSession(any(), any(), any(), any(), any(), any());
    }
  }

  @Test
  void unusableClientAuthentication_namesOnlyTheMethodsTheServerCannotPerform() {
    assertTrue(AuthenticationCodeFlowHandler.unusableClientAuthentication(null).isEmpty());
    for (OidcClientConfig.ClientAuthenticationMethod method :
        OidcClientConfig.ClientAuthenticationMethod.values()) {
      boolean isUsable =
          method == OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_BASIC
              || method == OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_POST;
      Optional<String> reason =
          AuthenticationCodeFlowHandler.unusableClientAuthentication(
              new OidcClientConfig().withClientAuthenticationMethod(method));
      assertEquals(isUsable, reason.isEmpty(), method.value());
      reason.ifPresent(text -> assertTrue(text.contains(method.value()), text));
    }
  }

  @Test
  void validateConfig_refusesAClientAuthenticationMethodTheServerCannotPerform() {
    AuthenticationConfiguration authConfig =
        new AuthenticationConfiguration()
            .withOidcConfiguration(
                new OidcClientConfig()
                    .withId("om-client")
                    .withSecret("om-secret")
                    .withCallbackUrl(TEST_SERVER_URL + "/callback")
                    .withServerUrl(TEST_SERVER_URL)
                    .withClientAuthenticationMethod(
                        OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_JWT));

    IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                AuthenticationCodeFlowHandler.validateConfig(
                    authConfig, new AuthorizerConfiguration()));

    assertTrue(refused.getMessage().contains("client_secret_jwt"), refused.getMessage());
  }

  private AuthenticationCodeFlowHandler handlerAnsweringProviderError(
      String loginRedirectUri, String error) throws Exception {
    UserSession pendingSession =
        UserSession.builder()
            .id("pending-session")
            .state("state-abc")
            .redirectUri(loginRedirectUri)
            .build();
    when(sessionService.getPendingSession(request, response))
        .thenReturn(Optional.of(pendingSession));
    when(oidcClient.getCallbackUrl()).thenReturn(TEST_SERVER_URL + "/callback");
    when(request.getParameterMap())
        .thenReturn(Map.of("state", new String[] {"state-abc"}, "error", new String[] {error}));
    AuthenticationCodeFlowHandler handler =
        createHandlerWithMockedInternals(sessionService, oidcClient);
    setField(handler, "serverUrl", TEST_SERVER_URL);
    return handler;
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
  void getOrCreateOidcUser_selfSignup_takesTheDisplayNameAndPictureTheProviderAsserts()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createSelfSignupHandler(null);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubUserNotFoundAndEchoCreate(mockedEntity);

      User created =
          invokeGetOrCreateOidcUser(
              handler, legacyIdentity("jdoe", "Jane Doe", PROVIDER_PICTURE), new HashMap<>());

      assertEquals("Jane Doe", created.getDisplayName());
      assertEquals(PROVIDER_PICTURE, created.getProfile().getImages().getImage());
    }
  }

  @Test
  void getOrCreateOidcUser_existingUser_fillsTheDisplayNameAndPictureTheProviderAsserts()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createSelfSignupHandler(null);
    User stored = storedUser("jdoe").withDisplayName("jdoe");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      UserRepository userRepository = stubStoredUserAndEchoUpdate(mockedEntity, stored);

      invokeGetOrCreateOidcUser(
          handler, legacyIdentity("jdoe", "Jane Doe", PROVIDER_PICTURE), new HashMap<>());

      User persisted = capturePersistedUser(userRepository);
      assertEquals("Jane Doe", persisted.getDisplayName());
      assertEquals(PROVIDER_PICTURE, persisted.getProfile().getImages().getImage());
    }
  }

  @Test
  void getOrCreateOidcUser_existingUser_keepsTheStoredProfileWhenTheLoginUpdatesTheAccount()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createSelfSignupHandler(null);
    makeAdminAtLogin(handler, "jdoe@example.com");
    SubscriptionConfig subscription =
        new SubscriptionConfig()
            .withSlack(new Webhook().withEndpoint(URI.create("https://hooks.slack.test/jdoe")));
    User stored = storedUser("jdoe").withProfile(new Profile().withSubscription(subscription));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      UserRepository userRepository = stubStoredUserAndEchoUpdate(mockedEntity, stored);

      invokeGetOrCreateOidcUser(handler, legacyIdentity("jdoe", null, null), new HashMap<>());

      User persisted = capturePersistedUser(userRepository);
      assertTrue(persisted.getIsAdmin());
      assertNotNull(persisted.getProfile(), "Saving the login's changes erased the stored profile");
      assertEquals(subscription, persisted.getProfile().getSubscription());
    }
  }

  @Test
  void getOrCreateEmailFirstOidcUser_existingUser_takesThePictureTheProviderAsserts()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createEmailFirstHandler(null);
    User stored = storedUser("jdoe");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      UserRepository userRepository = stubStoredUserAndEchoUpdate(mockedEntity, stored);
      when(userRepository.getActiveUserByEmailForAuth(eq(stored.getEmail()), any()))
          .thenAnswer(invocation -> withRequestedFieldsOnly(stored, invocation.getArgument(1)));

      invokeGetOrCreateEmailFirstOidcUser(
          handler,
          new OidcIdentityResolver.ResolvedOidcIdentity(
              null, stored.getEmail(), null, PROVIDER_PICTURE, true));

      User persisted = capturePersistedUser(userRepository);
      assertEquals(PROVIDER_PICTURE, persisted.getProfile().getImages().getImage());
    }
  }

  @Test
  void getOrCreateEmailFirstOidcUser_selfSignup_takesThePictureTheProviderAsserts()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createEmailFirstHandler(null);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubUserNotFoundAndEchoCreate(mockedEntity);
      UserRepository userRepository = Entity.getUserRepository();
      when(userRepository.getActiveUserByEmailForAuth(any(), any()))
          .thenThrow(new EntityNotFoundException("user not found"));

      User created =
          invokeGetOrCreateEmailFirstOidcUser(
              handler,
              new OidcIdentityResolver.ResolvedOidcIdentity(
                  null, "jdoe@example.com", "Jane Doe", PROVIDER_PICTURE, true));

      assertEquals("Jane Doe", created.getDisplayName());
      assertEquals(PROVIDER_PICTURE, created.getProfile().getImages().getImage());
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

  /**
   * Issue #26311: the deployment is served at https://om.example.org but serverUrl still holds the
   * default localhost value, which made every SSO login fail with "Redirect URI must exactly match a
   * trusted redirect URI". The configured OIDC callback URL has to be right for login to work at
   * all, so the landing page is trusted on its host.
   */
  @Test
  void requireRedirectUri_trustsTheLandingOnTheCallbackHostWhenServerUrlIsStale() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler("http://localhost:8585", "https://om.example.org/callback");

    assertEquals(
        "https://om.example.org/auth/callback",
        invokeRequireRedirectUri(handler, "https://om.example.org/auth/callback"));
  }

  @Test
  void requireRedirectUri_keepsTheConfiguredCallbackPort() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler("http://localhost:8585", "http://om.example.org:8080/callback");

    assertEquals(
        "http://om.example.org:8080/auth/callback",
        invokeRequireRedirectUri(handler, "http://om.example.org:8080/auth/callback"));
    assertRejectedRedirect(handler, "http://om.example.org/auth/callback");
  }

  /** Only OpenMetadata's own landing page is trusted on the callback host, not any path on it. */
  @Test
  void requireRedirectUri_rejectsAnyOtherPathOnTheCallbackHost() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler("http://localhost:8585", "https://om.example.org/callback");

    assertRejectedRedirect(handler, "https://om.example.org/steal?token=leak");
  }

  /** The MCP flow stays anchored to serverUrl, exactly as before #26311. */
  @Test
  void requireRedirectUri_doesNotTrustTheMcpCallbackOnTheCallbackHost() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler("http://localhost:8585", "https://om.example.org/callback");

    assertRejectedRedirect(handler, "https://om.example.org" + MCP_CALLBACK);
  }

  /** #26311: logout and the signin fallbacks follow the callback host, not a stale serverUrl. */
  @Test
  void deploymentUrl_usesTheCallbackHostWhenServerUrlIsStale() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler("http://localhost:8585", "https://om.example.org/callback");

    assertEquals("https://om.example.org/logout", invokeDeploymentUrl(handler, "/logout"));
  }

  /** serverUrl carries a deployment's base path, so the callback URL's base must keep it too. */
  @Test
  void deploymentUrl_keepsTheBasePathOfTheCallbackUrl() throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler(
            "http://localhost:8585", "https://om.example.org/openmetadata/callback");

    assertEquals(
        "https://om.example.org/openmetadata/signin", invokeDeploymentUrl(handler, "/signin"));
  }

  /** A callback URL that is not the /callback servlet has no base to derive, so serverUrl stays. */
  @Test
  void deploymentUrl_fallsBackToServerUrlWhenTheCallbackUrlIsNotTheCallbackServlet()
      throws Exception {
    AuthenticationCodeFlowHandler handler =
        createRedirectHandler(
            "https://om-internal.example.org", "https://om.example.org/oidc/return");

    assertEquals("https://om-internal.example.org/signin", invokeDeploymentUrl(handler, "/signin"));
  }

  private AuthenticationCodeFlowHandler createRedirectHandler(
      String serverUrl, String callbackUrl, List<String> additionalTrustedRedirectUris)
      throws Exception {
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getCallbackUrl()).thenReturn(callbackUrl);
    when(authConfig.getAdditionalTrustedRedirectUris()).thenReturn(additionalTrustedRedirectUris);

    AuthenticationCodeFlowHandler handler =
        createRedirectHandler(serverUrl, serverUrl + "/callback");
    setField(handler, "authenticationConfiguration", authConfig);
    return handler;
  }

  private AuthenticationCodeFlowHandler createRedirectHandler(
      String serverUrl, String oidcCallbackUrl) throws Exception {
    OidcClient oidcClientForCallback = new OidcClient();
    oidcClientForCallback.setCallbackUrl(oidcCallbackUrl);
    AuthenticationCodeFlowHandler handler =
        (AuthenticationCodeFlowHandler)
            getUnsafe().allocateInstance(AuthenticationCodeFlowHandler.class);
    setField(handler, "client", oidcClientForCallback);
    setField(handler, "serverUrl", serverUrl);
    setField(handler, "authenticationConfiguration", new AuthenticationConfiguration());
    return handler;
  }

  private void assertRejectedRedirect(AuthenticationCodeFlowHandler handler, String redirectUri) {
    IllegalArgumentException thrown =
        assertThrows(
            IllegalArgumentException.class, () -> invokeRequireRedirectUri(handler, redirectUri));
    assertEquals("Redirect URI must exactly match a trusted redirect URI", thrown.getMessage());
  }

  private String invokeDeploymentUrl(AuthenticationCodeFlowHandler handler, String path)
      throws Exception {
    Method method =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod("deploymentUrl", String.class);
    method.setAccessible(true);
    return (String) method.invoke(handler, path);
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
    UserRepository userRepository = stubUserRepository(mockedEntity);

    when(userRepository.getByName(
            any(), anyString(), any(EntityUtil.Fields.class), any(Include.class), anyBoolean()))
        .thenThrow(new EntityNotFoundException("user not found"));
    when(userRepository.findByNameOrNull(any(), any())).thenReturn(null);
    when(userRepository.createOrUpdate(eq(null), any(User.class), any()))
        .thenAnswer(
            invocation ->
                new PutResponse<>(
                    Response.Status.CREATED,
                    invocation.getArgument(1, User.class),
                    EventType.ENTITY_CREATED));
  }

  /**
   * Answers lookups the way the repository does: a stored field the caller did not ask for comes
   * back empty, and saving that copy would erase it.
   */
  private UserRepository stubStoredUserAndEchoUpdate(
      MockedStatic<Entity> mockedEntity, User stored) {
    UserRepository userRepository = stubUserRepository(mockedEntity);

    when(userRepository.getByName(
            any(),
            eq(stored.getName()),
            any(EntityUtil.Fields.class),
            any(Include.class),
            anyBoolean()))
        .thenAnswer(invocation -> withRequestedFieldsOnly(stored, invocation.getArgument(2)));
    when(userRepository.findByNameOrNull(any(), any())).thenReturn(stored);
    when(userRepository.createOrUpdate(eq(null), any(User.class), any()))
        .thenAnswer(
            invocation ->
                new PutResponse<>(
                    Response.Status.OK,
                    invocation.getArgument(1, User.class),
                    EventType.ENTITY_UPDATED));
    return userRepository;
  }

  private UserRepository stubUserRepository(MockedStatic<Entity> mockedEntity) {
    UserRepository userRepository = mock(UserRepository.class);
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    CollectionDAO.ChangeEventDAO changeEventDAO = mock(CollectionDAO.ChangeEventDAO.class);

    mockedEntity.when(Entity::getUserRepository).thenReturn(userRepository);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
    mockedEntity.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
    when(collectionDAO.changeEventDAO()).thenReturn(changeEventDAO);
    when(userRepository.getFields(anyString()))
        .thenAnswer(
            invocation ->
                new EntityUtil.Fields(Set.of(invocation.getArgument(0, String.class).split(","))));
    when(userRepository.getAuthUpdateFields())
        .thenReturn(new EntityUtil.Fields(Set.of("profile", "roles", "teams")));
    when(userRepository.getUserByNameForAuthUpdate(anyString())).thenCallRealMethod();
    return userRepository;
  }

  private static void makeAdminAtLogin(AuthenticationCodeFlowHandler handler, String email)
      throws Exception {
    AuthorizerConfiguration authzConfig = mock(AuthorizerConfiguration.class);
    when(authzConfig.getAdminEmails()).thenReturn(Set.of(email));
    setField(handler, "authorizerConfiguration", authzConfig);
  }

  private static User withRequestedFieldsOnly(User stored, EntityUtil.Fields fields) {
    User copy = JsonUtils.deepCopy(stored, User.class);
    copy.setProfile(fields.contains("profile") ? copy.getProfile() : null);
    return copy;
  }

  private static User capturePersistedUser(UserRepository userRepository) {
    ArgumentCaptor<User> persisted = ArgumentCaptor.forClass(User.class);
    verify(userRepository).createOrUpdate(eq(null), persisted.capture(), any());
    return persisted.getValue();
  }

  private static User storedUser(String name) {
    return new User()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(name)
        .withEmail(name + "@example.com");
  }

  private static OidcIdentityResolver.ResolvedOidcIdentity legacyIdentity(
      String userName, String displayName, URI picture) {
    return new OidcIdentityResolver.ResolvedOidcIdentity(
        userName, userName + "@example.com", displayName, picture, false);
  }

  private User invokeGetOrCreateOidcUser(
      AuthenticationCodeFlowHandler handler, String userName, String email) throws Exception {
    return invokeGetOrCreateOidcUser(
        handler,
        new OidcIdentityResolver.ResolvedOidcIdentity(userName, email, null, null, false),
        new HashMap<>());
  }

  private User invokeGetOrCreateOidcUser(
      AuthenticationCodeFlowHandler handler,
      OidcIdentityResolver.ResolvedOidcIdentity identity,
      Map<String, Object> claims)
      throws Exception {
    return invokeUserProvisioning(handler, "getOrCreateOidcUser", identity, claims);
  }

  private User invokeUserProvisioning(
      AuthenticationCodeFlowHandler handler,
      String methodName,
      OidcIdentityResolver.ResolvedOidcIdentity identity,
      Map<String, Object> claims)
      throws Exception {
    Method method =
        AuthenticationCodeFlowHandler.class.getDeclaredMethod(
            methodName, OidcIdentityResolver.ResolvedOidcIdentity.class, Map.class);
    method.setAccessible(true);
    User result;
    try {
      result = (User) method.invoke(handler, identity, claims);
    } catch (InvocationTargetException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw e;
    }
    return result;
  }

  /**
   * The browser presents the provider's ID token, which only the provider can issue, so a sign-in
   * always goes to the provider, even while an earlier session of this browser is still active.
   */
  @Test
  void handleLogin_webFlow_goesToTheProviderEvenWithAnActiveSession() throws Exception {
    AuthenticationCodeFlowHandler handler = createWebLoginHandler();
    when(sessionService.getActiveSession(request, response))
        .thenReturn(
            Optional.of(
                UserSession.builder()
                    .id("a".repeat(43))
                    .status(SessionStatus.ACTIVE)
                    .username(SESSION_USERNAME)
                    .build()));

    handler.handleLogin(request, response);

    assertTrue(capturedLoginRedirect().contains("client_id="));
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

  @ParameterizedTest
  @ValueSource(strings = {MCP_CALLBACK, "/auth/callback"})
  void handleLogin_configuredPromptNone_isNotSent(String redirectPath) throws Exception {
    // Sent on every sign-in, prompt=none leaves a user without a provider session no way to log in:
    // login_required lands on /signin and auto-redirect repeats the request. The browser's own
    // one-off silent request is a different path, covered by the promptNoneRequest tests below.
    stubOidcConfigForLogin();
    stubProviderMetadataForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + redirectPath);
    AuthenticationCodeFlowHandler handler = createLoginHandler();
    setField(handler, "promptType", AuthenticationCodeFlowHandler.normalizePrompt("none"));

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertFalse(location.contains("prompt="), location);
  }

  @Test
  void handleLogin_mcpFlow_keepsNonSilentPromptValues() throws Exception {
    // prompt=login/consent are deliberate admin policy (force re-auth or re-consent), so MCP keeps
    // them; dropping them would silently bypass a compliance setting.
    stubOidcConfigForLogin();
    stubProviderMetadataForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + MCP_CALLBACK);
    AuthenticationCodeFlowHandler handler = createLoginHandler();
    setField(handler, "promptType", "consent");

    handler.handleLogin(request, response);

    assertTrue(capturedLoginRedirect().contains("prompt=consent"));
  }

  @Test
  void normalizeMaxAge_treatsBlankAndZeroAsUnsetAndKeepsPositiveValues() {
    // max_age=0 makes the IdP demand a fresh login on every authorize request, so the "0" older
    // configurations ship with would turn every silent re-authentication into a password prompt.
    assertNull(AuthenticationCodeFlowHandler.normalizeMaxAge(null));
    assertNull(AuthenticationCodeFlowHandler.normalizeMaxAge(""));
    assertNull(AuthenticationCodeFlowHandler.normalizeMaxAge("  "));
    assertNull(AuthenticationCodeFlowHandler.normalizeMaxAge("0"));
    assertNull(AuthenticationCodeFlowHandler.normalizeMaxAge(" 0 "));
    assertEquals("3600", AuthenticationCodeFlowHandler.normalizeMaxAge("3600"));
  }

  @Test
  void normalizePrompt_treatsBlankAndNoneAsUnset() {
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt(null));
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt(" "));
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt("none"));
    assertNull(AuthenticationCodeFlowHandler.normalizePrompt(" NONE "));
    assertEquals("login", AuthenticationCodeFlowHandler.normalizePrompt("login"));
    assertEquals("consent", AuthenticationCodeFlowHandler.normalizePrompt(" consent "));
  }

  @Test
  void handleLogin_shippedDefaults_sendNeitherPromptNorMaxAge() throws Exception {
    AuthenticationCodeFlowHandler handler = createWebLoginHandler();
    setField(handler, "maxAge", AuthenticationCodeFlowHandler.normalizeMaxAge("0"));
    setField(handler, "promptType", AuthenticationCodeFlowHandler.normalizePrompt(""));

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertFalse(location.contains("prompt="), location);
    assertFalse(location.contains("max_age="), location);
  }

  @Test
  void handleLogin_keepsAConfiguredPositiveMaxAge() throws Exception {
    AuthenticationCodeFlowHandler handler = createWebLoginHandler();
    setField(handler, "maxAge", AuthenticationCodeFlowHandler.normalizeMaxAge("3600"));

    handler.handleLogin(request, response);

    assertTrue(capturedLoginRedirect().contains("max_age=3600"));
  }

  @Test
  void handleLogin_promptNoneRequest_overridesTheConfiguredPromptForWebLogin() throws Exception {
    // The browser asks for prompt=none when it silently re-authenticates a user whose
    // OpenMetadata session ended; a configured prompt=consent would otherwise force a dialog.
    AuthenticationCodeFlowHandler handler = createWebLoginHandler();
    setField(handler, "promptType", "consent");
    when(request.getParameter(AuthenticationCodeFlowHandler.PROMPT_KEY)).thenReturn("none");

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertTrue(location.contains("prompt=none"), location);
    assertFalse(location.contains("prompt=consent"), location);
  }

  @ParameterizedTest
  @ValueSource(strings = {"login", "consent login"})
  void handleLogin_promptNoneRequest_keepsAConfiguredLoginPrompt(String configuredPrompt)
      throws Exception {
    // prompt=login is the admin asking for credentials on every sign-in. The re-login after an
    // OpenMetadata session ends must honour it rather than signing the user back in silently.
    AuthenticationCodeFlowHandler handler = createWebLoginHandler();
    setField(handler, "promptType", configuredPrompt);
    when(request.getParameter(AuthenticationCodeFlowHandler.PROMPT_KEY)).thenReturn("none");

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertTrue(
        location.contains("prompt=" + configuredPrompt.replace(" ", "+"))
            || location.contains("prompt=" + configuredPrompt.replace(" ", "%20")),
        location);
    assertFalse(location.contains("prompt=none"), location);
  }

  @Test
  void handleLogin_promptRequest_isIgnoredOnTheMcpFlow() throws Exception {
    stubOidcConfigForLogin();
    stubProviderMetadataForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + MCP_CALLBACK);
    when(request.getParameter(AuthenticationCodeFlowHandler.PROMPT_KEY)).thenReturn("none");
    AuthenticationCodeFlowHandler handler = createLoginHandler();
    setField(handler, "promptType", "consent");

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertTrue(location.contains("prompt=consent"), location);
    assertFalse(location.contains("prompt=none"), location);
  }

  @Test
  void handleLogin_unsupportedPromptRequest_isIgnored() throws Exception {
    // Only prompt=none may be requested by the caller; anything else (login, consent, ...) is
    // admin policy, so an unknown value falls back to the configured prompt.
    AuthenticationCodeFlowHandler handler = createWebLoginHandler();
    setField(handler, "promptType", "select_account");
    when(request.getParameter(AuthenticationCodeFlowHandler.PROMPT_KEY)).thenReturn("login");

    handler.handleLogin(request, response);

    String location = capturedLoginRedirect();
    assertTrue(location.contains("prompt=select_account"), location);
    assertFalse(location.contains("prompt=login"), location);
  }

  @Test
  void handleRefresh_expiredOmRefreshToken_returns401AndRevokesTheSession() throws Exception {
    stubLeasedRefreshSession();

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().minusSeconds(60));

      createRefreshHandler().handleRefresh(request, response);

      // A 401 lets the browser re-authenticate at the IdP; the old 500 only signed it out.
      verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      verify(sessionService).revokeSession(request, response);
      verify(sessionService, never()).releaseRefreshLease(any());
      verify(tokens, never()).insertToken(any());
      assertTrue(captureOutputStream.getCapturedOutput().contains("Expired token"));
    }
  }

  @Test
  void handleRefresh_unknownOmRefreshToken_returns401AndRevokesTheSession() throws Exception {
    stubLeasedRefreshSession();

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));
      when(tokens.findByToken(OM_REFRESH_TOKEN))
          .thenThrow(new EntityNotFoundException("Invalid Request Token"));

      createRefreshHandler().handleRefresh(request, response);

      verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      verify(sessionService).revokeSession(request, response);
      verify(sessionService, never()).releaseRefreshLease(any());
    }
  }

  @Test
  void handleRefresh_unexpectedFailure_releasesTheLeaseAndHidesTheCause() throws Exception {
    UserSession session = stubLeasedRefreshSession();

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));
      when(tokens.findByToken(OM_REFRESH_TOKEN))
          .thenThrow(new IllegalStateException("token table unavailable"));

      createRefreshHandler().handleRefresh(request, response);

      verify(response).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
      verify(sessionService).releaseRefreshLease(session);
      verify(sessionService, never()).revokeSession(any(), any());
      assertFalse(captureOutputStream.getCapturedOutput().contains("token table unavailable"));
    }
  }

  @Test
  void handleRefresh_validSession_rotatesTheRefreshTokenAndReturnsTheProvidersNewIdToken()
      throws Exception {
    UserSession session = stubLeasedRefreshSession("provider-refresh");
    Instant idTokenExpiry = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
    String renewedIdToken = providerIdToken(idTokenExpiry);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(
              providerAnswering(
                  new AtomicInteger(), renewedResponse("provider-rotated", renewedIdToken)))
          .handleRefresh(request, response);

      verify(tokens).deleteToken(OM_REFRESH_TOKEN);
      verify(tokens).insertToken(any());
      verify(sessionService, never()).revokeSession(any(), any());
      verify(response).setStatus(HttpServletResponse.SC_OK);
      String body = captureOutputStream.getCapturedOutput();
      assertTrue(body.contains(renewedIdToken));
      assertTrue(body.contains(String.valueOf(idTokenExpiry.toEpochMilli())));
      SessionService.ProviderTokenUpdate.Replaced stored =
          assertInstanceOf(
              SessionService.ProviderTokenUpdate.Replaced.class, completedProviderTokens(session));
      assertEquals("provider-rotated", stored.refreshToken());
      assertEquals(idTokenExpiry.toEpochMilli(), stored.renewalDueAt());
    }
  }

  @Test
  void handleRefresh_providerRenewsWithoutRotating_keepsTheStoredProviderToken() throws Exception {
    UserSession session = stubLeasedRefreshSession("provider-refresh");
    Instant idTokenExpiry = Instant.now().plusSeconds(300).truncatedTo(ChronoUnit.SECONDS);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(
              providerAnswering(
                  new AtomicInteger(), renewedResponse(null, providerIdToken(idTokenExpiry))))
          .handleRefresh(request, response);

      SessionService.ProviderTokenUpdate.Rescheduled renewed =
          assertInstanceOf(
              SessionService.ProviderTokenUpdate.Rescheduled.class,
              completedProviderTokens(session));
      assertEquals(idTokenExpiry.toEpochMilli(), renewed.renewalDueAt());
      verify(response).setStatus(HttpServletResponse.SC_OK);
    }
  }

  @Test
  void handleRefresh_providerRejectsTheGrant_endsTheSessionWith401() throws Exception {
    stubLeasedRefreshSession("provider-refresh");

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(
              providerAnswering(
                  new AtomicInteger(), jsonResponse(400, "{\"error\":\"invalid_grant\"}")))
          .handleRefresh(request, response);

      // Checked before rotation: nothing new is issued, and the ended session's own refresh
      // token is dropped with it.
      verify(tokens, never()).insertToken(any());
      verify(tokens).deleteToken(OM_REFRESH_TOKEN);
      verify(sessionService, never()).completeRefresh(any(), any(), any());
      verify(sessionService).revokeSession(request, response);
      verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      assertTrue(
          captureOutputStream.getCapturedOutput().contains("Identity provider session ended"));
    }
  }

  /** No verdict: nothing to hand the browser, but the provider's refresh token may still be good. */
  @Test
  void handleRefresh_providerGivesNoVerdict_keepsTheSessionAndAnswers503() throws Exception {
    UserSession session = stubLeasedRefreshSession("provider-refresh");
    HTTPResponse outage = new HTTPResponse(503);
    outage.setEntityContentType(ContentType.TEXT_PLAIN);
    outage.setBody("upstream unavailable");

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(providerAnswering(new AtomicInteger(), outage))
          .handleRefresh(request, response);

      verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
      verify(sessionService).releaseRefreshLease(session);
      verify(sessionService, never()).revokeSession(any(), any());
      verify(sessionService, never()).completeRefresh(any(), any(), any());
      verify(tokens, never()).insertToken(any());
    }
  }

  /** Nothing renews the browser's ID token, so the 401 sends it back to the provider to sign in. */
  @Test
  void handleRefresh_withoutProviderRefreshToken_endsTheSessionWith401() throws Exception {
    stubLeasedRefreshSession(null);
    AtomicInteger providerCalls = new AtomicInteger();

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(
              providerAnswering(
                  providerCalls,
                  renewedResponse(null, providerIdToken(Instant.now().plusSeconds(3600)))))
          .handleRefresh(request, response);

      assertEquals(0, providerCalls.get());
      verify(tokens).deleteToken(OM_REFRESH_TOKEN);
      verify(sessionService).revokeSession(request, response);
      verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }
  }

  /** OpenID Connect allows a refresh response without an ID token; the browser needs one. */
  @Test
  void handleRefresh_providerReturnsNoIdToken_endsTheSessionWith401() throws Exception {
    stubLeasedRefreshSession("provider-refresh");

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(
              providerAnswering(new AtomicInteger(), renewedResponse("provider-rotated", null)))
          .handleRefresh(request, response);

      verify(tokens, never()).insertToken(any());
      verify(sessionService).revokeSession(request, response);
      verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }
  }

  /** The browser renews a minute before expiry, so a token that lapses sooner would loop. */
  @Test
  void handleRefresh_providerReturnsAnIdTokenAboutToExpire_endsTheSessionWith401()
      throws Exception {
    stubLeasedRefreshSession("provider-refresh");

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(
              providerAnswering(
                  new AtomicInteger(),
                  renewedResponse(null, providerIdToken(Instant.now().plusSeconds(30)))))
          .handleRefresh(request, response);

      verify(sessionService).revokeSession(request, response);
      verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }
  }

  /**
   * Every session follows the provider now that the browser holds its token, so the deprecated
   * {@code endSessionWithProvider} no longer decides whether the refresh token is kept.
   */
  @Test
  void providerTokensAtLogin_keepsTheProvidersRefreshTokenWhateverEndSessionWithProviderSays(
      @TempDir Path directory) throws Exception {
    OidcClientConfig oidcConfig = fileDiscoveredClient(directory).withEndSessionWithProvider(false);
    long idTokenExpiresAt = System.currentTimeMillis() + 3_600_000;

    SessionService.ProviderTokenUpdate.Replaced providerTokens =
        assertInstanceOf(
            SessionService.ProviderTokenUpdate.Replaced.class,
            configuredHandler(oidcConfig)
                .providerTokensAtLogin(providerLoginCredentials(), idTokenExpiresAt));

    assertEquals("idp-refresh", providerTokens.refreshToken());
    assertEquals(idTokenExpiresAt, providerTokens.renewalDueAt());
  }

  @Test
  void providerTokensAtLogin_withoutAProviderRefreshToken_hasNothingToRenew() throws Exception {
    OidcCredentials credentials = new OidcCredentials();
    credentials.setAccessTokenObject(new BearerAccessToken("idp-access", 300, null));

    assertEquals(
        SessionService.ProviderTokenUpdate.NONE,
        createRefreshHandler().providerTokensAtLogin(credentials, System.currentTimeMillis()));
  }

  @Test
  void handleRefresh_sessionEndedWhileRefreshing_dropsTheRotatedTokenAndAnswers401()
      throws Exception {
    // The session was revoked or expired while this refresh held its lease, so the rotated refresh
    // token belongs to no session.
    stubLeasedRefreshSession("provider-refresh");
    doReturn(Optional.empty()).when(sessionService).completeRefresh(any(), anyString(), any());

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      TokenRepository tokens = stubRefreshEntities(entity, Instant.now().plusSeconds(3600));

      createRefreshHandler(
              providerAnswering(
                  new AtomicInteger(),
                  renewedResponse(null, providerIdToken(Instant.now().plusSeconds(3600)))))
          .handleRefresh(request, response);

      ArgumentCaptor<TokenInterface> rotated = ArgumentCaptor.forClass(TokenInterface.class);
      verify(tokens).insertToken(rotated.capture());
      verify(tokens).deleteToken(rotated.getValue().getToken().toString());
      verify(sessionService).revokeSession(request, response);
      verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      assertTrue(
          captureOutputStream
              .getCapturedOutput()
              .contains(AuthenticationCodeFlowHandler.SESSION_REVOKED_DURING_REFRESH));
    }
  }

  @Test
  void handleRefresh_revokedSession_answersSessionRevoked() throws Exception {
    // The browser signs out on this answer instead of re-authenticating silently, which would
    // evict another of the user's sessions under the per-user cap.
    when(sessionService.acquireRefreshLease(request, response)).thenReturn(Optional.empty());
    when(sessionService.describeMissingSession(request)).thenReturn(SessionService.SESSION_REVOKED);

    createRefreshHandler().handleRefresh(request, response);

    verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    assertTrue(captureOutputStream.getCapturedOutput().contains(SessionService.SESSION_REVOKED));
  }

  private static final String OM_REFRESH_TOKEN = "om-refresh-token";
  private static final String SESSION_USERNAME = "alice";

  /** Web-flow handler wired to reach the provider redirect, with no active session to reuse. */
  private AuthenticationCodeFlowHandler createWebLoginHandler() throws Exception {
    stubOidcConfigForLogin();
    stubProviderMetadataForLogin();
    when(request.getParameter(AuthenticationCodeFlowHandler.REDIRECT_URI_KEY))
        .thenReturn(TEST_SERVER_URL + "/auth/callback");
    return createLoginHandler();
  }

  private AuthenticationCodeFlowHandler createRefreshHandler() throws Exception {
    return createHandlerWithMockedInternals(sessionService, oidcClient);
  }

  /**
   * A REFRESHING session whose stored refresh token the mocked SessionService "decrypts" as-is, and
   * whose completeRefresh persists what it is given.
   */
  private UserSession stubLeasedRefreshSession() {
    return stubLeasedRefreshSession(null);
  }

  /**
   * A REFRESHING session whose stored tokens the mocked SessionService "decrypts" as-is, and whose
   * completeRefresh persists what it is given.
   */
  private UserSession stubLeasedRefreshSession(String providerRefreshToken) {
    UserSession session =
        UserSession.builder()
            .id("r".repeat(43))
            .status(SessionStatus.REFRESHING)
            .username(SESSION_USERNAME)
            .omRefreshToken(OM_REFRESH_TOKEN)
            .providerRefreshToken(providerRefreshToken)
            .version(1L)
            .build();
    when(sessionService.acquireRefreshLease(request, response)).thenReturn(Optional.of(session));
    when(sessionService.decryptOmRefreshToken(any()))
        .thenAnswer(invocation -> invocation.getArgument(0, UserSession.class).getOmRefreshToken());
    when(sessionService.decryptProviderRefreshToken(any()))
        .thenAnswer(
            invocation -> invocation.getArgument(0, UserSession.class).getProviderRefreshToken());
    when(sessionService.completeRefresh(any(), anyString(), any()))
        .thenAnswer(
            invocation -> {
              UserSession leased = invocation.getArgument(0, UserSession.class);
              SessionService.ProviderTokenUpdate providerTokens = invocation.getArgument(2);
              return Optional.of(
                  leased.toBuilder()
                      .status(SessionStatus.ACTIVE)
                      .omRefreshToken(invocation.getArgument(1, String.class))
                      .providerRenewalDueAt(renewalDueAtAfter(leased, providerTokens))
                      .build());
            });
    return session;
  }

  private static Long renewalDueAtAfter(
      UserSession leased, SessionService.ProviderTokenUpdate providerTokens) {
    return switch (providerTokens) {
      case SessionService.ProviderTokenUpdate.None none -> leased.getProviderRenewalDueAt();
      case SessionService.ProviderTokenUpdate.Rescheduled rescheduled -> rescheduled.renewalDueAt();
      case SessionService.ProviderTokenUpdate.Replaced replaced -> replaced.renewalDueAt();
    };
  }

  private SessionService.ProviderTokenUpdate completedProviderTokens(UserSession session) {
    ArgumentCaptor<SessionService.ProviderTokenUpdate> providerTokens =
        ArgumentCaptor.forClass(SessionService.ProviderTokenUpdate.class);
    verify(sessionService).completeRefresh(eq(session), anyString(), providerTokens.capture());
    return providerTokens.getValue();
  }

  private TokenRepository stubRefreshEntities(MockedStatic<Entity> entity, Instant expiry) {
    TokenRepository tokens = mock(TokenRepository.class);
    RefreshToken stored =
        new RefreshToken()
            .withToken(UUID.randomUUID())
            .withExpiryDate(expiry.truncatedTo(ChronoUnit.MILLIS).toEpochMilli());
    when(tokens.findByToken(OM_REFRESH_TOKEN)).thenReturn(stored);
    entity.when(Entity::getTokenRepository).thenReturn(tokens);
    entity
        .when(
            () ->
                Entity.getEntityByName(
                    eq(Entity.USER), eq(SESSION_USERNAME), anyString(), eq(NON_DELETED)))
        .thenReturn(
            new User()
                .withId(UUID.randomUUID())
                .withName(SESSION_USERNAME)
                .withEmail(SESSION_USERNAME + "@example.com"));
    return tokens;
  }

  /** A handler that renews the browser's ID token through {@code providerTokenRefresher}. */
  private AuthenticationCodeFlowHandler createRefreshHandler(
      OidcProviderTokenRefresher providerTokenRefresher) throws Exception {
    AuthenticationCodeFlowHandler handler = createRefreshHandler();
    setField(handler, "providerTokenRefresher", providerTokenRefresher);
    return handler;
  }

  /** JwtFilter verifies the provider's tokens against what its discovery document names. */
  @Test
  void configuredHandler_capturesTheProvidersIssuerAndKeySet(@TempDir Path directory)
      throws Exception {
    AuthenticationCodeFlowHandler handler = configuredHandler(fileDiscoveredClient(directory));

    assertEquals("https://idp.test", handler.getProviderIssuer());
    assertEquals("https://idp.test/keys", handler.getProviderKeySetUrl().toExternalForm());
  }

  /** JwtFilter fetches signing keys from this URL, so a provider must publish a fetchable one. */
  @Test
  void configuredHandler_refusesAProviderWhoseKeySetIsNotAUrl(@TempDir Path directory)
      throws Exception {
    Path discoveryDocument =
        Files.writeString(
            directory.resolve("openid-configuration-urn-keys"),
            DISCOVERY_DOCUMENT.replace("https://idp.test/keys", "urn:idp:keys"));
    OidcClientConfig oidcConfig =
        fileDiscoveredClient(directory)
            .withDiscoveryUri("file:" + discoveryDocument.toAbsolutePath());

    TechnicalException failure =
        assertThrows(TechnicalException.class, () -> configuredHandler(oidcConfig));
    assertTrue(failure.getMessage().contains("urn"), failure.getMessage());
  }

  /** An expiry that cannot be read is no expiry: the refresh then treats the token as unusable. */
  @Test
  void idTokenExpiresAt_readsTheExpiryAndTreatsAnUnreadableTokenAsExpired() {
    Instant expiry = Instant.now().plusSeconds(600).truncatedTo(ChronoUnit.SECONDS);

    assertEquals(
        expiry.toEpochMilli(),
        AuthenticationCodeFlowHandler.idTokenExpiresAt(providerIdToken(expiry)));
    assertEquals(0, AuthenticationCodeFlowHandler.idTokenExpiresAt("not-a-jwt"));
    assertEquals(0, AuthenticationCodeFlowHandler.idTokenExpiresAt(null));
    assertFalse(AuthenticationCodeFlowHandler.outlivesBrowserRenewal(0));
  }

  @Test
  void servesClient_onlyForTheSameClientAtTheSameProvider(@TempDir Path directory)
      throws Exception {
    OidcClientConfig configured = fileDiscoveredClient(directory);
    AuthenticationCodeFlowHandler handler = configuredHandler(configured);

    assertTrue(
        handler.servesClient(
            new OidcClientConfig()
                .withId(configured.getId())
                .withDiscoveryUri(" " + configured.getDiscoveryUri() + " ")));
    assertFalse(
        handler.servesClient(
            new OidcClientConfig()
                .withId("another-client")
                .withDiscoveryUri(configured.getDiscoveryUri())));
    assertFalse(
        handler.servesClient(
            new OidcClientConfig()
                .withId(configured.getId())
                .withDiscoveryUri("https://another-idp.test/.well-known/openid-configuration")));
    assertFalse(handler.servesClient(null));
  }

  /**
   * A provider that cannot be reached fails a sign-in call within 5 s, not 30. Azure copies the
   * configuration into its own, so each client type is checked.
   */
  @ParameterizedTest
  @ValueSource(strings = {"custom-oidc", "google", "azure"})
  void buildOidcClient_usesFixedProviderTimeouts(String type) {
    OidcConfiguration configuration =
        AuthenticationCodeFlowHandler.buildOidcClient(
                new OidcClientConfig()
                    .withId("om-client")
                    .withSecret("om-secret")
                    .withType(type)
                    .withDiscoveryUri("https://idp.test/disc"))
            .getConfiguration();

    assertEquals(5000, configuration.getConnectTimeout());
    assertEquals(HttpConstants.DEFAULT_READ_TIMEOUT, configuration.getReadTimeout());
  }

  private static OidcClientConfig fileDiscoveredClient(Path directory) throws IOException {
    Path discoveryDocument =
        Files.writeString(directory.resolve("openid-configuration"), DISCOVERY_DOCUMENT);
    return new OidcClientConfig()
        .withId("om-client")
        .withSecret("om-secret")
        .withDiscoveryUri("file:" + discoveryDocument.toAbsolutePath())
        .withServerUrl(TEST_SERVER_URL)
        .withCallbackUrl(TEST_SERVER_URL + "/callback");
  }

  private AuthenticationCodeFlowHandler configuredHandler(OidcClientConfig oidcConfig) {
    AuthenticationConfiguration authConfig =
        new AuthenticationConfiguration()
            .withProvider(AuthProvider.CUSTOM_OIDC)
            .withOidcConfiguration(oidcConfig);
    return new AuthenticationCodeFlowHandler(
        authConfig, new AuthorizerConfiguration(), sessionService);
  }

  private static OidcCredentials providerLoginCredentials() {
    OidcCredentials credentials = new OidcCredentials();
    credentials.setAccessTokenObject(new BearerAccessToken("idp-access", 300, null));
    credentials.setRefreshTokenObject(
        new com.nimbusds.oauth2.sdk.token.RefreshToken("idp-refresh"));
    return credentials;
  }

  /** A real refresher whose only stub is the identity provider's token endpoint. */
  private static OidcProviderTokenRefresher providerAnswering(
      AtomicInteger calls, HTTPResponse tokenEndpointResponse) {
    return new OidcProviderTokenRefresher(
        grant ->
            new TokenRequest(
                URI.create("https://idp.example.com/token"),
                new ClientSecretBasic(new ClientID("om-client"), new Secret("om-secret")),
                grant),
        request -> {
          calls.incrementAndGet();
          return tokenEndpointResponse;
        });
  }

  private static HTTPResponse renewedResponse(String rotatedRefreshToken, String idToken) {
    String refreshToken =
        rotatedRefreshToken == null ? "" : ",\"refresh_token\":\"" + rotatedRefreshToken + "\"";
    String renewedIdToken = idToken == null ? "" : ",\"id_token\":\"" + idToken + "\"";
    return jsonResponse(
        200,
        "{\"access_token\":\"idp-access\",\"token_type\":\"Bearer\",\"expires_in\":300"
            + refreshToken
            + renewedIdToken
            + "}");
  }

  private static String providerIdToken(Instant expiresAt) {
    return new PlainJWT(
            new JWTClaimsSet.Builder()
                .subject(SESSION_USERNAME)
                .expirationTime(Date.from(expiresAt))
                .build())
        .serialize();
  }

  private static HTTPResponse jsonResponse(int status, String body) {
    HTTPResponse tokenResponse = new HTTPResponse(status);
    tokenResponse.setEntityContentType(ContentType.APPLICATION_JSON);
    tokenResponse.setBody(body);
    return tokenResponse;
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

  /** Lets handleLogin() build the provider authorize URL and reach resp.sendRedirect(). */
  private void stubProviderMetadataForLogin() {
    IOidcOpMetadataResolver resolver = mock(IOidcOpMetadataResolver.class);
    OIDCProviderMetadata metadata = mock(OIDCProviderMetadata.class);
    when(oidcConfiguration.getOpMetadataResolver()).thenReturn(resolver);
    when(resolver.load()).thenReturn(metadata);
    when(metadata.getAuthorizationEndpointURI())
        .thenReturn(URI.create("https://idp.example.com/authorize"));
  }

  /** The provider authorize URL handleLogin() redirected the browser to. */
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
    User user = userWithRoles("alice", "DataSteward").withEmail("alice@om.test").withIsAdmin(true);
    UserRepository userRepository = mock(UserRepository.class);
    AuthenticationCodeFlowHandler handler =
        handlerWithAuthorizer(
            new AuthorizerConfiguration()
                .withUseRolesFromProvider(true)
                .withAdminEmails(Set.of("alice@om.test")));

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

    // A syntactically valid but unsigned, claim-less token stands in for a front-channel token that
    // never passed through the provider's token endpoint. The callback carries it with no code.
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

  @Test
  void resolveOidcIdentity_fallsBackToLegacyClaimsWhenEmailClaimMissing() throws Exception {
    AuthenticationCodeFlowHandler handler = createEmailFirstHandler(null);
    setField(handler, "claimsMapping", Map.of());
    setField(handler, "claimsOrder", List.of("preferred_username"));
    setField(handler, "principalDomain", "openmetadata.org");

    Object identity =
        invokePrivateMethod(
            handler, "resolveOidcIdentity", Map.class, Map.of("preferred_username", "legacy-user"));

    assertFalse((Boolean) readRecordComponent(identity, "emailFirstFlow"));
    assertEquals("legacy-user", readRecordComponent(identity, "userName"));
    assertEquals("legacy-user@openmetadata.org", readRecordComponent(identity, "email"));
  }

  @Test
  void getOrCreateEmailFirstOidcUser_looksUpExistingUserByExactEmail() throws Exception {
    AuthenticationCodeFlowHandler handler = createEmailFirstHandler(null);
    User existing =
        new User()
            .withId(UUID.randomUUID())
            .withName("john_a1b2")
            .withEmail("john@y.com")
            .withDisplayName("John Y");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      UserRepository userRepository = mock(UserRepository.class);
      mockedEntity.when(Entity::getUserRepository).thenReturn(userRepository);
      when(userRepository.getActiveUserByEmailForAuth(eq("john@y.com"), any()))
          .thenReturn(existing);

      User resolved = invokeGetOrCreateEmailFirstOidcUser(handler, "john@y.com", "John Y");

      assertSame(existing, resolved);
      verify(userRepository).getActiveUserByEmailForAuth(eq("john@y.com"), any());
    }
  }

  @Test
  void getOrCreateEmailFirstOidcUser_rejectsUnregisteredUserWhenSelfSignupDisabled()
      throws Exception {
    AuthenticationCodeFlowHandler handler = createEmailFirstHandler(null);
    setField(handler, "authenticationConfiguration", selfSignupDisabledAuthConfig());

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      UserRepository userRepository = mock(UserRepository.class);
      mockedEntity.when(Entity::getUserRepository).thenReturn(userRepository);
      when(userRepository.getActiveUserByEmailForAuth(any(), any()))
          .thenThrow(new EntityNotFoundException("user not found"));

      org.openmetadata.service.security.AuthenticationException exception =
          assertThrows(
              org.openmetadata.service.security.AuthenticationException.class,
              () ->
                  invokeGetOrCreateEmailFirstOidcUser(handler, "newuser@company.com", "New User"));

      assertTrue(exception.getMessage().contains("User not registered"));
    }
  }

  @Test
  void getOrCreateEmailFirstOidcUser_rejectsDisallowedRegistrationDomain() throws Exception {
    AuthenticationCodeFlowHandler handler = createEmailFirstHandler(Set.of("company.com"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      UserRepository userRepository = mock(UserRepository.class);
      mockedEntity.when(Entity::getUserRepository).thenReturn(userRepository);
      when(userRepository.getActiveUserByEmailForAuth(any(), any()))
          .thenThrow(new EntityNotFoundException("user not found"));

      org.openmetadata.service.security.AuthenticationException exception =
          assertThrows(
              org.openmetadata.service.security.AuthenticationException.class,
              () -> invokeGetOrCreateEmailFirstOidcUser(handler, "intruder@other.org", "Intruder"));

      assertTrue(exception.getMessage().contains("not allowed for self-signup"));
    }
  }

  private AuthenticationConfiguration selfSignupDisabledAuthConfig() {
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getEnableSelfSignup()).thenReturn(false);
    when(authConfig.getEmailClaim()).thenReturn("email");
    return authConfig;
  }

  private AuthenticationCodeFlowHandler createEmailFirstHandler(Set<String> registrationDomains)
      throws Exception {
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getEnableSelfSignup()).thenReturn(true);
    when(authConfig.getEmailClaim()).thenReturn("email");

    AuthorizerConfiguration authzConfig = mock(AuthorizerConfiguration.class);
    when(authzConfig.getAdminPrincipals()).thenReturn(Set.of());
    when(authzConfig.getAllowedEmailRegistrationDomains()).thenReturn(registrationDomains);
    when(authzConfig.getDefaultOAuthRole()).thenReturn(null);

    sun.misc.Unsafe unsafe = getUnsafe();
    AuthenticationCodeFlowHandler handler =
        (AuthenticationCodeFlowHandler)
            unsafe.allocateInstance(AuthenticationCodeFlowHandler.class);
    setField(handler, "authenticationConfiguration", authConfig);
    setField(handler, "authorizerConfiguration", authzConfig);
    return handler;
  }

  private User invokeGetOrCreateEmailFirstOidcUser(
      AuthenticationCodeFlowHandler handler, String email, String displayName) throws Exception {
    return invokeGetOrCreateEmailFirstOidcUser(
        handler,
        new OidcIdentityResolver.ResolvedOidcIdentity(null, email, displayName, null, true));
  }

  private User invokeGetOrCreateEmailFirstOidcUser(
      AuthenticationCodeFlowHandler handler, OidcIdentityResolver.ResolvedOidcIdentity identity)
      throws Exception {
    return invokeUserProvisioning(
        handler, "getOrCreateEmailFirstOidcUser", identity, new HashMap<>());
  }

  private Object invokePrivateMethod(
      Object target, String methodName, Class<?> paramType, Object arg) throws Exception {
    Method method = target.getClass().getDeclaredMethod(methodName, paramType);
    method.setAccessible(true);
    try {
      return method.invoke(target, arg);
    } catch (InvocationTargetException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw e;
    }
  }

  @Test
  void validateAcrIfRequired_skipsWhenNotConfiguredOrBlank() {
    OidcConfiguration emptyConfig = new OidcConfiguration();
    JWTClaimsSet claimsWithoutAcr = new JWTClaimsSet.Builder().subject("alice").build();

    assertDoesNotThrow(
        () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(emptyConfig, claimsWithoutAcr));

    OidcConfiguration blankConfig = new OidcConfiguration();
    blankConfig.addCustomParam(AuthenticationCodeFlowHandler.ACR_VALUES_PARAM, "   ");
    assertDoesNotThrow(
        () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(blankConfig, claimsWithoutAcr));
    assertDoesNotThrow(
        () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(null, claimsWithoutAcr));
  }

  @Test
  void validateAcrIfRequired_acceptsMatchingSingleOrMultiValueAcr() {
    OidcConfiguration config = new OidcConfiguration();
    config.addCustomParam(
        AuthenticationCodeFlowHandler.ACR_VALUES_PARAM,
        "urn:domain.tld:idp:contract:password:multifactor  urn:domain.tld:idp:contract:webauthn");

    JWTClaimsSet firstMatch =
        new JWTClaimsSet.Builder()
            .subject("alice")
            .claim("acr", "urn:domain.tld:idp:contract:password:multifactor")
            .build();
    JWTClaimsSet secondMatch =
        new JWTClaimsSet.Builder()
            .subject("alice")
            .claim("acr", "urn:domain.tld:idp:contract:webauthn")
            .build();

    assertDoesNotThrow(
        () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(config, firstMatch));
    assertDoesNotThrow(
        () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(config, secondMatch));
  }

  @Test
  void validateAcrIfRequired_rejectsDowngradedMissingBlankAndNonStringAcr() {
    OidcConfiguration config = new OidcConfiguration();
    config.addCustomParam(
        AuthenticationCodeFlowHandler.ACR_VALUES_PARAM,
        "urn:domain.tld:idp:contract:password:multifactor");

    JWTClaimsSet downgraded =
        new JWTClaimsSet.Builder()
            .subject("alice")
            .claim("acr", "urn:domain.tld:idp:contract:password")
            .build();
    BadJWTException downgradeEx =
        assertThrows(
            BadJWTException.class,
            () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(config, downgraded));
    assertEquals(AuthenticationCodeFlowHandler.UNEXPECTED_ACR_CLAIM, downgradeEx.getMessage());

    JWTClaimsSet missing = new JWTClaimsSet.Builder().subject("alice").build();
    BadJWTException missingEx =
        assertThrows(
            BadJWTException.class,
            () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(config, missing));
    assertEquals(AuthenticationCodeFlowHandler.MISSING_ACR_CLAIM, missingEx.getMessage());

    JWTClaimsSet blank = new JWTClaimsSet.Builder().subject("alice").claim("acr", "   ").build();
    BadJWTException blankEx =
        assertThrows(
            BadJWTException.class,
            () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(config, blank));
    assertEquals(AuthenticationCodeFlowHandler.MISSING_ACR_CLAIM, blankEx.getMessage());

    JWTClaimsSet wrongCase =
        new JWTClaimsSet.Builder()
            .subject("alice")
            .claim("acr", "URN:DOMAIN.TLD:IDP:CONTRACT:PASSWORD:MULTIFACTOR")
            .build();
    BadJWTException wrongCaseEx =
        assertThrows(
            BadJWTException.class,
            () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(config, wrongCase));
    assertEquals(AuthenticationCodeFlowHandler.UNEXPECTED_ACR_CLAIM, wrongCaseEx.getMessage());

    JWTClaimsSet nonString =
        new JWTClaimsSet.Builder().subject("alice").claim("acr", List.of("mfa")).build();
    BadJWTException nonStringEx =
        assertThrows(
            BadJWTException.class,
            () -> AuthenticationCodeFlowHandler.validateAcrIfRequired(config, nonString));
    assertTrue(nonStringEx.getMessage().startsWith("Invalid JWT acr claim:"));
  }

  @Test
  void handleCallback_rejectsDowngradedAndMissingAcrBeforeActivatingSession() throws Exception {
    try (FakeOidcProvider provider = FakeOidcProvider.start()) {
      OidcClientConfig clientConfig =
          provider
              .confidentialClient()
              .withDisablePkce(true)
              .withCustomParams(
                  Map.of(
                      "customParamKey1",
                      AuthenticationCodeFlowHandler.ACR_VALUES_PARAM,
                      "customParamValue1",
                      "urn:mfa:required"));
      AuthenticationCodeFlowHandler handler =
          new AuthenticationCodeFlowHandler(
              FakeOidcProvider.securityConfigFor(clientConfig).getAuthenticationConfiguration(),
              new AuthorizerConfiguration(),
              sessionService);
      UserSession pendingSession =
          UserSession.builder()
              .id("pending-acr-session")
              .state("state-acr")
              .nonce("nonce-acr")
              .redirectUri("http://localhost:8585/auth/callback")
              .build();
      when(sessionService.getPendingSession(request, response))
          .thenReturn(Optional.of(pendingSession));
      when(request.getParameterMap())
          .thenReturn(Map.of("state", new String[] {"state-acr"}, "code", new String[] {"code-1"}));

      provider.issueIdTokenWithRefreshToken("nonce-acr", "alice@example.com", "urn:password:only");
      handler.handleCallback(request, response);

      verify(response).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
      assertTrue(
          captureOutputStream
              .getCapturedOutput()
              .contains(AuthenticationCodeFlowHandler.UNEXPECTED_ACR_CLAIM));
      verify(sessionService, never())
          .activatePendingSession(any(), any(), any(), any(), any(), any());

      CaptureServletOutputStream missingStream = new CaptureServletOutputStream();
      when(response.getOutputStream()).thenReturn(missingStream);
      provider.issueIdTokenWithRefreshToken("nonce-acr", "alice@example.com", null);
      handler.handleCallback(request, response);

      assertTrue(
          missingStream
              .getCapturedOutput()
              .contains(AuthenticationCodeFlowHandler.MISSING_ACR_CLAIM));
      verify(sessionService, never())
          .activatePendingSession(any(), any(), any(), any(), any(), any());
    }
  }

  @Test
  void buildOidcClient_preservesCustomAcrValuesForAzureClient() {
    OidcClientConfig clientConfig =
        new OidcClientConfig()
            .withType("azure")
            .withId("azure-client-id")
            .withSecret("azure-secret")
            .withTenant("tenant-id")
            .withDiscoveryUri(
                "https://login.microsoftonline.com/tenant-id/v2.0/.well-known/openid-configuration")
            .withCallbackUrl("https://om.test/callback")
            .withServerUrl("https://om.test")
            .withCustomParams(
                Map.of(
                    "customParamKey1",
                    AuthenticationCodeFlowHandler.ACR_VALUES_PARAM,
                    "customParamValue1",
                    "urn:mfa:required"));

    OidcClient built = AuthenticationCodeFlowHandler.buildOidcClient(clientConfig);

    assertEquals(
        Set.of("urn:mfa:required"),
        AuthenticationCodeFlowHandler.configuredAcrValues(built.getConfiguration()));
  }

  private Object readRecordComponent(Object record, String component) throws Exception {
    Method accessor = record.getClass().getDeclaredMethod(component);
    accessor.setAccessible(true);
    return accessor.invoke(record);
  }
}
