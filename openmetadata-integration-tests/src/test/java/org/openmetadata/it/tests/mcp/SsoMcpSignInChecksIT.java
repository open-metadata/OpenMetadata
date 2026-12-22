package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.auth0.jwt.JWT;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.sso.MockHttp;
import org.openmetadata.it.sso.MockResponseGate;
import org.openmetadata.it.sso.browser.SsoBrowser;
import org.openmetadata.it.sso.browser.SsoNavigation;
import org.openmetadata.it.sso.config.SecurityConfigSwap;
import org.openmetadata.it.sso.config.SsoConfigs;
import org.openmetadata.it.sso.config.SsoServer;
import org.openmetadata.it.sso.oidc.IdTokenDefect;
import org.openmetadata.it.sso.oidc.MockOidcIdentity;
import org.openmetadata.it.sso.oidc.MockOidcProvider;
import org.openmetadata.it.sso.oidc.OidcProviderProfile;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.mcp.auth.AccessToken;
import org.openmetadata.mcp.server.auth.repository.OAuthTokenRepository;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.fluent.Users;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;

/**
 * What a real sign-in to {@code /mcp} must hold beyond the happy path: each identity provider's
 * shape, the refusals that only exist once a person has signed in, and the client behaviours the
 * server does not support yet, pinned to what it answers today.
 *
 * <p>The world it relies on: the server gives up on the provider's answer after pac4j's {@code
 * HttpConstants.DEFAULT_READ_TIMEOUT} (5 s)
 * (ADR:2026-12-16-sso-provider-calls-have-their-own-timeouts). {@code
 * publicCallbackUsesItsProvidersKeysDuringConfigurationReload} holds the token exchange while the
 * configuration reloads, so the reload must finish sooner.
 */
@Tag(TestLane.SERIAL)
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
class SsoMcpSignInChecksIT extends McpSignInTestBase {
  private static final McpClientProfile CLIENT = McpClientProfile.oauthClients().getFirst();
  private static final String CIMD_CLIENT_ID =
      "https://claude.ai/oauth/claude-code-client-metadata";
  private static final String NEXT_PROTOCOL_VERSION = "2026-07-28";
  private static final String ANOTHER_RESOURCE = "https://another-server.example/mcp";

  private static MockOidcProvider provider;
  private static SecurityConfigSwap securityConfig;

  @BeforeAll
  static void pointTheServerAtTheMockProvider() {
    assumeFalse(OssTestServer.isExternalMode(), "Reconfigures the embedded server's SSO");
    provider = MockOidcProvider.start();
    securityConfig = SecurityConfigSwap.snapshotLiveConfig();
    securityConfig.applyBaseline(
        SsoConfigs.confidentialOidc(securityConfig.originalCopy(), provider));
  }

  @AfterAll
  static void restoreTheLiveConfiguration() {
    if (securityConfig != null) {
      securityConfig.close();
    }
    if (provider != null) {
      provider.close();
    }
  }

  @ParameterizedTest(name = "a client signs in through {0}")
  @EnumSource(OidcProviderProfile.class)
  void clientSignsInThroughEachProviderShape(OidcProviderProfile shape, TestNamespace ns)
      throws Throwable {
    try (MockOidcProvider shaped = MockOidcProvider.start(shape)) {
      securityConfig.withVariant(
          config -> SsoConfigs.confidentialOidc(securityConfig.originalCopy(), shaped),
          () -> {
            String name = ns.shortPrefix(shape.name().toLowerCase(Locale.ROOT));
            User user = createUser(new CreateUser(), name);
            try {
              shaped.signIn(MockOidcIdentity.forEmail(user.getEmail()).withDisplayName(name));
              assertClientConnects(CLIENT, user, this::approveConsent);
            } finally {
              hardDelete(user);
            }
          });
    }
  }

