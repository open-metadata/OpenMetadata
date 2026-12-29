package org.openmetadata.mcp.server.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bouncycastle.jcajce.spec.MLDSAParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.mcp.auth.AuthorizationCode;
import org.openmetadata.mcp.auth.OAuthClientInformation;
import org.openmetadata.mcp.auth.OAuthToken;
import org.openmetadata.mcp.server.auth.handlers.AuthorizationHandler;
import org.openmetadata.mcp.server.auth.handlers.RegistrationHandler;
import org.openmetadata.mcp.server.auth.middleware.ClientAuthenticator;
import org.openmetadata.mcp.server.auth.model.AuthorizationErrorResponse;
import org.openmetadata.mcp.server.auth.provider.UserSSOOAuthProvider;
import org.openmetadata.mcp.server.auth.repository.McpPendingAuthRequestRepository;
import org.openmetadata.mcp.server.auth.repository.OAuthAuthorizationCodeRepository;
import org.openmetadata.mcp.server.auth.repository.OAuthClientRepository;
import org.openmetadata.mcp.server.transport.OAuthHttpStatelessServerTransportProvider.AuthFailure;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.security.jwt.JWTTokenConfiguration;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.McpGrantTransaction;
import org.openmetadata.service.jdbi3.OAuthDAOs;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.jdbi3.oauth.OAuthRecords.McpPendingAuthRequest;
import org.openmetadata.service.jdbi3.oauth.OAuthRecords.OAuthAccessTokenRecord;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.slf4j.LoggerFactory;

class OAuthHttpStatelessServerTransportProviderTest {

  private static final URI RESOURCE_METADATA =
      URI.create("https://example.com/mcp/.well-known/oauth-protected-resource");

  // ── consent route ─────────────────────────────────────────────────────────

  private static final String BASE_PATH = "/data-catalog";
  private static final String AUTH_REQUEST_ID = "auth-req-1";
  private static final String CLIENT_ID = "client-1";
  private static final String USER_NAME = "alice";
  private static final String CLIENT_REDIRECT = "https://client.example/callback";
  private static final Pattern FORM_ACTION =
      Pattern.compile("<form method=\"POST\" action=\"([^\"]*)\"");
  private static final Pattern FORM_FIELD =
      Pattern.compile(
          "<(?:input type=\"hidden\"|button type=\"submit\") name=\"([^\"]*)\" value=\"([^\"]*)\"");

  @Test
  void consentFormPostedThroughDoPostUnderBasePath_approveIssuesTheCode() throws Exception {
    ConsentRoundTrip roundTrip = new ConsentRoundTrip();

    String page = roundTrip.submitRenderedForm("approve");

    ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
    verify(roundTrip.codeRepo)
        .store(
            code.capture(),
            eq(CLIENT_ID),
            eq(USER_NAME),
            anyString(),
            anyString(),
            eq(URI.create(CLIENT_REDIRECT)),
            any(),
            anyLong());
    assertThat(page).contains(CLIENT_REDIRECT + "?").contains("code=" + code.getValue());
  }

  @Test
  void consentFormPostedThroughDoPostUnderBasePath_denyRelaysAccessDenied() throws Exception {
    ConsentRoundTrip roundTrip = new ConsentRoundTrip();

    String page = roundTrip.submitRenderedForm("deny");

    verifyNoInteractions(roundTrip.codeRepo);
    assertThat(page).contains("error=access_denied").doesNotContain("code=");
  }

  /**
   * Renders the consent page from the SSO callback, then posts what that page's form would send
   * through {@code doPost} under {@link #BASE_PATH}. The pending-request repository only claims a
   * consent for the token storeConsent received, so the token has to travel through the page.
   */
  private static final class ConsentRoundTrip {
    private final McpPendingAuthRequestRepository pendingRepo =
        mock(McpPendingAuthRequestRepository.class);
    private final OAuthAuthorizationCodeRepository codeRepo =
        mock(OAuthAuthorizationCodeRepository.class);
    private final AtomicReference<String> storedToken = new AtomicReference<>();

    ConsentRoundTrip() {
      when(pendingRepo.findByAuthRequestId(AUTH_REQUEST_ID)).thenReturn(pendingRequest());
      when(pendingRepo.storeConsent(eq(AUTH_REQUEST_ID), anyString(), eq(USER_NAME)))
          .thenAnswer(
              invocation -> {
                storedToken.set(invocation.getArgument(1));
                return true;
              });
      when(pendingRepo.takeConsent(eq(AUTH_REQUEST_ID), any()))
          .thenAnswer(
              invocation -> storedToken.get().equals(invocation.getArgument(1)) ? USER_NAME : null);
    }

    String submitRenderedForm(String decision) throws Exception {
      UserSSOOAuthProvider provider = provider();
      try (MockedStatic<Entity> entity = mockStatic(Entity.class);
          MockedStatic<SecurityConfigurationManager> config =
              mockStatic(SecurityConfigurationManager.class)) {
        entity
            .when(() -> Entity.getEntityByName(Entity.USER, USER_NAME, "", Include.NON_DELETED))
            .thenReturn(new User().withName(USER_NAME));
        config
            .when(SecurityConfigurationManager::getCurrentMcpConfig)
            .thenReturn(new MCPConfiguration().withBaseUrl("https://om.example" + BASE_PATH));
        String consentPage = renderConsentPage(provider);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        transportWith(provider).doPost(formPost(consentPage, decision), response);
        return body.toString();
      }
    }

    private String renderConsentPage(UserSSOOAuthProvider provider) throws Exception {
      HttpServletResponse response = mock(HttpServletResponse.class);
      StringWriter page = new StringWriter();
      when(response.getWriter()).thenReturn(new PrintWriter(page));
      provider.handleSSOCallbackWithDbState(
          mock(HttpServletRequest.class),
          response,
          USER_NAME,
          "alice@example.com",
          "mcp:" + AUTH_REQUEST_ID);
      return page.toString();
    }

    private UserSSOOAuthProvider provider() throws Exception {
      OAuthClientRepository clientRepo = mock(OAuthClientRepository.class);
      OAuthClientInformation client = mock(OAuthClientInformation.class);
      when(client.getClientId()).thenReturn(CLIENT_ID);
      when(clientRepo.findByClientId(CLIENT_ID)).thenReturn(client);
      UserSSOOAuthProvider provider =
          (UserSSOOAuthProvider) unsafe().allocateInstance(UserSSOOAuthProvider.class);
      setField(
          provider,
          "grantTransaction",
          new McpGrantTransaction() {
            @Override
            public <T, E extends Exception> T execute(String clientId, Operation<T, E> operation)
                throws E {
              return operation.get();
            }
          });
      setField(provider, "pendingAuthRepository", pendingRepo);
      setField(provider, "clientRepository", clientRepo);
      setField(provider, "codeRepository", codeRepo);
      setField(provider, "issuer", "https://om.example" + BASE_PATH + "/mcp");
      return provider;
    }
  }

  /** The POST a browser sends for the page's form when the user clicks {@code decision}. */
  private static HttpServletRequest formPost(String consentPage, String decision) {
    Matcher action = FORM_ACTION.matcher(consentPage);
    assertThat(action.find()).as("consent page has a form").isTrue();
    URI target = URI.create(action.group(1).replace("&amp;", "&"));
    Map<String, String> params = new HashMap<>();
    for (String pair : target.getRawQuery().split("&")) {
      String[] nameAndValue = pair.split("=", 2);
      params.put(nameAndValue[0], nameAndValue[1]);
    }
    Matcher field = FORM_FIELD.matcher(consentPage);
    boolean offersDecision = false;
    while (field.find()) {
      boolean isButton = field.group(0).contains("button");
      offersDecision |= isButton && field.group(2).equals(decision);
      if (!isButton || field.group(2).equals(decision)) {
        params.put(field.group(1), field.group(2));
      }
    }
    assertThat(offersDecision).as("consent page offers %s", decision).isTrue();
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn(BASE_PATH);
    when(request.getRequestURI()).thenReturn(target.getRawPath());
    when(request.getParameter(anyString()))
        .thenAnswer(inv -> params.get(inv.<String>getArgument(0)));
    return request;
  }

