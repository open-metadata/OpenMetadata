package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.it.sso.SsoFlows.SESSION_COOKIE;
import static org.openmetadata.it.sso.SsoFlows.assertLoginEndsOnSignIn;
import static org.openmetadata.it.sso.SsoFlows.idTokenFrom;
import static org.openmetadata.it.sso.SsoFlows.loggedInUser;
import static org.openmetadata.it.sso.SsoFlows.login;
import static org.openmetadata.it.sso.SsoFlows.requireActiveSession;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.sso.MockHttp;
import org.openmetadata.it.sso.MockRequestJournal.RecordedRequest;
import org.openmetadata.it.sso.MockResponseGate;
import org.openmetadata.it.sso.browser.SsoBrowser;
import org.openmetadata.it.sso.browser.SsoNavigation;
import org.openmetadata.it.sso.config.SecurityConfigSwap;
import org.openmetadata.it.sso.config.SecurityConfigSwap.Answer;
import org.openmetadata.it.sso.config.SsoConfigs;
import org.openmetadata.it.sso.config.SsoServer;
import org.openmetadata.it.sso.oidc.MockOidcIdentity;
import org.openmetadata.it.sso.oidc.MockOidcProvider;
import org.openmetadata.it.sso.oidc.RefreshOutcome;
import org.openmetadata.it.sso.state.StoredSessions;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.schema.security.client.OidcClientConfig.ClientAuthenticationMethod;
import org.openmetadata.schema.system.SecurityValidationResponse;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.security.session.SessionStatus;
import org.openmetadata.service.security.session.UserSession;
import org.pac4j.core.context.HttpConstants;

/**
 * Confidential-client OIDC logins against an in-JVM identity provider: the browser signs in through
 * the server's authorization-code flow and receives the provider's own ID token.
 *
 * <p>The world it relies on: the server gives up on the provider's answer after pac4j's {@code
 * HttpConstants.DEFAULT_READ_TIMEOUT} (5 s)
 * (ADR:2026-12-16-sso-provider-calls-have-their-own-timeouts). OC-17 waits a held token exchange
 * out; OC-24 releases two held exchanges before the first one times out.
 */
@Tag(TestLane.SERIAL)
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
class SsoOidcConfidentialLoginIT {
  private static final String EMAIL_DOMAIN = "@open-metadata.org";
  private static final String REDIRECT_URI = "redirect_uri";
  private static final String CODE_CHALLENGE = "code_challenge";
  private static final String PROMPT = "prompt";
  private static final Duration TOKEN_EXCHANGE_ARRIVAL = Duration.ofSeconds(10);
  // The first held exchange times out DEFAULT_READ_TIMEOUT after it arrives, so the second
  // must arrive, and both be released, sooner.
  private static final Duration SECOND_TOKEN_EXCHANGE_ARRIVAL =
      Duration.ofMillis(HttpConstants.DEFAULT_READ_TIMEOUT).minusSeconds(1);
  // A released answer reaches the mock at once; this only bounds a mock that never answers.
  private static final Duration RELEASED_EXCHANGE_COMPLETION = Duration.ofSeconds(10);
  // What the sign-in page is told about a failed sign-in: a fixed code, never the provider's text.
  private static final String PROVIDER_REFUSED = "provider_refused";
  private static final String TOKEN_EXCHANGE_FAILED = "token_exchange_failed";
  private static final String ACCOUNT_NOT_ALLOWED = "account_not_allowed";
  private static final String CLIENT_AUTHENTICATION_PATH =
      "/authenticationConfiguration/oidcConfiguration/clientAuthenticationMethod";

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

  @BeforeEach
  void forgetEarlierRequests() {
    provider.clearJournal();
  }