  @Test
  void authorizationCodeIsRedeemedOnce(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      String clientId = register(CLIENT, server);
      Authorization authorization = authorizationFor(CLIENT, server, clientId);
      String code = approveConsent(server, authorization.request()).get("code");
      Map<String, String> exchange = exchangeForm(CLIENT, server, clientId, authorization, code);

      assertThat(tokenRequest(CLIENT, server, exchange).statusCode()).isEqualTo(200);
      HttpResponse<String> replay = tokenRequest(CLIENT, server, exchange);
      assertThat(replay.statusCode()).as(replay.body()).isEqualTo(400);
      assertThat(replay.body()).contains("invalid_grant");
    } finally {
      hardDelete(user);
    }
  }

  @Test
  void denyingConsentReturnsAccessDeniedToTheClient(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      Authorization authorization = authorizationFor(CLIENT, server, register(CLIENT, server));
      SsoBrowser browser = new SsoBrowser();
      Map<String, String> callback =
          decide(
              browser,
              consentPage(browser, server, authorization.request()),
              "deny",
              CLIENT.redirectUri());

      assertThat(callback).containsEntry("error", "access_denied").doesNotContainKey("code");
      assertThat(callback.get("state")).isEqualTo(authorization.request().get("state"));
    } finally {
      hardDelete(user);
    }
  }

  @Test
  void refreshTokenOfAnotherClientIsRefused(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      Grant grant = signIn(CLIENT, server, register(CLIENT, server), this::approveConsent);
      String otherClient = register(CLIENT, server);

      HttpResponse<String> refused =
          tokenRequest(CLIENT, server, refreshForm(otherClient, grant.refreshToken()));
      assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
      assertThat(refused.body()).contains("invalid_grant");
    } finally {
      hardDelete(user);
    }
  }

  /** With self-signup off, signing in at the provider is not enough: the person needs an account. */
  @Test
  void personWithoutAnAccountIsDeniedBeforeConsent(TestNamespace ns) throws Throwable {
    securityConfig.withVariant(
        config -> {
          config.getAuthenticationConfiguration().withEnableSelfSignup(false);
          return config;
        },
        () -> {
          provider.signIn(MockOidcIdentity.forEmail(ns.shortPrefix("stranger") + EMAIL_DOMAIN));
          JsonNode server = discoverAuthorizationServer();
          Authorization authorization = authorizationFor(CLIENT, server, register(CLIENT, server));

          SsoNavigation navigation = navigateUntilTheClient(server, authorization);

          assertThat(navigation.last().status()).as(navigation.describe()).isEqualTo(403);
          assertThat(navigation.last().body())
              .contains("Access Denied")
              .doesNotContain("consent_token");
        });
  }

  /** RFC 8707: a loopback client asking for another resource is sent back with invalid_target. */
  @Test
  void foreignResourceAtAuthorizeSendsALoopbackClientBackWithInvalidTarget() throws Exception {
    provider.clearJournal();
    JsonNode server = discoverAuthorizationServer();
    Map<String, String> foreignAuthorize =
        withResource(
            authorizationFor(CLIENT, server, register(CLIENT, server)).request(), ANOTHER_RESOURCE);

    SsoNavigation navigation = navigateUntil(CLIENT, authorizeUrl(server, foreignAuthorize));

    assertThat(navigation.finalUrl().toString())
        .as(navigation.describe())
        .startsWith(CLIENT.redirectUri())
        .contains("error=invalid_target")
        .contains("state=" + foreignAuthorize.get("state"))
        .contains("iss=" + URLEncoder.encode(canonicalResource(server), StandardCharsets.UTF_8))
        .doesNotContain(ANOTHER_RESOURCE);
    assertThat(provider.authorizeRequests()).isEmpty();
  }

  /**
   * RFC 8707: a remote client asking for another resource gets a 400 page with a plain link back
   * carrying invalid_target, per
   * ADR:2026-11-02-mcp-authorization-errors-reach-a-remote-callback-through-a-link.
   */
  @Test
  void foreignResourceAtAuthorizeShowsARemoteClientALinkBack() throws Exception {
    provider.clearJournal();
    JsonNode server = discoverAuthorizationServer();
    McpClientProfile remoteClient =
        McpClientProfile.oauthClients().stream()
            .filter(profile -> profile.redirectUri().startsWith("https://"))
            .findFirst()
            .orElseThrow();
    Map<String, String> foreignAuthorize =
        withResource(
            authorizationFor(remoteClient, server, register(remoteClient, server)).request(),
            ANOTHER_RESOURCE);

    SsoNavigation navigation = navigateUntil(remoteClient, authorizeUrl(server, foreignAuthorize));

    assertThat(navigation.last().status()).as(navigation.describe()).isEqualTo(400);
    assertThat(navigation.last().body())
        .contains("href=\"" + remoteClient.redirectUri() + "?")
        .contains("error=invalid_target")
        .contains("state=" + foreignAuthorize.get("state"))
        .doesNotContain("http-equiv")
        .doesNotContain("<script")
        .doesNotContain(ANOTHER_RESOURCE);
    assertThat(provider.authorizeRequests()).isEmpty();
  }

  /** RFC 8707: a foreign resource repeated after the canonical one is still refused. */
  @Test
  void foreignResourceRepeatedAtAuthorizeIsRefused() throws Exception {
    provider.clearJournal();
    JsonNode server = discoverAuthorizationServer();
    Authorization authorization = authorizationFor(CLIENT, server, register(CLIENT, server));

    SsoNavigation navigation =
        navigateUntil(
            CLIENT,
            authorizeUrl(server, authorization.request())
                + "&resource="
                + encode(ANOTHER_RESOURCE));

    assertThat(navigation.finalUrl().toString())
        .as(navigation.describe())
        .startsWith(CLIENT.redirectUri())
        .contains("error=invalid_target")
        .contains("state=" + authorization.request().get("state"))
        .doesNotContain(ANOTHER_RESOURCE);
    assertThat(provider.authorizeRequests()).isEmpty();
  }

  /** RFC 8707: a code exchange for another resource is refused and leaves the code redeemable. */
  @Test
  void foreignResourceAtTokenIsRefusedWithoutBurningTheCode(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      Map<String, String> exchange = approvedExchange(server, register(CLIENT, server));

      HttpResponse<String> refused =
          tokenRequest(CLIENT, server, withResource(exchange, ANOTHER_RESOURCE));

      assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
      assertThat(errorOf(refused)).isEqualTo("invalid_target");
      HttpResponse<String> retry = tokenRequest(CLIENT, server, exchange);
      assertThat(retry.statusCode()).as(retry.body()).isEqualTo(200);
    } finally {
      hardDelete(user);
    }
  }

  /**
   * RFC 8707: a canonical resource in the query and a foreign one in the body is refused. Servlet
   * 6.0 lists query values first, so only checking every value catches the foreign one.
   */
  @Test
  void foreignResourceSmuggledIntoTheTokenBodyIsRefused(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      Map<String, String> exchange = approvedExchange(server, register(CLIENT, server));

      HttpResponse<String> smuggled =
          send(
              formPost(
                  CLIENT,
                  server.path("token_endpoint").asText()
                      + "?resource="
                      + encode(canonicalResource(server)),
                  withResource(exchange, ANOTHER_RESOURCE)));

      assertThat(smuggled.statusCode()).as(smuggled.body()).isEqualTo(400);
      assertThat(errorOf(smuggled)).isEqualTo("invalid_target");
    } finally {
      hardDelete(user);
    }
  }

  /** RFC 8707: the access token a code buys names the canonical resource as its audience. */
  @Test
  void accessTokenIsIssuedForTheCanonicalResource(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();

      Grant grant = signIn(CLIENT, server, register(CLIENT, server), this::approveConsent);

      assertThat(JWT.decode(grant.accessToken()).getAudience())
          .containsExactly(canonicalResource(server));
      assertThat(mcp(CLIENT, grant.accessToken(), rpc("tools/list", Map.of())).statusCode())
          .isEqualTo(200);
    } finally {
      hardDelete(user);
    }
  }

  /** RFC 8707: a refresh for another resource is refused and leaves the refresh token usable. */
  @Test
  void foreignResourceAtRefreshIsRefusedWithoutBurningTheRefreshToken(TestNamespace ns)
      throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      String clientId = register(CLIENT, server);
      Grant grant = signIn(CLIENT, server, clientId, this::approveConsent);
      Map<String, String> refresh = refreshForm(clientId, grant.refreshToken());

      HttpResponse<String> refused =
          tokenRequest(CLIENT, server, withResource(refresh, ANOTHER_RESOURCE));

      assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
      assertThat(errorOf(refused)).isEqualTo("invalid_target");
      HttpResponse<String> retry =
          tokenRequest(CLIENT, server, withResource(refresh, canonicalResource(server)));
      assertThat(retry.statusCode()).as(retry.body()).isEqualTo(200);
    } finally {
      hardDelete(user);
    }
  }

  /** RFC 8707: the access token a refresh buys names the canonical resource as its audience. */
  @Test
  void refreshedAccessTokenIsIssuedForTheCanonicalResource(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      String clientId = register(CLIENT, server);
      Grant grant = signIn(CLIENT, server, clientId, this::approveConsent);

      Grant refreshed =
          grantFrom(
              tokenRequest(
                  CLIENT,
                  server,
                  withResource(
                      refreshForm(clientId, grant.refreshToken()), canonicalResource(server))));

      assertThat(JWT.decode(refreshed.accessToken()).getAudience())
          .containsExactly(canonicalResource(server));
      assertThat(mcp(CLIENT, refreshed.accessToken(), rpc("tools/list", Map.of())).statusCode())
          .isEqualTo(200);
    } finally {
      hardDelete(user);
    }
  }

  /** {@code /mcp} refuses an active, stored OpenMetadata token for another resource (audience). */
  @Test
  void mcpRefusesATokenIssuedForAnotherResource(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      String clientId = register(CLIENT, server);
      JWTAuthMechanism foreignJwt =
          JWTTokenGenerator.getInstance()
              .generateJWTToken(
                  user.getName(),
                  Set.of(),
                  false,
                  user.getEmail(),
                  600,
                  false,
                  ServiceTokenType.OM_USER,
                  List.of("openid"),
                  clientId,
                  ANOTHER_RESOURCE);
      new OAuthTokenRepository()
          .storeAccessToken(
              new AccessToken(
                  foreignJwt.getJWTToken(),
                  clientId,
                  List.of("openid"),
                  foreignJwt.getJWTTokenExpiresAt()),
              clientId,
              user.getName(),
              List.of("openid"));

      HttpResponse<String> refused =
          mcp(CLIENT, foreignJwt.getJWTToken(), rpc("tools/list", Map.of()));

      assertThat(refused.statusCode()).as(refused.body()).isEqualTo(401);
      assertThat(refused.headers().firstValue("WWW-Authenticate").orElse(""))
          .contains("error=\"invalid_token\"");
    } finally {
      hardDelete(user);
    }
  }

  /** ChatGPT only uses its stable callback when this RFC 9207 flag is advertised. */
  @Test
  void issuerParameterSupportIsAdvertised() throws Exception {
    JsonNode server = discoverAuthorizationServer();

    assertThat(server.path("authorization_response_iss_parameter_supported").asBoolean()).isTrue();
  }

  // Known gaps. Each test pins what the server answers today for a client behaviour it does not
  // support yet; when support lands, the test fails and is rewritten to expect it.

  /** Claude, VS Code, ChatGPT and Codex prefer a client ID metadata document over registration. */
  @Test
  void gapClientIdMetadataDocumentIsNotAccepted() throws Exception {
    provider.clearJournal();
    JsonNode server = discoverAuthorizationServer();
    assertThat(server.has("client_id_metadata_document_supported")).isFalse();
    Authorization authorization = authorizationFor(CLIENT, server, CIMD_CLIENT_ID);

    SsoNavigation navigation = navigateUntilTheClient(server, authorization);

    assertThat(navigation.last().status()).as(navigation.describe()).isEqualTo(400);
    assertThat(provider.requests()).isEmpty();
  }

  /** Claude Code opens with the stateless protocol and falls back to the handshake on this 400. */
  @Test
  void gapStatelessProtocolVersionIsRefused(TestNamespace ns) throws Exception {
    User user = signedInUser(ns);
    try {
      JsonNode server = discoverAuthorizationServer();
      Grant grant = signIn(CLIENT, server, register(CLIENT, server), this::approveConsent);

      HttpResponse<String> probe =
          mcp(
              CLIENT.withProtocolVersion(NEXT_PROTOCOL_VERSION),
              grant.accessToken(),
              rpc("server/discover", Map.of()));

      assertThat(probe.statusCode()).as(probe.body()).isEqualTo(400);
      assertThat(probe.body()).contains("-32600").contains(CLIENT.protocolVersion());
    } finally {
      hardDelete(user);
    }
  }

  @Test
  void publicOidcClientSignsInAndCallsATool(TestNamespace ns) throws Throwable {
    try (MockOidcProvider publicProvider = MockOidcProvider.startPublicClient()) {
      withPublicProvider(
          publicProvider,
          () -> {
            User user = createUser(new CreateUser(), ns.shortPrefix("public"));
            try {
              publicProvider.signIn(MockOidcIdentity.forEmail(user.getEmail()));
              assertClientConnects(CLIENT, user, this::approveConsent);

              assertThat(publicProvider.authorizeRequests()).hasSize(1);
              assertThat(publicProvider.tokenRequests()).hasSize(1);
              var authorization = publicProvider.authorizeRequests().getFirst();
              var exchange = publicProvider.tokenRequests().getFirst();
              String callback = SsoServer.url("/mcp/callback");
              assertThat(authorization.parameter("state")).isNotBlank();
              assertThat(authorization.parameter("nonce")).isNotBlank();
              assertThat(exchange.parameter("code_verifier")).isNotBlank();
              assertThat(authorization.parameters())
                  .containsEntry("client_id", publicProvider.clientId())
                  .containsEntry("redirect_uri", callback)
                  .containsEntry("code_challenge_method", "S256")
                  .containsEntry("code_challenge", s256(exchange.parameter("code_verifier")));
              assertThat(exchange.parameters())
                  .containsEntry("grant_type", "authorization_code")
                  .containsEntry("client_id", publicProvider.clientId())
                  .containsEntry("redirect_uri", callback)
                  .doesNotContainKey("client_secret");
              assertThat(exchange.authorization()).isNull();
            } finally {
              hardDelete(user);
            }
          });
    }
  }

  @Test
  void browserOnlyProviderRegistrationStopsBeforeConsent(TestNamespace ns) throws Throwable {
    try (MockOidcProvider publicProvider = MockOidcProvider.startPublicClient()) {
      publicProvider.registerRedirectForBrowserOnly();
      withPublicProvider(
          publicProvider,
          () -> {
            publicProvider.signIn(
                MockOidcIdentity.forEmail(ns.shortPrefix("browser") + EMAIL_DOMAIN));
            JsonNode server = discoverAuthorizationServer();
            Authorization authorization =
                authorizationFor(CLIENT, server, register(CLIENT, server));

            SsoNavigation navigation = navigateUntilTheClient(server, authorization);

            assertThat(publicProvider.tokenRequests()).hasSize(1);
            assertThat(navigation.last().status()).isEqualTo(502);
            assertThat(navigation.last().body())
                .contains("server-side code exchange")
                .doesNotContain("consent_token");
            assertThat(navigation.pendingUrl()).isNull();
          });
    }
  }

  @Test
  void unexpectedPublicProviderIssuerLeavesTheUserSignedOut(TestNamespace ns) throws Throwable {
    try (MockOidcProvider publicProvider = MockOidcProvider.startPublicClient()) {
      withPublicProvider(
          publicProvider,
          () -> {
            User user = createUser(new CreateUser(), ns.shortPrefix("issuer"));
            try {
              publicProvider.signIn(MockOidcIdentity.forEmail(user.getEmail()));
              publicProvider.defectNextIdToken(IdTokenDefect.WRONG_ISSUER);
              JsonNode server = discoverAuthorizationServer();
              Authorization authorization =
                  authorizationFor(CLIENT, server, register(CLIENT, server));
              SsoBrowser browser = new SsoBrowser();
              SsoNavigation navigation =
                  browser.navigate(
                      authorizeUrl(server, authorization),
                      next -> next.toString().startsWith(CLIENT.redirectUri()));
              assertThat(publicProvider.tokenRequests()).hasSize(1);
              assertThat(navigation.last().status()).isGreaterThanOrEqualTo(400);
              assertThat(navigation.last().body()).doesNotContain("consent_token");
              assertThat(Users.get(user.getId().toString(), "lastLoginTime").getLastLoginTime())
                  .isNull();
              assertThat(browser.get(SsoServer.url(SsoServer.LOGGED_IN_USER_PATH)).statusCode())
                  .isEqualTo(401);
            } finally {
              hardDelete(user);
            }
          });
    }
  }

  @Test
  void publicCallbackUsesItsProvidersKeysDuringConfigurationReload(TestNamespace ns)
      throws Throwable {
    try (MockOidcProvider publicProvider = MockOidcProvider.startPublicClient()) {
      withPublicProvider(
          publicProvider,
          () -> {
            User user = createUser(new CreateUser(), ns.shortPrefix("reload"));
            try {
              publicProvider.signIn(MockOidcIdentity.forEmail(user.getEmail()));
              JsonNode server = discoverAuthorizationServer();
              Authorization authorization =
                  authorizationFor(CLIENT, server, register(CLIENT, server));
              MockResponseGate exchange = publicProvider.holdNextTokenResponse();
              CompletableFuture<SsoNavigation> login =
                  CompletableFuture.supplyAsync(
                      () -> navigateUntilTheClient(server, authorization));
              try {
                assertThat(exchange.awaitArrival(TIMEOUT))
                    .as("public callback reached its provider")
                    .isTrue();
                // The held exchange times out after DEFAULT_READ_TIMEOUT: the reload and the
                // release must both happen sooner.
                securityConfig.restoreBaseline();
              } finally {
                exchange.release();
              }
              SsoNavigation result = login.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
              assertThat(result.last().status()).isEqualTo(200);
              assertThat(result.last().body()).contains("consent_token");
              assertThat(publicProvider.jwksRequests()).isNotEmpty();
            } finally {
              hardDelete(user);
            }
          });
    }
  }

  private static void withPublicProvider(MockOidcProvider provider, Executable check)
      throws Throwable {
    securityConfig.withVariant(
        config -> SsoConfigs.publicOidc(config, provider),
        () -> {
          // The embedded server listens on an ephemeral port. Advertise that public MCP base to the
          // provider.
          final MCPConfiguration original = SecurityConfigurationManager.getCurrentMcpConfig();
          final MCPConfiguration local =
              original == null
                  ? new MCPConfiguration()
                  : JsonUtils.deepCopy(original, MCPConfiguration.class);
          final SecurityConfigurationManager manager = SecurityConfigurationManager.getInstance();
          try {
            manager.setCurrentMcpConfig(local.withBaseUrl(SsoServer.root()));
            check.execute();
          } finally {
            manager.setCurrentMcpConfig(original);
          }
        });
  }

  private User signedInUser(TestNamespace ns) {
    User user = createUser(new CreateUser(), ns.shortPrefix("mcp"));
    provider.signIn(MockOidcIdentity.forEmail(user.getEmail()));
    provider.clearJournal();
    return user;
  }

  private Map<String, String> approvedExchange(JsonNode server, String clientId) throws Exception {
    Authorization authorization = authorizationFor(CLIENT, server, clientId);
    String code = approveConsent(server, authorization.request()).get("code");
    return exchangeForm(CLIENT, server, clientId, authorization, code);
  }

  private static SsoNavigation navigateUntilTheClient(
      JsonNode server, Authorization authorization) {
    return navigateUntil(CLIENT, authorizeUrl(server, authorization));
  }

  // Stops before the redirect back to the client, whose callback nothing listens on.
  private static SsoNavigation navigateUntil(McpClientProfile client, String url) {
    return new SsoBrowser().navigate(url, next -> next.toString().startsWith(client.redirectUri()));
  }

  private static String authorizeUrl(JsonNode server, Authorization authorization) {
    return authorizeUrl(server, authorization.request());
  }

  private static String authorizeUrl(JsonNode server, Map<String, String> request) {
    return MockHttp.withQuery(
        onTestServer(server.path("authorization_endpoint").asText()), request);
  }

  private static String canonicalResource(JsonNode server) {
    return server.path("issuer").asText();
  }

  private static Map<String, String> withResource(Map<String, String> form, String resource) {
    Map<String, String> copy = new LinkedHashMap<>(form);
    copy.put("resource", resource);
    return copy;
  }

  private static String errorOf(HttpResponse<String> response) {
    return JsonUtils.readTree(response.body()).path("error").asText();
  }
}