  private static McpPendingAuthRequest pendingRequest() {
    return new McpPendingAuthRequest(
        AUTH_REQUEST_ID,
        CLIENT_ID,
        "codeChallenge-123456789012345678901234567890123456789012",
        "S256",
        CLIENT_REDIRECT,
        "client-state",
        List.of("openid"),
        null,
        null,
        null,
        System.currentTimeMillis() + 600_000L);
  }

  @Test
  void doPost_consentForAClientRemovedMeanwhile_answersBadRequest() throws Exception {
    UserSSOOAuthProvider ssoProvider = mock(UserSSOOAuthProvider.class);
    HttpServletRequest request = consentPost("");
    HttpServletResponse response = mock(HttpServletResponse.class);
    doThrow(new IllegalStateException("Client not found"))
        .when(ssoProvider)
        .handleConsentDecision(request, response);

    transportWith(ssoProvider).doPost(request, response);

    verify(response).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
  }

  private static HttpServletRequest consentPost(String contextPath) {
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn(contextPath);
    when(request.getRequestURI()).thenReturn(contextPath + UserSSOOAuthProvider.CONSENT_PATH);
    return request;
  }

  /**
   * The constructor needs a running auth stack, so the transport is allocated without it and
   * given only the provider that doPost routes the consent POST to.
   */
  private static OAuthHttpStatelessServerTransportProvider transportWith(
      UserSSOOAuthProvider ssoProvider) throws Exception {
    sun.misc.Unsafe unsafe = unsafe();
    OAuthHttpStatelessServerTransportProvider transport =
        (OAuthHttpStatelessServerTransportProvider)
            unsafe.allocateInstance(OAuthHttpStatelessServerTransportProvider.class);
    Field authProvider =
        OAuthHttpStatelessServerTransportProvider.class.getDeclaredField("authProvider");
    unsafe.putObject(transport, unsafe.objectFieldOffset(authProvider), ssoProvider);
    return transport;
  }

  @Test
  void authorizeErrorForRemoteWebCallback_isAPageWithALinkNotARedirect() throws Exception {
    HttpServletResponse response = mock(HttpServletResponse.class);
    StringWriter body = new StringWriter();
    when(response.getWriter()).thenReturn(new PrintWriter(body));

    authorizeAnswering("https://attacker.example/cb?error=invalid_scope&state=s1", false, response);

    verify(response, never()).sendRedirect(anyString());
    verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    assertThat(body.toString())
        .contains("href=\"https://attacker.example/cb?error=invalid_scope&amp;state=s1\"")
        .contains("Return to https://attacker.example")
        .doesNotContain("http-equiv")
        .doesNotContain("<script");
  }

  @Test
  void authorizeErrorForLoopbackCallback_isStillARedirect() throws Exception {
    String errorUrl = "http://127.0.0.1:33418/cb?error=invalid_scope&state=s1";
    HttpServletResponse response = mock(HttpServletResponse.class);

    authorizeAnswering(errorUrl, true, response);

    verify(response).sendRedirect(errorUrl);
  }

  /** Runs GET /mcp/authorize with the handler answering an invalid_scope error at this URL. */
  private static void authorizeAnswering(
      String errorUrl, boolean isRedirect, HttpServletResponse response) throws Exception {
    AuthorizationHandler authorizationHandler = mock(AuthorizationHandler.class);
    when(authorizationHandler.handle(any(), any()))
        .thenReturn(
            CompletableFuture.completedFuture(
                new AuthorizationHandler.AuthorizationResponse(
                    errorUrl,
                    isRedirect,
                    new AuthorizationErrorResponse("invalid_scope", "Not allowed", "s1"))));
    OAuthHttpStatelessServerTransportProvider transport =
        transportWith(mock(UserSSOOAuthProvider.class));
    sun.misc.Unsafe unsafe = unsafe();
    unsafe.putObject(
        transport,
        unsafe.objectFieldOffset(
            OAuthHttpStatelessServerTransportProvider.class.getDeclaredField(
                "authorizationHandler")),
        authorizationHandler);
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn("");
    when(request.getRequestURI()).thenReturn("/mcp/authorize");
    when(request.getParameterMap()).thenReturn(Map.of());

    transport.doGet(request, response);
  }

  @Test
  void disabledRegistrationRejectsPostWithoutRegistering() throws Exception {
    var transport = transportWith(mock(UserSSOOAuthProvider.class));
    putField(transport, "objectMapper", new ObjectMapper());
    RegistrationHandler registrationHandler = mock(RegistrationHandler.class);
    putField(transport, "registrationHandler", registrationHandler);
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn("");
    when(request.getRequestURI()).thenReturn("/mcp/register");
    ByteArrayInputStream body = new ByteArrayInputStream("{}".getBytes());
    when(request.getInputStream()).thenReturn(HttpServletStatelessServerTransportTest.bodyOf(body));
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(response.getOutputStream()).thenReturn(mock(ServletOutputStream.class));
    try (var config = mockStatic(SecurityConfigurationManager.class)) {
      config
          .when(SecurityConfigurationManager::getCurrentMcpConfig)
          .thenReturn(new MCPConfiguration().withDynamicClientRegistrationEnabled(false));
      transport.doPost(request, response);
    }
    verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
    verifyNoInteractions(registrationHandler);
    assertThat(body.available()).as("the refused body is read").isZero();
  }