  @Test
  @DisplayName("OC-01 a confidential login hands the browser the provider's own ID token")
  void loginRoundTripHandsTheBrowserTheProvidersIdToken(TestNamespace ns) {
    MockOidcIdentity alice = signInAs(ns, "alice");
    SsoBrowser browser = new SsoBrowser();

    SsoNavigation navigation = login(browser);

    assertEquals(SsoServer.url(SsoServer.SPA_CALLBACK_PATH), withoutFragment(navigation));
    String idToken = idTokenFrom(navigation);
    assertEquals(provider.lastIssuedIdToken(), idToken, "the server must not mint its own token");
    assertEquals(alice.email(), loggedInUserJson(browser, idToken).get("email").asText());
    UserSession session = requireActiveSession(browser);
    assertNotNull(session.getProviderRefreshToken(), "the provider refresh token is kept");
    List<RecordedRequest> tokenRequests = provider.tokenRequests();
    assertEquals(1, tokenRequests.size());
    assertEquals(
        SsoServer.url(SsoServer.CALLBACK_PATH), tokenRequests.getFirst().parameter(REDIRECT_URI));
  }

  @ParameterizedTest(name = "OC-04 a login with {0} is refused")
  @MethodSource("loginsWithoutATrustedCallback")
  void loginWithoutATrustedCallbackIsRefused(String loginUrl) {
    assertEquals(400, new SsoBrowser().get(loginUrl).statusCode());
  }

  static Stream<Named<String>> loginsWithoutATrustedCallback() {
    return Stream.of(
        Named.of("no return address", SsoServer.url(SsoServer.LOGIN_PATH)),
        Named.of(
            "an untrusted return address",
            loginReturningTo("https://evil.example.com/auth/callback")));
  }

  @Test
  @DisplayName("OC-04 a login returns to a callback the configuration adds to the trusted ones")
  void loginReturnsToAnAdditionalTrustedCallback() throws Throwable {
    String extraCallback = "https://app.example.com/auth/callback";
    securityConfig.withVariant(
        config -> {
          config
              .getAuthenticationConfiguration()
              .withAdditionalTrustedRedirectUris(List.of(extraCallback));
          return config;
        },
        () ->
            assertEquals(302, new SsoBrowser().get(loginReturningTo(extraCallback)).statusCode()));
  }

  @Test
  @DisplayName("OC-05 the authorization request carries the configured client, scope and nonce")
  void authorizationRequestCarriesTheConfiguredParameters(TestNamespace ns) {
    signInAs(ns, "request");

    login(new SsoBrowser());

    RecordedRequest authorize = provider.authorizeRequests().getFirst();
    assertEquals(MockOidcProvider.CLIENT_ID, authorize.parameter("client_id"));
    assertEquals("code", authorize.parameter("response_type"));
    assertEquals("query", authorize.parameter("response_mode"));
    assertEquals(SsoConfigs.SCOPE_WITH_REFRESH_TOKEN, authorize.parameter("scope"));
    assertEquals(SsoServer.url(SsoServer.CALLBACK_PATH), authorize.parameter(REDIRECT_URI));
    assertNotNull(authorize.parameter("state"));
    assertNotNull(authorize.parameter("nonce"), "nonces are on by default");
    assertNull(authorize.parameter(CODE_CHALLENGE), "PKCE is off by default");
  }

  @Test
  @DisplayName(
      "OC-05 PKCE, custom parameters, prompt and max_age reach the provider when configured")
  void configuredAuthorizationExtrasReachTheProvider(TestNamespace ns) throws Throwable {
    signInAs(ns, "extras");
    securityConfig.withVariant(
        config -> {
          oidcOf(config)
              .withDisablePkce(false)
              .withCustomParams(
                  Map.of("customParamKey1", "login_hint", "customParamValue1", "hint"))
              .withPrompt("login")
              .withMaxAge("3600");
          return config;
        },
        () -> {
          SsoNavigation navigation = login(new SsoBrowser());
          idTokenFrom(navigation);
          RecordedRequest authorize = provider.authorizeRequests().getFirst();
          assertEquals("S256", authorize.parameter("code_challenge_method"));
          assertNotNull(authorize.parameter(CODE_CHALLENGE));
          assertEquals("hint", authorize.parameter("login_hint"));
          assertEquals("login", authorize.parameter(PROMPT));
          assertEquals("3600", authorize.parameter("max_age"));
          assertNotNull(provider.tokenRequests().getFirst().parameter("code_verifier"));
        });
  }

  @Test
  @DisplayName("OC-05 a configured prompt=none or max_age=0 never reaches the provider")
  void configuredSilentPromptAndZeroMaxAgeAreNotSent(TestNamespace ns) throws Throwable {
    signInAs(ns, "silentcfg");
    securityConfig.withVariant(
        config -> {
          oidcOf(config).withPrompt("none").withMaxAge("0");
          return config;
        },
        () -> {
          idTokenFrom(login(new SsoBrowser()));
          RecordedRequest authorize = provider.authorizeRequests().getFirst();
          assertNull(authorize.parameter(PROMPT), "a configured prompt=none would loop");
          assertNull(authorize.parameter("max_age"), "max_age=0 forces a fresh login");
        });
  }

  @Test
  @DisplayName("OC-06 a silent login the provider cannot satisfy lands on the sign-in page")
  void silentLoginWithoutAProviderSessionLandsOnSignIn() {
    provider.signOut();
    SsoBrowser browser = new SsoBrowser();

    SsoNavigation navigation = browser.navigate(SsoServer.loginUrl() + "&prompt=none");

    assertEquals("none", provider.authorizeRequests().getFirst().parameter(PROMPT));
    assertEquals(
        URI.create(SsoServer.url("/signin")), navigation.finalUrl(), navigation.describe());
  }

  @Test
  @DisplayName("OC-06 a configured prompt=login is not replaced by a silent request")
  void configuredLoginPromptWinsOverASilentRequest(TestNamespace ns) throws Throwable {
    signInAs(ns, "forced");
    securityConfig.withVariant(
        config -> {
          oidcOf(config).withPrompt("login");
          return config;
        },
        () -> {
          new SsoBrowser().navigate(SsoServer.loginUrl() + "&prompt=none");
          assertEquals("login", provider.authorizeRequests().getFirst().parameter(PROMPT));
        });
  }

  @Test
  @DisplayName("OC-14 client_secret_basic sends the client credentials in the Authorization header")
  void clientSecretBasicSendsTheCredentialsInTheHeader(TestNamespace ns) throws Throwable {
    signInAs(ns, "basicauth");

    loginWithClientAuthentication(ClientAuthenticationMethod.CLIENT_SECRET_BASIC);

    RecordedRequest exchange = provider.tokenRequests().getLast();
    assertTrue(exchange.authorization().startsWith("Basic "), "credentials go in the header");
    assertNull(exchange.parameter("client_secret"));
  }

  @Test
  @DisplayName("OC-14 client_secret_post sends the client credentials in the request body")
  void clientSecretPostSendsTheCredentialsInTheBody(TestNamespace ns) throws Throwable {
    signInAs(ns, "postauth");

    loginWithClientAuthentication(ClientAuthenticationMethod.CLIENT_SECRET_POST);

    RecordedRequest exchange = provider.tokenRequests().getLast();
    assertNull(exchange.authorization(), "credentials go in the body");
    assertEquals(MockOidcProvider.CLIENT_SECRET, exchange.parameter("client_secret"));
  }

  @Test
  @DisplayName("OC-07 a provider that refuses the sign-in sends the browser back to sign in")
  void providerRefusalEndsOnTheSignInPage(TestNamespace ns) {
    MockOidcIdentity declined = signInAs(ns, "declined");
    provider.refuseNextAuthorization("access_denied");
    SsoBrowser browser = new SsoBrowser();

    SsoNavigation navigation = login(browser);

    assertLoginEndsOnSignIn(browser, navigation, PROVIDER_REFUSED);
    assertTrue(provider.tokenRequests().isEmpty(), "a refused login has no code to redeem");
    assertNoAccountFor(declined);
  }

  @Test
  @DisplayName("OC-14 a wrong client secret sends the browser back to sign in with the reason")
  void wrongClientSecretEndsOnTheSignInPage(TestNamespace ns) throws Throwable {
    MockOidcIdentity identity = signInAs(ns, "badsecret");
    securityConfig.withVariant(
        config -> {
          oidcOf(config).withSecret("not-the-registered-secret");
          return config;
        },
        () -> {
          SsoBrowser browser = new SsoBrowser();
          assertLoginEndsOnSignIn(browser, login(browser), TOKEN_EXCHANGE_FAILED);
        });
    assertNoAccountFor(identity);
  }