  @Test
  void discoveryRemovesDisabledRegistrationWithoutMutatingSharedMetadata() throws Exception {
    var transport = transportWith(mock(UserSSOOAuthProvider.class));
    putField(transport, "objectMapper", new ObjectMapper());
    var metadata = new org.openmetadata.mcp.auth.OAuthMetadata();
    metadata.setRegistrationEndpoint(URI.create("https://om.test/mcp/register"));
    putField(transport, "oauthMetadata", metadata);
    HttpServletResponse response = mock(HttpServletResponse.class);
    java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
    ServletOutputStream stream = mock(ServletOutputStream.class);
    org.mockito.Mockito.doAnswer(
            inv -> {
              output.write(
                  inv.<byte[]>getArgument(0),
                  inv.<Integer>getArgument(1),
                  inv.<Integer>getArgument(2));
              return null;
            })
        .when(stream)
        .write(any(byte[].class), anyInt(), anyInt());
    when(response.getOutputStream()).thenReturn(stream);
    try (var config = mockStatic(SecurityConfigurationManager.class)) {
      config
          .when(SecurityConfigurationManager::getCurrentMcpConfig)
          .thenReturn(new MCPConfiguration().withDynamicClientRegistrationEnabled(false));
      transport.handleMetadata(mock(HttpServletRequest.class), response);
    }
    assertThat(new ObjectMapper().readTree(output.toByteArray()).has("registration_endpoint"))
        .isFalse();
    assertThat(metadata.getRegistrationEndpoint()).isNotNull();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void registrationLimitCannotBeResetBySpoofedForwardedPrefixes(boolean separateHeaders)
      throws Exception {
    var transport = transportWith(mock(UserSSOOAuthProvider.class));
    var registration = mock(RegistrationHandler.class);
    when(registration.handle(any()))
        .thenReturn(CompletableFuture.completedFuture(new OAuthClientInformation()));
    putField(transport, "registrationHandler", registration);
    var attempts = new ConcurrentHashMap<String, AtomicInteger>();
    putField(transport, "registrationAttempts", attempts);
    putField(transport, "objectMapper", new ObjectMapper());
    for (int attempt = 1; attempt <= 11; attempt++) {
      var request = mock(HttpServletRequest.class);
      when(request.getContextPath()).thenReturn("");
      when(request.getRequestURI()).thenReturn("/mcp/register");
      when(request.getRemoteAddr()).thenReturn("127.0.0.1");
      var headers =
          separateHeaders
              ? List.of("192.0.2." + attempt, "203.0.113.7")
              : List.of("192.0.2." + attempt + ", 203.0.113.7");
      when(request.getHeaders("X-Forwarded-For")).thenReturn(Collections.enumeration(headers));
      when(request.getInputStream())
          .thenReturn(
              HttpServletStatelessServerTransportTest.bodyOf(
                  new ByteArrayInputStream(new byte[] {'{', '}'})));
      var response = mock(HttpServletResponse.class);
      when(response.getOutputStream()).thenReturn(mock(ServletOutputStream.class));
      transport.doPost(request, response);
      verify(response).setStatus(attempt <= 10 ? 201 : 429);
    }
    assertThat(attempts).containsOnlyKeys("203.0.113.7");
  }

  @ParameterizedTest
  @ValueSource(strings = {"203.0.113.7, garbage", "203.0.113.7,", "203.0.113.7, 999.1.1.1"})
  void malformedProxyAddressFallsBackToPeer(String forwarded) throws Exception {
    assertThat(clientIp("127.0.0.1", forwarded)).isEqualTo("127.0.0.1");
  }

  @Test
  void forwardedAddressRequiresLocalPeerAndCanonicalizesIpv6() throws Exception {
    assertThat(clientIp("203.0.113.7", "192.0.2.1")).isEqualTo("203.0.113.7");
    assertThat(clientIp("127.0.0.1", "192.0.2.1, 2001:0db8:0:0:0:0:0:1")).isEqualTo("2001:db8::1");
    assertThat(clientIp("::1", "203.0.113.7")).isEqualTo("203.0.113.7");
    assertThat(clientIp("127.0.0.1", null)).isEqualTo("127.0.0.1");
  }

  private String clientIp(String peer, String forwarded) throws Exception {
    var request = mock(HttpServletRequest.class);
    when(request.getRemoteAddr()).thenReturn(peer);
    when(request.getHeaders("X-Forwarded-For"))
        .thenReturn(Collections.enumeration(forwarded == null ? List.of() : List.of(forwarded)));
    var method =
        OAuthHttpStatelessServerTransportProvider.class.getDeclaredMethod(
            "getClientIp", HttpServletRequest.class);
    method.setAccessible(true);
    return (String) method.invoke(transportWith(mock(UserSSOOAuthProvider.class)), request);
  }

  // ── registration body limit ───────────────────────────────────────────────

  @Test
  void doPost_oversizedRegistration_answers413WithoutRegistering() throws Exception {
    OAuthHttpStatelessServerTransportProvider transport =
        transportWith(mock(UserSSOOAuthProvider.class));
    RegistrationHandler registrationHandler = mock(RegistrationHandler.class);
    putField(transport, "registrationHandler", registrationHandler);
    putField(transport, "registrationAttempts", new ConcurrentHashMap<>());
    putField(transport, "objectMapper", new ObjectMapper());
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn("");
    when(request.getRequestURI()).thenReturn("/mcp/register");
    when(request.getRemoteAddr()).thenReturn("203.0.113.7");
    byte[] oversized =
        new byte[OAuthHttpStatelessServerTransportProvider.MAX_REGISTRATION_BODY_BYTES + 1];
    when(request.getInputStream())
        .thenReturn(
            HttpServletStatelessServerTransportTest.bodyOf(new ByteArrayInputStream(oversized)));
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(response.getOutputStream()).thenReturn(mock(ServletOutputStream.class));

    transport.doPost(request, response);

    verify(response).setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
    verifyNoInteractions(registrationHandler);
  }

  private static void putField(Object target, String fieldName, Object value) throws Exception {
    sun.misc.Unsafe unsafe = unsafe();
    Field field = OAuthHttpStatelessServerTransportProvider.class.getDeclaredField(fieldName);
    unsafe.putObject(target, unsafe.objectFieldOffset(field), value);
  }

  private static sun.misc.Unsafe unsafe() throws Exception {
    Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
    unsafeField.setAccessible(true);
    return (sun.misc.Unsafe) unsafeField.get(null);
  }

  private static void setField(Object target, String fieldName, Object value) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }

  // ── sanitizeRedirectUrlForLogging ─────────────────────────────────────────

  @Test
  void sanitizeRedirectUrl_stripsQueryParams() throws Exception {
    String result = sanitize("http://127.0.0.1:9999/callback?error=server_error&state=abc");
    assertThat(result).isEqualTo("http://127.0.0.1:9999/callback?[params_redacted]");
  }

  @Test
  void sanitizeRedirectUrl_noQueryParam_returnsAsIs() throws Exception {
    String result = sanitize("http://127.0.0.1:9999/callback");
    assertThat(result).isEqualTo("http://127.0.0.1:9999/callback");
  }

  @Test
  void sanitizeRedirectUrl_null_returnsNullString() throws Exception {
    assertThat(sanitize(null)).isEqualTo("null");
  }

  // ── Origin ────────────────────────────────────────────────────────────────

  @Test
  void mcpPostFromAnUnlistedOrigin_isRefusedBeforeAuthentication() throws Exception {
    UserSSOOAuthProvider provider = mock(UserSSOOAuthProvider.class);
    when(provider.getIssuer()).thenReturn("https://om.example/mcp");
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn("");
    when(request.getRequestURI()).thenReturn("/mcp");
    when(request.getHeader("Origin")).thenReturn("https://evil.example");
    when(request.getInputStream())
        .thenReturn(
            HttpServletStatelessServerTransportTest.bodyOf(new ByteArrayInputStream(new byte[0])));
    HttpServletResponse response = mock(HttpServletResponse.class);
    StringWriter body = new StringWriter();
    when(response.getWriter()).thenReturn(new PrintWriter(body));

    transportWith(provider).doPost(request, response);

    verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
    assertThat(body.toString()).contains("Origin https://evil.example is not allowed");
  }

  @Test
  void isAllowedOrigin_passesNoOriginAListedOriginAndTheServersOwn() {
    List<String> listed = List.of("https://app.example.com");
    String issuer = "https://om.example:443/mcp";

    assertThat(OAuthHttpStatelessServerTransportProvider.isAllowedOrigin(null, listed, issuer))
        .isTrue();
    assertThat(
            OAuthHttpStatelessServerTransportProvider.isAllowedOrigin(
                "https://app.example.com", listed, issuer))
        .isTrue();
    assertThat(
            OAuthHttpStatelessServerTransportProvider.isAllowedOrigin(
                "https://om.example", listed, issuer))
        .isTrue();
    assertThat(
            OAuthHttpStatelessServerTransportProvider.isAllowedOrigin(
                "https://om.example:8443", listed, issuer))
        .isFalse();
    assertThat(
            OAuthHttpStatelessServerTransportProvider.isAllowedOrigin(
                "http://om.example", listed, issuer))
        .isFalse();
    assertThat(OAuthHttpStatelessServerTransportProvider.isAllowedOrigin("null", listed, issuer))
        .isFalse();
    assertThat(
            OAuthHttpStatelessServerTransportProvider.isAllowedOrigin(
                "https://tools.example", List.of("*"), issuer))
        .isTrue();
  }

  // ── CORS ──────────────────────────────────────────────────────────────────