  @Test
  @DisplayName(
      "OC-17 a token endpoint that answers with an error sends the browser back to sign in")
  void tokenEndpointErrorEndsOnTheSignInPage(TestNamespace ns) {
    MockOidcIdentity identity = signInAs(ns, "tokenfail");
    provider.answerNextCodeExchangeWith(RefreshOutcome.serverError());
    SsoBrowser browser = new SsoBrowser();

    assertLoginEndsOnSignIn(browser, login(browser), TOKEN_EXCHANGE_FAILED);

    assertNoAccountFor(identity);
  }

  /** The server gives up on the held exchange after {@code HttpConstants.DEFAULT_READ_TIMEOUT}. */
  @Test
  @DisplayName(
      "OC-17 a token endpoint that does not answer in time sends the browser back to sign in")
  void tokenEndpointTimeoutEndsOnTheSignInPage(TestNamespace ns) {
    MockOidcIdentity identity = signInAs(ns, "tokentimeout");
    MockResponseGate unanswered = provider.holdNextTokenResponse();
    SsoBrowser browser = new SsoBrowser();
    try {
      SsoNavigation navigation = login(browser);

      assertTrue(unanswered.awaitArrival(Duration.ZERO), "the login reached the held exchange");
      assertLoginEndsOnSignIn(browser, navigation, TOKEN_EXCHANGE_FAILED);
    } finally {
      unanswered.release();
      // The released exchange still mints an ID token; let it land before the next test reads the
      // provider's last issued token.
      unanswered.awaitCompletion(RELEASED_EXCHANGE_COMPLETION);
    }
    assertNoAccountFor(identity);
  }

  @Test
  @DisplayName("ID-13 a new user signing in with self-signup off is sent back to sign in")
  void newUserWithSelfSignupOffEndsOnTheSignInPage(TestNamespace ns) throws Throwable {
    MockOidcIdentity stranger = signInAs(ns, "stranger");
    securityConfig.withVariant(
        config -> {
          config.getAuthenticationConfiguration().withEnableSelfSignup(false);
          return config;
        },
        () -> {
          SsoBrowser browser = new SsoBrowser();
          assertLoginEndsOnSignIn(browser, login(browser), ACCOUNT_NOT_ALLOWED);
        });
    assertNoAccountFor(stranger);
  }

  @Test
  @DisplayName("ID-13 a new user from an email domain that is not allowed is sent back to sign in")
  void newUserFromADomainThatIsNotAllowedEndsOnTheSignInPage(TestNamespace ns) throws Throwable {
    MockOidcIdentity outsider = signInAs(ns, "outsider");
    securityConfig.withVariant(
        config -> {
          config
              .getAuthorizerConfiguration()
              .withAllowedEmailRegistrationDomains(Set.of("registration-only.example.com"));
          return config;
        },
        () -> {
          SsoBrowser browser = new SsoBrowser();
          assertLoginEndsOnSignIn(browser, login(browser), ACCOUNT_NOT_ALLOWED);
        });
    assertNoAccountFor(outsider);
  }

  @ParameterizedTest(name = "OC-15 a security config with {0} is refused by a PUT")
  @EnumSource(
      value = ClientAuthenticationMethod.class,
      names = {"CLIENT_SECRET_JWT", "PRIVATE_KEY_JWT"})
  void unusableClientAuthenticationMethodIsRefusedByPut(ClientAuthenticationMethod unusable) {
    try {
      Answer put = SecurityConfigSwap.attemptPut(withClientAuthentication(unusable));

      assertEquals(400, put.status(), unusable + " was saved: " + put.body());
    } finally {
      securityConfig.restoreBaseline();
    }
  }

  @ParameterizedTest(name = "OC-15 a patch to {0} is refused")
  @EnumSource(
      value = ClientAuthenticationMethod.class,
      names = {"CLIENT_SECRET_JWT", "PRIVATE_KEY_JWT"})
  void unusableClientAuthenticationMethodIsRefusedByPatch(ClientAuthenticationMethod unusable) {
    try {
      Answer patch =
          SecurityConfigSwap.attemptPatch(
              "[{\"op\":\"add\",\"path\":\""
                  + CLIENT_AUTHENTICATION_PATH
                  + "\",\"value\":\""
                  + unusable.value()
                  + "\"}]");

      assertEquals(400, patch.status(), unusable + " was patched in: " + patch.body());
    } finally {
      securityConfig.restoreBaseline();
    }
  }