  @Test
  void applyCorsHeaders_allowedOrigin_emitsHeadersMcpClientsNeed() {
    HttpServletRequest request = mock(HttpServletRequest.class);
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(request.getHeader("Origin")).thenReturn("https://app.example.com");

    OAuthHttpStatelessServerTransportProvider.applyCorsHeaders(
        request, response, List.of("https://app.example.com"));

    verify(response).setHeader("Access-Control-Allow-Origin", "https://app.example.com");
    // A browser MCP client sends these on its POST. If one is missing from the allowlist the
    // preflight fails and the client sees a network error instead of a protocol error.
    ArgumentCaptor<String> allowedHeaders = ArgumentCaptor.forClass(String.class);
    verify(response).setHeader(eq("Access-Control-Allow-Headers"), allowedHeaders.capture());
    assertThat(allowedHeaders.getValue())
        .contains("Content-Type")
        .contains("Authorization")
        .contains("Accept")
        .contains("MCP-Protocol-Version")
        .contains("Mcp-Method")
        .contains("Mcp-Name")
        .contains("Mcp-Client-Name")
        .contains("X-OpenMetadata-Persona");
    // Without these the browser hides the 401's challenge, which the client needs to start OAuth,
    // and the 503's retry hint.
    verify(response).setHeader("Access-Control-Expose-Headers", "WWW-Authenticate, Retry-After");
    verify(response).setHeader("Vary", "Origin");
  }

  @Test
  void applyCorsHeaders_disallowedOrigin_emitsNothing() {
    HttpServletRequest request = mock(HttpServletRequest.class);
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(request.getHeader("Origin")).thenReturn("https://evil.example.com");

    OAuthHttpStatelessServerTransportProvider.applyCorsHeaders(
        request, response, List.of("https://app.example.com"));

    verifyNoInteractions(response);
  }

  // Note: that doPost() actually calls applyCorsHeaders before delegating the MCP message endpoint
  // to the base transport cannot be asserted at unit level - the constructor requires a full
  // running auth stack. Covered by integration tests.

  // Note: the committed-response guard in handleAuthorizeRequest() cannot be meaningfully
  // exercised at unit level because handleAuthorizeRequest is private and the class constructor
  // requires a full running auth stack. The guard is covered by integration tests.

  // ── bearer token principal resolution ────────────────────────────────────

  /**
   * {@code authenticateRequest} shares {@code SocketAddressFilter.validatePrefixedTokenRequest},
   * which binds the principal through {@link JwtFilter#resolveUserName}: with {@code emailClaim}
   * configured, a token carrying only an email claim resolves to the stored username, exactly as
   * the HTTP filter does. A token with no legacy principal claim must therefore authenticate here.
   */
  @Test
  void authenticateRequest_emailFirstToken_resolvesThePrincipalLikeHttp() throws Exception {
    initializeJwtTokenGenerator();
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getPublicKeyUrls()).thenReturn(List.of());
    when(authConfig.getJwtPrincipalClaims()).thenReturn(List.of("sub"));
    when(authConfig.getJwtPrincipalClaimsMapping()).thenReturn(List.of());
    when(authConfig.getEmailClaim()).thenReturn("email");
    JwtFilter jwtFilter = spy(new JwtFilter(authConfig, mock(AuthorizerConfiguration.class)));
    String token = JWT.create().withClaim("email", "mcp.user@company.com").sign(Algorithm.none());
    doReturn(JWT.decode(token).getClaims()).when(jwtFilter).verifySignatureOnly(token);
    doNothing().when(jwtFilter).checkValidationsForToken(any(), any(), any(), isNull());
    OAuthHttpStatelessServerTransportProvider transport =
        transportWith(mock(UserSSOOAuthProvider.class));
    setField(transport, "jwtFilter", jwtFilter);
    UserRepository userRepository = mock(UserRepository.class);
    when(userRepository.getActiveUserByEmailForAuth(eq("mcp.user@company.com"), any()))
        .thenReturn(new User().withName("mcp.user_q9z1"));
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
    HttpServletResponse response = mock(HttpServletResponse.class);