  @ParameterizedTest(name = "OC-15 a security config with {0} fails validation")
  @EnumSource(
      value = ClientAuthenticationMethod.class,
      names = {"CLIENT_SECRET_JWT", "PRIVATE_KEY_JWT"})
  void unusableClientAuthenticationMethodFailsValidation(ClientAuthenticationMethod unusable) {
    Answer validate = SecurityConfigSwap.attemptValidate(withClientAuthentication(unusable));

    assertEquals(200, validate.status(), validate.body());
    assertEquals(
        SecurityValidationResponse.Status.FAILED,
        JsonUtils.readValue(validate.body(), SecurityValidationResponse.class).getStatus(),
        unusable + " passed validation: " + validate.body());
  }

  @Test
  @DisplayName("OC-20 signing in again on a browser revokes only the session it replaces")
  void signingInAgainRevokesOnlyTheReplacedSession(TestNamespace ns) {
    signInAs(ns, "again");
    SsoBrowser laptop = new SsoBrowser();
    SsoBrowser phone = new SsoBrowser();
    idTokenFrom(login(laptop));
    idTokenFrom(login(phone));
    String firstLaptopSession = laptop.cookies().value(SESSION_COOKIE).orElseThrow();

    idTokenFrom(login(laptop));

    assertEquals(SessionStatus.REVOKED, StoredSessions.require(firstLaptopSession).getStatus());
    requireActiveSession(laptop);
    requireActiveSession(phone);
  }

  @Test
  @DisplayName("OC-21 logout refuses a GET")
  void logoutRefusesAGet(TestNamespace ns) {
    signInAs(ns, "logoutget");
    SsoBrowser browser = new SsoBrowser();
    idTokenFrom(login(browser));

    assertEquals(405, browser.get(SsoServer.url(SsoServer.LOGOUT_PATH)).statusCode());
  }

  @Test
  @DisplayName("OC-21 logout revokes the session locally and never calls the provider")
  void logoutRevokesTheSessionWithoutCallingTheProvider(TestNamespace ns) {
    signInAs(ns, "logout");
    SsoBrowser browser = new SsoBrowser();
    idTokenFrom(login(browser));
    String sessionId = requireActiveSession(browser).getId();
    provider.clearJournal();

    HttpResponse<String> logout = browser.post(SsoServer.url(SsoServer.LOGOUT_PATH));

    assertEquals(302, logout.statusCode());
    assertEquals(
        SsoServer.url("/logout"), logout.headers().firstValue(MockHttp.LOCATION).orElseThrow());
    assertEquals(SessionStatus.REVOKED, StoredSessions.require(sessionId).getStatus());
    assertTrue(provider.requests().isEmpty(), "logout must not call the provider");
  }

  @Test
  @DisplayName("OC-27 the provider's ID token stays valid after logout until it expires")
  void providersIdTokenStaysValidAfterLogout(TestNamespace ns) {
    signInAs(ns, "afterlogout");
    SsoBrowser browser = new SsoBrowser();
    String idToken = idTokenFrom(login(browser));
    assertEquals(302, browser.post(SsoServer.url(SsoServer.LOGOUT_PATH)).statusCode());

    HttpResponse<String> afterLogout = loggedInUser(browser, idToken);

    assertEquals(200, afterLogout.statusCode(), afterLogout.body());
  }

  @Test
  @DisplayName("OC-22 over http the session cookie is HttpOnly and SameSite=Lax, not Secure")
  void sessionCookieIsHttpOnlyAndLaxByDefault(TestNamespace ns) {
    signInAs(ns, "cookie");

    String lax = sessionCookieSetBy(login(new SsoBrowser()));

    assertTrue(
        lax.contains("HttpOnly") && lax.contains("Path=/") && lax.contains("SameSite=Lax"), lax);
    assertFalse(lax.contains("Secure"), lax);
  }

  @Test
  @DisplayName("OC-22 a forced secure session cookie is SameSite=None and Secure")
  void forcedSecureSessionCookieIsSameSiteNoneAndSecure(TestNamespace ns) throws Throwable {
    signInAs(ns, "securecookie");
    securityConfig.withVariant(
        config -> {
          config.getAuthenticationConfiguration().withForceSecureSessionCookie(true);
          return config;
        },
        () -> {
          String forced = sessionCookieSetBy(login(new SsoBrowser()));
          assertTrue(forced.contains("SameSite=None") && forced.contains("Secure"), forced);
        });
  }