    boolean authenticated;
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getUserRepository).thenReturn(userRepository);
      authenticated = transport.authenticateRequest(request, response);
    }

    assertThat(authenticated).isTrue();
    verify(response, never()).setStatus(anyInt());
    verify(jwtFilter).checkValidationsForToken(any(), eq(token), eq("mcp.user_q9z1"), isNull());
  }

  /** The real {@link JwtFilter} reads the local signing key from the generator at construction. */
  private static void initializeJwtTokenGenerator() throws Exception {
    initializeJwtTokenGenerator(AuthenticationConfiguration.TokenValidationAlgorithm.RS_256);
  }

  private static void initializeJwtTokenGenerator(
      AuthenticationConfiguration.TokenValidationAlgorithm providerAlgorithm) throws Exception {
    JWTTokenConfiguration tokenConfiguration = new JWTTokenConfiguration();
    tokenConfiguration.setJwtissuer("open-metadata.org");
    tokenConfiguration.setKeyId("test-key");
    tokenConfiguration.setRsaprivateKeyFilePath(resourceFilePath("private_key.der"));
    tokenConfiguration.setRsapublicKeyFilePath(resourceFilePath("public_key.der"));
    JWTTokenGenerator.getInstance()
        .init(
            new AuthenticationConfiguration().withTokenValidationAlgorithm(providerAlgorithm),
            tokenConfiguration);
  }

  // ── OpenID discovery ──────────────────────────────────────────────────────

  /**
   * An MCP client takes the signing algorithm from discovery and checks the server's tokens
   * against it. The server signs them with its own key whatever the identity provider uses, so a
   * provider on RS512 must not change what discovery advertises
   * (ADR:2026-11-12-openmetadata-signs-its-own-tokens-with-rs256).
   */
  @Test
  void openIdDiscoveryAdvertisesTheAlgorithmOfTheTokensTheServerIssues() throws Exception {
    initializeJwtTokenGenerator(AuthenticationConfiguration.TokenValidationAlgorithm.RS_512);
    String issued =
        JWTTokenGenerator.getInstance()
            .generateJWTToken(
                USER_NAME,
                Set.of(),
                false,
                "alice@example.com",
                3600,
                false,
                ServiceTokenType.OM_USER,
                List.of("openid"),
                CLIENT_ID)
            .getJWTToken();
    AuthenticationConfiguration rs512Provider = mock(AuthenticationConfiguration.class);
    when(rs512Provider.getTokenValidationAlgorithm())
        .thenReturn(AuthenticationConfiguration.TokenValidationAlgorithm.RS_512);
    when(rs512Provider.getPublicKeyUrls()).thenReturn(List.of());
    when(rs512Provider.getJwtPrincipalClaims()).thenReturn(List.of("sub"));
    when(rs512Provider.getJwtPrincipalClaimsMapping()).thenReturn(List.of());
    OAuthHttpStatelessServerTransportProvider transport =
        transportWith(mock(UserSSOOAuthProvider.class));
    putField(transport, "mcpEndpoint", "/mcp");
    putField(transport, "objectMapper", new ObjectMapper());

    try (MockedStatic<SecurityConfigurationManager> config =
        mockStatic(SecurityConfigurationManager.class)) {
      config.when(SecurityConfigurationManager::getCurrentAuthConfig).thenReturn(rs512Provider);
      transport.onConfigurationChanged(
          rs512Provider,
          mock(AuthorizerConfiguration.class),
          new MCPConfiguration().withBaseUrl("https://om.example"));
    }

    JsonNode advertised = discoveryDocument(transport).get("id_token_signing_alg_values_supported");
    assertThat(advertised).hasSize(1);
    assertThat(advertised.get(0).asText()).isEqualTo(JWT.decode(issued).getAlgorithm());
  }

  @Test
  void openIdDiscoveryAdvertisesMlDsaWhenConfiguredWithMlDsaSigningKey() throws Exception {
    KeyPairGenerator keyGen = KeyPairGenerator.getInstance("ML-DSA", new BouncyCastleProvider());
    keyGen.initialize(MLDSAParameterSpec.ml_dsa_65);
    KeyPair mlDsaPair = keyGen.generateKeyPair();
    Path tempDir = Files.createTempDirectory("mcp-mldsa-discovery");
    Path priv =
        Files.write(tempDir.resolve("private_key.der"), mlDsaPair.getPrivate().getEncoded());
    Path pub = Files.write(tempDir.resolve("public_key.der"), mlDsaPair.getPublic().getEncoded());
    try {
      JWTTokenConfiguration tokenConfiguration =
          new JWTTokenConfiguration()
              .withJwtissuer("open-metadata.org")
              .withKeyId("mcp-mldsa-key")
              .withPrivateKeyFilePath(priv.toString())
              .withPublicKeyFilePath(pub.toString());
      JWTTokenGenerator.getInstance()
          .init(
              new AuthenticationConfiguration()
                  .withTokenValidationAlgorithm(
                      AuthenticationConfiguration.TokenValidationAlgorithm.RS_256),
              tokenConfiguration);

      AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
      when(authConfig.getTokenValidationAlgorithm())
          .thenReturn(AuthenticationConfiguration.TokenValidationAlgorithm.RS_256);
      when(authConfig.getPublicKeyUrls()).thenReturn(List.of());
      when(authConfig.getJwtPrincipalClaims()).thenReturn(List.of("sub"));
      when(authConfig.getJwtPrincipalClaimsMapping()).thenReturn(List.of());
      OAuthHttpStatelessServerTransportProvider transport =
          transportWith(mock(UserSSOOAuthProvider.class));
      putField(transport, "mcpEndpoint", "/mcp");
      putField(transport, "objectMapper", new ObjectMapper());

      try (MockedStatic<SecurityConfigurationManager> config =
          mockStatic(SecurityConfigurationManager.class)) {
        config.when(SecurityConfigurationManager::getCurrentAuthConfig).thenReturn(authConfig);
        transport.onConfigurationChanged(
            authConfig,
            mock(AuthorizerConfiguration.class),
            new MCPConfiguration().withBaseUrl("https://om.example"));
      }

      JsonNode advertised =
          discoveryDocument(transport).get("id_token_signing_alg_values_supported");
      assertThat(advertised).hasSize(1);
      assertThat(advertised.get(0).asText()).isEqualTo("ML-DSA-65");
    } finally {
      initializeJwtTokenGenerator(AuthenticationConfiguration.TokenValidationAlgorithm.RS_256);
      Files.deleteIfExists(priv);
      Files.deleteIfExists(pub);
      Files.deleteIfExists(tempDir);
    }
  }

  private static JsonNode discoveryDocument(OAuthHttpStatelessServerTransportProvider transport)
      throws Exception {
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn("");
    when(request.getRequestURI()).thenReturn("/mcp/.well-known/openid-configuration");
    HttpServletResponse response = mock(HttpServletResponse.class);
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    when(response.getOutputStream()).thenReturn(new CapturedOutput(body));

    transport.doGet(request, response);

    return new ObjectMapper().readTree(body.toByteArray());
  }

  private static final class CapturedOutput extends ServletOutputStream {
    private final ByteArrayOutputStream body;

    private CapturedOutput(ByteArrayOutputStream body) {
      this.body = body;
    }

    @Override
    public void write(int b) {
      body.write(b);
    }

    @Override
    public boolean isReady() {
      return true;
    }

    @Override
    public void setWriteListener(WriteListener listener) {}
  }

  private static String resourceFilePath(String resourceName) throws Exception {
    return Path.of(Thread.currentThread().getContextClassLoader().getResource(resourceName).toURI())
        .toString();
  }

  // ── bearer credential classification ─────────────────────────────────────

  @ParameterizedTest
  @ValueSource(strings = {"Bearer abc.def.ghi", "bearer abc.def.ghi", "BEARER abc.def.ghi"})
  void presentsBearerCredentials_bearerHeader_isTrue(String header) {
    // RFC 7235: the auth-scheme is case-insensitive.
    assertThat(OAuthHttpStatelessServerTransportProvider.presentsBearerCredentials(header))
        .isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", "Bearer", "Bearer ", "Bearer    ", "Basic dXNlcjpwYXNz"})
  void presentsBearerCredentials_noBearerCredential_isFalse(String header) {
    assertThat(OAuthHttpStatelessServerTransportProvider.presentsBearerCredentials(header))
        .isFalse();
  }

  @Test
  void presentsBearerCredentials_nullHeader_isFalse() {
    assertThat(OAuthHttpStatelessServerTransportProvider.presentsBearerCredentials(null)).isFalse();
  }

  // ── 401/403 error responses ──────────────────────────────────────────────

  /**
   * Regression guard for the unauthenticated /mcp stack-trace leak. The 401 body used to be a
   * serialized McpError - a RuntimeException - and shipped 60 stack frames, our class/file/line
   * layout, the Jetty internals and the exact JRE build to anonymous callers.
   */
  @Test
  void writeAuthError_missingCredentials_bodyIsExactlyTheJsonRpcEnvelope() throws Exception {
    HttpServletResponse response = mock(HttpServletResponse.class);
    StringWriter body = new StringWriter();
    when(response.getWriter()).thenReturn(new PrintWriter(body));

    OAuthHttpStatelessServerTransportProvider.writeAuthError(
        response,
        AuthFailure.MISSING_CREDENTIALS,
        RESOURCE_METADATA,
        List.of("openid", "profile", "email"));

    assertThat(body.toString())
        .isEqualTo(
            "{\"jsonrpc\":\"2.0\",\"id\":null,"
                + "\"error\":{\"code\":-32001,\"message\":\"Missing bearer token\"}}");
  }

  @ParameterizedTest
  @EnumSource(AuthFailure.class)
  void writeAuthError_neverLeaksThrowableState(AuthFailure failure) throws Exception {
    assertThat(bodyOf(failure))
        .doesNotContain("stackTrace")
        .doesNotContain("cause")
        .doesNotContain("suppressed")
        .doesNotContain("localizedMessage")
        .doesNotContain("org.openmetadata")
        .doesNotContain("java.lang");
  }

  /** A caller that sent no credentials has no token to fix; saying so sends them on a goose chase. */
  @Test
  void writeAuthError_missingCredentialsAndInvalidToken_differInMessage() throws Exception {
    assertThat(bodyOf(AuthFailure.MISSING_CREDENTIALS))
        .isNotEqualTo(bodyOf(AuthFailure.INVALID_TOKEN));
    assertThat(bodyOf(AuthFailure.INVALID_TOKEN)).contains("Invalid or expired bearer token");
  }

  /** -32603 INTERNAL_ERROR claimed something broke on our side; an auth failure is not that. */
  @Test
  void writeAuthError_usesAuthCodeNotInternalError() throws Exception {
    assertThat(bodyOf(AuthFailure.INVALID_TOKEN))
        .contains("\"code\":-32001")
        .doesNotContain("-32603");
  }

  /** RFC 6750 section 3.1: error="invalid_token" belongs on a rejected token, and only there. */
  @Test
  void writeAuthError_invalidToken_challengeCarriesInvalidTokenError() {
    assertThat(challengeOf(AuthFailure.INVALID_TOKEN)).contains("error=\"invalid_token\"");
  }

  @Test
  void writeAuthError_missingCredentials_challengeCarriesNoErrorParameter() {
    assertThat(challengeOf(AuthFailure.MISSING_CREDENTIALS)).doesNotContain("error=");
  }

  /** The MCP spec requires resource_metadata so a client can discover where to start OAuth. */
  @Test
  void writeAuthError_challengeKeepsResourceMetadataAndScope() {
    assertThat(challengeOf(AuthFailure.INVALID_TOKEN))
        .startsWith("Bearer ")
        .contains(
            "resource_metadata=\"https://example.com/mcp/.well-known/oauth-protected-resource\"")
        .contains("scope=\"openid profile email\"");
  }

  @Test
  void writeAuthError_emitsTheChallengeAsWwwAuthenticate() throws Exception {
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

    OAuthHttpStatelessServerTransportProvider.writeAuthError(
        response, AuthFailure.INVALID_TOKEN, RESOURCE_METADATA, List.of("openid"));

    ArgumentCaptor<String> challenge = ArgumentCaptor.forClass(String.class);
    verify(response).setHeader(eq("WWW-Authenticate"), challenge.capture());
    assertThat(challenge.getValue())
        .isEqualTo(
            OAuthHttpStatelessServerTransportProvider.buildAuthChallenge(
                AuthFailure.INVALID_TOKEN, RESOURCE_METADATA, List.of("openid")));
  }

  @Test
  void writeAuthError_setsStatusPerFailureKind() throws Exception {
    assertThat(statusOf(AuthFailure.MISSING_CREDENTIALS))
        .isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
    assertThat(statusOf(AuthFailure.INVALID_TOKEN)).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
  }

  /**
   * Each kind carries its own JSON-RPC code, so a 403 kind added later cannot inherit the 401 one.
   */
  @Test
  void authFailure_jsonRpcCodeMatchesHttpStatus() {
    for (AuthFailure failure : AuthFailure.values()) {
      assertThat(failure.statusCode()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
      assertThat(failure.jsonRpcCode()).isEqualTo(JsonRpcErrorBody.UNAUTHORIZED);
    }
  }

  // ── 503 for a token that cannot be confirmed ─────────────────────────────

  @Test
  void writeUnavailable_answers503WithTheRetryHintAndNoChallenge() throws Exception {
    HttpServletResponse response = mock(HttpServletResponse.class);
    StringWriter body = new StringWriter();
    when(response.getWriter()).thenReturn(new PrintWriter(body));

    OAuthHttpStatelessServerTransportProvider.writeUnavailable(response, 2);

    verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    verify(response).setHeader("Retry-After", "2");
    verify(response, never()).setHeader(eq("WWW-Authenticate"), anyString());
    assertThat(body.toString())
        .isEqualTo(
            "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32003,"
                + "\"message\":\"Credential verification is temporarily unavailable\"}}");
  }

  // ── RFC 8707 resource enforcement & audience validation ───────────────────

  private static final String EXPECTED_RESOURCE = "https://om.example/mcp";

  @ParameterizedTest
  @ValueSource(strings = {"invalid_target", "invalid_request"})
  void authorizeDirectJson_keepsErrorCodeAndUsesGenericDescription(String error) throws Exception {
    AuthorizationHandler authorizationHandler = mock(AuthorizationHandler.class);
    when(authorizationHandler.handle(any(), any()))
        .thenReturn(
            CompletableFuture.completedFuture(
                new AuthorizationHandler.AuthorizationResponse(
                    null,
                    false,
                    new AuthorizationErrorResponse(
                        error, "Handler detail that can contain request input", "s1"))));
    OAuthHttpStatelessServerTransportProvider transport =
        transportWith(mock(UserSSOOAuthProvider.class));
    putField(transport, "authorizationHandler", authorizationHandler);
    putField(transport, "objectMapper", new ObjectMapper());
    putField(transport, "allowedOrigins", List.of());

    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn("");
    when(request.getRequestURI()).thenReturn("/mcp/authorize");
    when(request.getParameterMap())
        .thenReturn(
            Map.of(
                "resource", new String[] {"https://om.example/mcp", "https://evil.example/mcp"}));
    when(request.getParameterValues("resource"))
        .thenReturn(new String[] {"https://om.example/mcp", "https://evil.example/mcp"});

    HttpServletResponse response = mock(HttpServletResponse.class);
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    when(response.getOutputStream()).thenReturn(new CapturedOutput(output));

    transport.doGet(request, response);

    verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    JsonNode json = new ObjectMapper().readTree(output.toByteArray());
    assertThat(json.get("error").asText()).isEqualTo(error);
    assertThat(json.get("error_description").asText()).isEqualTo("Authorization request failed");
    verify(authorizationHandler)
        .handle(any(), eq(List.of("https://om.example/mcp", "https://evil.example/mcp")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://evil.example/mcp",
        "",
        "https://om.example/mcp#frag",
        "https://om.example/mcp?a=1"
      })
  void tokenEndpoint_authorizationCode_rejectsInvalidResourceWithoutConsumingCode(
      String badResource) throws Exception {
    UserSSOOAuthProvider provider = mock(UserSSOOAuthProvider.class);
    OAuthHttpStatelessServerTransportProvider transport =
        tokenTransport(provider, EXPECTED_RESOURCE);

    HttpServletRequest request =
        tokenRequest(
            Map.of(
                "grant_type",
                new String[] {"authorization_code"},
                "code",
                new String[] {"auth-code-1"},
                "client_id",
                new String[] {CLIENT_ID},
                "resource",
                new String[] {badResource}));
    HttpServletResponse response = mock(HttpServletResponse.class);
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    when(response.getOutputStream()).thenReturn(new CapturedOutput(output));

    transport.doPost(request, response);

    verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    JsonNode json = new ObjectMapper().readTree(output.toByteArray());
    assertThat(json.get("error").asText()).isEqualTo("invalid_target");
    verify(provider, never()).loadAuthorizationCode(any(), anyString());
    verify(provider, never()).exchangeAuthorizationCode(any(), any());
  }

  @Test
  void tokenEndpoint_authorizationCode_rejectsMultiValuedSmuggledResourceWithoutConsumingCode()
      throws Exception {
    UserSSOOAuthProvider provider = mock(UserSSOOAuthProvider.class);
    OAuthHttpStatelessServerTransportProvider transport =
        tokenTransport(provider, EXPECTED_RESOURCE);

    String[] smuggledResources =
        new String[] {"https://om.example/mcp", "http://alias.example/mcp?detail=private"};
    HttpServletRequest request =
        tokenRequest(
            Map.of(
                "grant_type",
                new String[] {"authorization_code"},
                "code",
                new String[] {"auth-code-1"},
                "client_id",
                new String[] {CLIENT_ID},
                "resource",
                smuggledResources));
    HttpServletResponse response = mock(HttpServletResponse.class);
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    when(response.getOutputStream()).thenReturn(new CapturedOutput(output));

    Logger logger = (Logger) LoggerFactory.getLogger("org.openmetadata.mcp.server");
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    logger.addAppender(logs);
    try {
      transport.doPost(request, response);

      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.WARN)
          .extracting(ILoggingEvent::getFormattedMessage)
          .anySatisfy(
              message ->
                  assertThat(message)
                      .contains(
                          "/mcp/token", "https://om.example/mcp", "http://alias.example/mcp"));
      assertThat(logs.list)
          .extracting(ILoggingEvent::getFormattedMessage)
          .noneMatch(message -> message.contains("detail=private"));
    } finally {
      logger.detachAppender(logs);
      logs.stop();
    }

    verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    JsonNode json = new ObjectMapper().readTree(output.toByteArray());
    assertThat(json.get("error").asText()).isEqualTo("invalid_target");
    verify(provider, never()).loadAuthorizationCode(any(), anyString());
    verify(provider, never()).exchangeAuthorizationCode(any(), any());
  }

  @Test
  void tokenEndpoint_authorizationCode_acceptsValidAndOmittedResource() throws Exception {
    for (String[] resourceValues :
        List.of(new String[0], new String[] {"https://om.example/mcp/"})) {
      UserSSOOAuthProvider provider = mock(UserSSOOAuthProvider.class);
      AuthorizationCode stored = new AuthorizationCode();
      stored.setCode("auth-code-1");
      stored.setClientId(CLIENT_ID);
      stored.setRedirectUri(URI.create(CLIENT_REDIRECT));
      when(provider.loadAuthorizationCode(any(), eq("auth-code-1")))
          .thenReturn(CompletableFuture.completedFuture(stored));
      OAuthToken minted = new OAuthToken();
      minted.setAccessToken("jwt-token");
      minted.setTokenType("Bearer");
      when(provider.exchangeAuthorizationCode(any(), any()))
          .thenReturn(CompletableFuture.completedFuture(minted));
      OAuthHttpStatelessServerTransportProvider transport =
          tokenTransport(provider, EXPECTED_RESOURCE);

      Map<String, String[]> params = new HashMap<>();
      params.put("grant_type", new String[] {"authorization_code"});
      params.put("code", new String[] {"auth-code-1"});
      params.put("redirect_uri", new String[] {CLIENT_REDIRECT});
      params.put("code_verifier", new String[] {"v".repeat(48)});
      params.put("client_id", new String[] {CLIENT_ID});
      if (resourceValues.length > 0) {
        params.put("resource", resourceValues);
      }

      HttpServletResponse response = mock(HttpServletResponse.class);
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      when(response.getOutputStream()).thenReturn(new CapturedOutput(output));

      transport.doPost(tokenRequest(params), response);

      verify(response).setStatus(HttpServletResponse.SC_OK);
      verify(provider).exchangeAuthorizationCode(any(), any());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"https://evil.example/mcp", "", "https://om.example/mcp#frag"})
  void tokenEndpoint_refreshToken_rejectsInvalidResourceWithoutRotating(String badResource)
      throws Exception {
    UserSSOOAuthProvider provider = mock(UserSSOOAuthProvider.class);
    OAuthHttpStatelessServerTransportProvider transport =
        tokenTransport(provider, EXPECTED_RESOURCE);

    HttpServletRequest request =
        tokenRequest(
            Map.of(
                "grant_type",
                new String[] {"refresh_token"},
                "refresh_token",
                new String[] {"refresh-1"},
                "client_id",
                new String[] {CLIENT_ID},
                "resource",
                new String[] {badResource}));
    HttpServletResponse response = mock(HttpServletResponse.class);
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    when(response.getOutputStream()).thenReturn(new CapturedOutput(output));

    transport.doPost(request, response);

    verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    JsonNode json = new ObjectMapper().readTree(output.toByteArray());
    assertThat(json.get("error").asText()).isEqualTo("invalid_target");
    verify(provider, never()).exchangeRefreshToken(any(), any(), any());
  }

  @Test
  void tokenEndpoint_refreshToken_rejectsMultiValuedSmuggledResourceAndAcceptsValid()
      throws Exception {
    UserSSOOAuthProvider badProvider = mock(UserSSOOAuthProvider.class);
    OAuthHttpStatelessServerTransportProvider badTransport =
        tokenTransport(badProvider, EXPECTED_RESOURCE);
    HttpServletResponse badResponse = mock(HttpServletResponse.class);
    ByteArrayOutputStream badOutput = new ByteArrayOutputStream();
    when(badResponse.getOutputStream()).thenReturn(new CapturedOutput(badOutput));

    badTransport.doPost(
        tokenRequest(
            Map.of(
                "grant_type",
                new String[] {"refresh_token"},
                "refresh_token",
                new String[] {"refresh-1"},
                "client_id",
                new String[] {CLIENT_ID},
                "resource",
                new String[] {"https://om.example/mcp", "https://evil.example/mcp"})),
        badResponse);

    verify(badResponse).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    assertThat(new ObjectMapper().readTree(badOutput.toByteArray()).get("error").asText())
        .isEqualTo("invalid_target");
    verify(badProvider, never()).exchangeRefreshToken(any(), any(), any());

    UserSSOOAuthProvider okProvider = mock(UserSSOOAuthProvider.class);
    OAuthToken refreshed = new OAuthToken();
    refreshed.setAccessToken("jwt-token-2");
    refreshed.setTokenType("Bearer");
    when(okProvider.exchangeRefreshToken(any(), any(), any()))
        .thenReturn(CompletableFuture.completedFuture(refreshed));
    OAuthHttpStatelessServerTransportProvider okTransport =
        tokenTransport(okProvider, EXPECTED_RESOURCE);
    HttpServletResponse okResponse = mock(HttpServletResponse.class);
    when(okResponse.getOutputStream()).thenReturn(new CapturedOutput(new ByteArrayOutputStream()));

    okTransport.doPost(
        tokenRequest(
            Map.of(
                "grant_type",
                new String[] {"refresh_token"},
                "refresh_token",
                new String[] {"refresh-1"},
                "client_id",
                new String[] {CLIENT_ID},
                "resource",
                new String[] {"https://om.example/mcp"})),
        okResponse);

    verify(okResponse).setStatus(HttpServletResponse.SC_OK);
    verify(okProvider).exchangeRefreshToken(any(), any(), any());
  }

  /**
   * The transport builds its own validator for the protected resource it publishes. An access
   * token whose {@code aud} names that resource passes, compared as canonical RFC 8707 URIs.
   * ADR:2026-11-25-mcp-oauth-binds-tokens-to-the-canonical-resource
   */
  @Test
  void authenticateRequest_acceptsAnAccessTokenIssuedForThisResource() throws Exception {
    OAuthHttpStatelessServerTransportProvider transport = startTransport("https://om.example");
    String token = accessTokenFor("HTTPS://OM.EXAMPLE:443/mcp/");
    HttpServletResponse response = mock(HttpServletResponse.class);

    boolean authenticated;
    try (MockedStatic<Entity> entity = storingAccessTokens(token)) {
      authenticated = transport.authenticateRequest(bearerRequest(token), response);
    }

    assertThat(authenticated).isTrue();
    verify(response, never()).setStatus(anyInt());
  }

  @Test
  void authenticateRequest_refusesAnAccessTokenIssuedForAnotherResourceWith401InvalidToken()
      throws Exception {
    OAuthHttpStatelessServerTransportProvider transport = startTransport("https://om.example");
    String token = accessTokenFor("https://other-server.example/mcp");

    assertRefusedWithInvalidToken(transport, token);
  }

  /**
   * Under audience binding {@code /mcp} still accepts what OpenMetadata signs without {@code aud}
   * (login tokens here; bot tokens, personal access tokens and older MCP access tokens alike).
   */
  @Test
  void authenticateRequest_stillAcceptsAnOpenMetadataTokenWithoutAnAudience() throws Exception {
    OAuthHttpStatelessServerTransportProvider transport = startTransport("https://om.example");
    String token =
        JWTTokenGenerator.getInstance()
            .generateJWTToken(
                USER_NAME,
                Set.of(),
                false,
                "alice@example.com",
                3600,
                false,
                ServiceTokenType.OM_USER)
            .getJWTToken();
    HttpServletResponse response = mock(HttpServletResponse.class);

    boolean authenticated = transport.authenticateRequest(bearerRequest(token), response);

    assertThat(authenticated).isTrue();
    verify(response, never()).setStatus(anyInt());
  }

  /** A base URL reload moves the resource, so a token bound to the old one stops passing. */
  @Test
  void authenticateRequest_checksTheResourcePublishedByTheLatestReload() throws Exception {
    OAuthHttpStatelessServerTransportProvider transport = startTransport("https://om.example");
    String token = accessTokenFor("https://om.example/mcp");

    reload(transport, "https://om.example/data-catalog");

    assertRefusedWithInvalidToken(transport, token);
    final String updatedToken = accessTokenFor("https://om.example/data-catalog/mcp");
    try (MockedStatic<Entity> entity = storingAccessTokens(updatedToken)) {
      assertThat(
              transport.authenticateRequest(
                  bearerRequest(updatedToken), mock(HttpServletResponse.class)))
          .isTrue();
    }
  }

  private static void assertRefusedWithInvalidToken(
      OAuthHttpStatelessServerTransportProvider transport, String token) throws Exception {
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

    boolean authenticated;
    try (MockedStatic<Entity> entity = storingAccessTokens(token)) {
      authenticated = transport.authenticateRequest(bearerRequest(token), response);
    }

    assertThat(authenticated).isFalse();
    verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    ArgumentCaptor<String> challenge = ArgumentCaptor.forClass(String.class);
    verify(response).setHeader(eq("WWW-Authenticate"), challenge.capture());
    assertThat(challenge.getValue()).contains("error=\"invalid_token\"");
  }

  private static void reload(OAuthHttpStatelessServerTransportProvider transport, String baseUrl) {
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getPublicKeyUrls()).thenReturn(List.of());
    when(authConfig.getJwtPrincipalClaims()).thenReturn(List.of("sub"));
    when(authConfig.getJwtPrincipalClaimsMapping()).thenReturn(List.of());
    try (MockedStatic<SecurityConfigurationManager> config =
        mockStatic(SecurityConfigurationManager.class)) {
      config.when(SecurityConfigurationManager::getCurrentAuthConfig).thenReturn(authConfig);
      transport.onConfigurationChanged(
          authConfig,
          mock(AuthorizerConfiguration.class),
          new MCPConfiguration().withBaseUrl(baseUrl));
    }
  }

  /** An access token as {@code UserSSOOAuthProvider.issueAccessToken} mints it. */
  private static String accessTokenFor(String resource) {
    return JWTTokenGenerator.getInstance()
        .generateJWTToken(
            USER_NAME,
            Set.of(),
            false,
            "alice@example.com",
            600,
            false,
            ServiceTokenType.OM_USER,
            List.of("openid"),
            CLIENT_ID,
            resource)
        .getJWTToken();
  }

  /** {@code oauth_access_tokens} holding {@code token}, which JwtFilter looks MCP tokens up in. */
  private static MockedStatic<Entity> storingAccessTokens(String token) {
    CollectionDAO dao = mock(CollectionDAO.class);
    CollectionDAO.OAuthAccessTokenDAO accessTokens = mock(CollectionDAO.OAuthAccessTokenDAO.class);
    when(dao.oauthAccessTokenDAO()).thenReturn(accessTokens);
    String hash = OAuthDAOs.hashToken(token);
    when(accessTokens.findByTokenHash(hash))
        .thenReturn(
            new OAuthAccessTokenRecord(
                UUID.randomUUID(),
                hash,
                "encrypted",
                CLIENT_ID,
                USER_NAME,
                List.of(),
                Long.MAX_VALUE));
    MockedStatic<Entity> entity = mockStatic(Entity.class);
    entity.when(Entity::getCollectionDAO).thenReturn(dao);
    return entity;
  }

  private static HttpServletRequest bearerRequest(String token) throws IOException {
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
    when(request.getInputStream())
        .thenReturn(
            HttpServletStatelessServerTransportTest.bodyOf(new ByteArrayInputStream(new byte[0])));
    return request;
  }

  @Test
  void invalidProtectedResourceIsLoggedOnStartupAndReload() throws Exception {
    Logger logger =
        (Logger) LoggerFactory.getLogger(OAuthHttpStatelessServerTransportProvider.class);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    logger.addAppender(logs);
    try {
      OAuthHttpStatelessServerTransportProvider transport = startTransport("http://my_server:8585");
      reload(transport, "http://other_server:8585");

      assertThat(
              logs.list.stream()
                  .filter(event -> event.getLevel() == Level.ERROR)
                  .map(ILoggingEvent::getFormattedMessage))
          .anySatisfy(
              message -> assertThat(message).contains("MCP OAuth resource", "my_server:8585/mcp"))
          .anySatisfy(
              message ->
                  assertThat(message).contains("MCP OAuth resource", "other_server:8585/mcp"));
    } finally {
      logger.detachAppender(logs);
      logs.stop();
    }
  }

  private static OAuthHttpStatelessServerTransportProvider startTransport(String baseUrl)
      throws Exception {
    initializeJwtTokenGenerator();
    final AuthenticationConfiguration authConfig =
        new AuthenticationConfiguration()
            .withPublicKeyUrls(List.of())
            .withJwtPrincipalClaims(List.of("sub"));
    try (MockedStatic<SecurityConfigurationManager> config =
            mockStatic(SecurityConfigurationManager.class);
        MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      config
          .when(SecurityConfigurationManager::getInstance)
          .thenReturn(mock(SecurityConfigurationManager.class));
      config.when(SecurityConfigurationManager::getCurrentAuthConfig).thenReturn(authConfig);
      config
          .when(SecurityConfigurationManager::getCurrentAuthzConfig)
          .thenReturn(new AuthorizerConfiguration());
      entity.when(Entity::getCollectionDAO).thenReturn(mock(CollectionDAO.class));
      return new OAuthHttpStatelessServerTransportProvider(
          new ObjectMapper(),
          baseUrl,
          "/mcp",
          request -> McpTransportContext.EMPTY,
          new UserSSOOAuthProvider(mock(JWTTokenGenerator.class)),
          List.of());
    }
  }

  @Test
  void onConfigurationChanged_updatesTheAdvertisedResourceAndIssuer() throws Exception {
    final var transport = startTransport("https://om.example");
    reload(transport, "https://om.example/data-catalog/");

    final HttpServletRequest request = mock(HttpServletRequest.class);
    final HttpServletResponse response = mock(HttpServletResponse.class);
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    when(response.getOutputStream()).thenReturn(new CapturedOutput(output));
    transport.handleProtectedResourceMetadata(request, response);

    final JsonNode metadata = new ObjectMapper().readTree(output.toByteArray());
    final String expected = "https://om.example/data-catalog/mcp";
    assertThat(metadata.path("resource").asText()).isEqualTo(expected);
    assertThat(metadata.path("authorization_servers").get(0).asText()).isEqualTo(expected);
  }

  private static OAuthHttpStatelessServerTransportProvider tokenTransport(
      UserSSOOAuthProvider provider, String issuer) throws Exception {
    OAuthHttpStatelessServerTransportProvider transport = transportWith(provider);
    OAuthClientInformation client = new OAuthClientInformation();
    client.setClientId(CLIENT_ID);
    ClientAuthenticator authenticator = mock(ClientAuthenticator.class);
    when(authenticator.authenticate(eq(CLIENT_ID), any()))
        .thenReturn(CompletableFuture.completedFuture(client));
    when(provider.getIssuer()).thenReturn(issuer);
    putField(transport, "clientAuthenticator", authenticator);
    putField(transport, "tokenAttempts", new ConcurrentHashMap<>());
    putField(transport, "objectMapper", new ObjectMapper());
    putField(transport, "allowedOrigins", List.of());
    return transport;
  }

  private static HttpServletRequest tokenRequest(Map<String, String[]> params) {
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getContextPath()).thenReturn("");
    when(request.getRequestURI()).thenReturn("/mcp/token");
    when(request.getRemoteAddr()).thenReturn("203.0.113.7");
    when(request.getParameterMap()).thenReturn(params);
    when(request.getParameterValues(anyString()))
        .thenAnswer(inv -> params.get(inv.<String>getArgument(0)));
    return request;
  }

  // ── helpers ──────────────────────────────────────────────────────────────

  private static String bodyOf(AuthFailure failure) throws Exception {
    HttpServletResponse response = mock(HttpServletResponse.class);
    StringWriter body = new StringWriter();
    when(response.getWriter()).thenReturn(new PrintWriter(body));
    OAuthHttpStatelessServerTransportProvider.writeAuthError(
        response, failure, RESOURCE_METADATA, List.of("openid", "profile", "email"));
    return body.toString();
  }

  private static String challengeOf(AuthFailure failure) {
    return OAuthHttpStatelessServerTransportProvider.buildAuthChallenge(
        failure, RESOURCE_METADATA, List.of("openid", "profile", "email"));
  }

  private static int statusOf(AuthFailure failure) throws Exception {
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
    OAuthHttpStatelessServerTransportProvider.writeAuthError(
        response, failure, RESOURCE_METADATA, List.of("openid"));
    ArgumentCaptor<Integer> status = ArgumentCaptor.forClass(Integer.class);
    verify(response).setStatus(status.capture());
    return status.getValue();
  }

  private static String sanitize(String url) throws Exception {
    Method m =
        OAuthHttpStatelessServerTransportProvider.class.getDeclaredMethod(
            "sanitizeRedirectUrlForLogging", String.class);
    m.setAccessible(true);
    return (String) m.invoke(null, url);
  }
}