  @Test
  @DisplayName("OC-23 a first login takes the provider's display name and an http(s) picture")
  void firstLoginTakesTheProvidersDisplayNameAndPicture(TestNamespace ns) {
    String picture = "https://pictures.example.com/" + ns.uniqueShortId() + ".png";
    MockOidcIdentity carol =
        MockOidcIdentity.forEmail(ns.shortPrefix("carol") + EMAIL_DOMAIN)
            .withDisplayName("Carol Danvers")
            .withClaim("picture", picture);
    provider.signIn(carol);

    idTokenFrom(login(new SsoBrowser()));

    User user = userFor(carol);
    assertEquals("Carol Danvers", user.getDisplayName());
    assertEquals(URI.create(picture), user.getProfile().getImages().getImage());
  }

  @Test
  @DisplayName("OC-23 a picture claim that is not an http(s) address is ignored")
  void nonWebPictureClaimIsIgnored(TestNamespace ns) {
    MockOidcIdentity dave =
        MockOidcIdentity.forEmail(ns.shortPrefix("dave") + EMAIL_DOMAIN)
            .withClaim("picture", "javascript:alert(1)");
    provider.signIn(dave);

    idTokenFrom(login(new SsoBrowser()));

    User user = userFor(dave);
    assertTrue(
        user.getProfile() == null || user.getProfile().getImages() == null,
        "no picture may be stored from a non-web claim");
  }

  @Test
  @DisplayName("a first login names the user from sub and keeps the mapped email claim (#29189)")
  void firstLoginKeepsTheMappedEmailClaim(TestNamespace ns) throws Throwable {
    MockOidcIdentity mapped =
        new MockOidcIdentity(
            ns.shortPrefix("claim-user"),
            ns.shortPrefix("claim.user.mapped") + EMAIL_DOMAIN,
            null,
            Map.of());
    provider.signIn(mapped);

    securityConfig.withVariant(
        config -> {
          config
              .getAuthenticationConfiguration()
              .withJwtPrincipalClaimsMapping(List.of("username:sub", "email:email"))
              .withEnableSelfSignup(true);
          return config;
        },
        () -> idTokenFrom(login(new SsoBrowser())));

    User user = SdkClients.adminClient().users().getByName(mapped.subject());
    assertEquals(mapped.email(), user.getEmail());
    assertNoAccountFor(mapped);
  }

  @Test
  @DisplayName("a login over the active-session cap revokes the least recently used session")
  void sessionLimitEvictsTheLeastRecentlyUsedSsoSession(TestNamespace ns) throws Throwable {
    signInAs(ns, "capped");

    securityConfig.withVariant(
        config -> {
          config.getAuthenticationConfiguration().withMaxActiveSessionsPerUser(2);
          return config;
        },
        () ->
            assertTheLeastRecentlyUsedSessionIsEvicted(
                new SsoBrowser(), new SsoBrowser(), new SsoBrowser()));
  }

  /**
   * The first browser signs in first but is used again after the second signs in, so the session
   * the third login evicts is the second one: least recently used, not oldest.
   */
  private static void assertTheLeastRecentlyUsedSessionIsEvicted(
      SsoBrowser usedAgain, SsoBrowser idle, SsoBrowser latest) {
    idTokenFrom(login(usedAgain));
    idTokenFrom(login(idle));
    String idleSession = idle.cookies().value(SESSION_COOKIE).orElseThrow();
    assertEquals(200, usedAgain.get(SsoServer.url(SsoServer.REFRESH_PATH)).statusCode());

    idTokenFrom(login(latest));

    assertEquals(SessionStatus.REVOKED, StoredSessions.require(idleSession).getStatus());
    requireActiveSession(usedAgain);
    requireActiveSession(latest);
  }

  @Test
  @DisplayName("OC-24 the first logins of a new user from two browsers create one account")
  void concurrentFirstLoginsCreateOneAccount(TestNamespace ns) {
    MockOidcIdentity erin = signInAs(ns, "erin");
    SsoBrowser first = new SsoBrowser();
    SsoBrowser second = new SsoBrowser();
    // Both token exchanges are held until both logins reach them, so the two callbacks go on to
    // look the user up and create the account together. That makes the race likely rather than
    // certain; ConcurrentFirstOidcLoginTest covers the adoption itself.
    MockResponseGate firstExchange = provider.holdNextTokenResponse();
    MockResponseGate secondExchange = provider.holdNextTokenResponse();

    CompletableFuture<SsoNavigation> firstLogin = CompletableFuture.supplyAsync(() -> login(first));
    CompletableFuture<SsoNavigation> secondLogin =
        CompletableFuture.supplyAsync(() -> login(second));
    try {
      assertTrue(
          firstExchange.awaitArrival(TOKEN_EXCHANGE_ARRIVAL),
          "no login reached the token exchange");
      assertTrue(
          secondExchange.awaitArrival(SECOND_TOKEN_EXCHANGE_ARRIVAL),
          "the second login did not reach the token exchange before the first one's would time out");
    } finally {
      firstExchange.release();
      secondExchange.release();
    }

    idTokenFrom(firstLogin.join());
    idTokenFrom(secondLogin.join());
    assertEquals(requireActiveSession(first).getUserId(), requireActiveSession(second).getUserId());
    assertEquals(erin.email(), userFor(erin).getEmail());
  }

  @Test
  @DisplayName("OC-28 the server never calls the provider's userinfo endpoint")
  void serverNeverCallsUserinfo(TestNamespace ns) {
    signInAs(ns, "userinfo");

    idTokenFrom(login(new SsoBrowser()));

    assertTrue(provider.userinfoRequests().isEmpty(), "claims come only from the ID token");
  }

  private static void loginWithClientAuthentication(ClientAuthenticationMethod method)
      throws Throwable {
    securityConfig.withVariant(
        config -> {
          oidcOf(config).withClientAuthenticationMethod(method);
          return config;
        },
        () -> idTokenFrom(login(new SsoBrowser())));
  }

  private static MockOidcIdentity signInAs(TestNamespace ns, String name) {
    MockOidcIdentity identity = MockOidcIdentity.forEmail(ns.shortPrefix(name) + EMAIL_DOMAIN);
    provider.signIn(identity);
    return identity;
  }

  private static SecurityConfiguration withClientAuthentication(ClientAuthenticationMethod method) {
    SecurityConfiguration candidate = securityConfig.baselineCopy();
    oidcOf(candidate).withClientAuthenticationMethod(method);
    return candidate;
  }

  private static OidcClientConfig oidcOf(SecurityConfiguration config) {
    return config.getAuthenticationConfiguration().getOidcConfiguration();
  }

  private static void assertNoAccountFor(MockOidcIdentity identity) {
    String name = identity.email().substring(0, identity.email().indexOf('@'));
    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().users().getByName(name),
            "a failed sign-in must not create " + name);
    assertEquals(404, missing.getStatusCode(), missing.getMessage());
  }

  private static User userFor(MockOidcIdentity identity) {
    String name = identity.email().substring(0, identity.email().indexOf('@'));
    return SdkClients.adminClient().users().getByName(name, "profile");
  }

  private static JsonNode loggedInUserJson(SsoBrowser browser, String idToken) {
    HttpResponse<String> response = loggedInUser(browser, idToken);
    assertEquals(200, response.statusCode(), response.body());
    return JsonUtils.readTree(response.body());
  }

  private static String sessionCookieSetBy(SsoNavigation navigation) {
    return navigation.hopTo(SsoServer.CALLBACK_PATH).orElseThrow().setCookies().stream()
        .filter(
            cookie ->
                cookie.startsWith(SESSION_COOKIE + "=")
                    && !cookie.startsWith(SESSION_COOKIE + "=;"))
        .findFirst()
        .orElseThrow(() -> new AssertionError("The callback set no session cookie"));
  }

  private static String loginReturningTo(String redirectUri) {
    return MockHttp.withQuery(
        SsoServer.url(SsoServer.LOGIN_PATH), Map.of("redirectUri", redirectUri));
  }

  private static String withoutFragment(SsoNavigation navigation) {
    String url = navigation.finalUrl().toString();
    return url.substring(0, url.indexOf('#'));
  }
}
