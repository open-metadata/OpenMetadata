package org.openmetadata.it.tests.mcp;

import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.onelogin.saml2.util.Util;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.sso.MockHttp;
import org.openmetadata.it.sso.browser.SsoBrowser;
import org.openmetadata.it.sso.browser.SsoNavigation;
import org.openmetadata.it.sso.config.SecurityConfigSwap;
import org.openmetadata.it.sso.config.SsoConfigs;
import org.openmetadata.it.sso.config.SsoServer;
import org.openmetadata.it.sso.oidc.MockOidcIdentity;
import org.openmetadata.it.sso.oidc.MockOidcProvider;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.security.ClientType;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.service.security.saml.MockSamlIdp;

/**
 * Each MCP client's recorded connection profile signs in to {@code /mcp} through a confidential
 * OIDC provider and calls a tool: registration, the authorization request, the provider login, the
 * consent page, the code, the tokens, a tool call as the signed-in user, refresh and revocation.
 * Nothing is written to the database on the client's behalf. The same connection is made with the
 * server's password form, through an LDAP directory and through a SAML identity provider.
 */
@Tag(TestLane.SERIAL)
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
class SsoMcpClientProfilesIT extends McpSignInTestBase {
  private static final String LDAP_BASE_DN = "dc=example,dc=com";
  private static final String LDAP_USERS_DN = "ou=users," + LDAP_BASE_DN;
  private static final String LDAP_BIND_DN = "cn=Directory Manager";
  private static final String LDAP_BIND_PASSWORD = "bind-password";
  private static final String SAML_IDP_ENTITY_ID = "https://idp.saml-it.invalid";
  private static final String SAML_IDP_HOST = URI.create(SAML_IDP_ENTITY_ID).getHost();
  private static final String SAML_SP_ENTITY_ID = "openmetadata-mcp-saml-it";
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

  static List<McpClientProfile> oauthClients() {
    return McpClientProfile.oauthClients();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("oauthClients")
  void clientSignsInThroughSsoAndCallsATool(McpClientProfile profile, TestNamespace ns)
      throws Exception {
    User user = createUser(new CreateUser(), ns.shortPrefix("mcp"));
    try {
      provider.signIn(MockOidcIdentity.forEmail(user.getEmail()));
      assertClientConnects(profile, user, this::approveConsent);
    } finally {
      hardDelete(user);
    }
  }

  /** With the basic provider the sign-in is the server's own password form, with no consent page. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("oauthClients")
  void clientSignsInWithAPasswordAndCallsATool(McpClientProfile profile, TestNamespace ns)
      throws Throwable {
    securityConfig.withVariant(
        SsoMcpClientProfilesIT::basicProvider,
        () -> {
          User user = createUser(withPassword(), ns.shortPrefix("mcp"));
          try {
            assertClientConnects(
                profile, user, (server, authorize) -> enterPassword(server, authorize, user));
          } finally {
            hardDelete(user);
          }
        });
  }

  /**
   * With LDAP the server's password form checks the person against the directory, with no consent
   * page. The OM account exists first: an MCP sign-in is for a person who already has one.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("oauthClients")
  void clientSignsInThroughLdapAndCallsATool(McpClientProfile profile, TestNamespace ns)
      throws Throwable {
    InMemoryDirectoryServer directory = startDirectory();
    try {
      int port = directory.getListenPort();
      securityConfig.withVariant(
          config -> SsoConfigs.ldap(config, port, LDAP_BIND_DN, LDAP_BIND_PASSWORD, LDAP_USERS_DN),
          () -> {
            User user = createUser(new CreateUser(), ns.shortPrefix("mcp"));
            try {
              directory.add(
                  "dn: uid=" + user.getName() + "," + LDAP_USERS_DN,
                  "objectClass: inetOrgPerson",
                  "uid: " + user.getName(),
                  "cn: " + user.getName(),
                  "sn: " + user.getName(),
                  "mail: " + user.getEmail(),
                  "userPassword: " + PASSWORD);
              assertClientConnects(
                  profile, user, (server, authorize) -> enterPassword(server, authorize, user));
            } finally {
              hardDelete(user);
            }
          });
    } finally {
      directory.shutDown(true);
    }
  }

  /**
   * With SAML the authorization request goes to the identity provider, whose signed response at the
   * ACS (RelayState carries the MCP request) leads to the consent page.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("oauthClients")
  void clientSignsInThroughSamlAndCallsATool(McpClientProfile profile, TestNamespace ns)
      throws Throwable {
    MockSamlIdp idp = new MockSamlIdp(SAML_IDP_ENTITY_ID);
    securityConfig.withVariant(
        config ->
            SsoConfigs.saml(config, SAML_IDP_ENTITY_ID, idp.idpCertificatePem(), SAML_SP_ENTITY_ID),
        () -> {
          User user = createUser(new CreateUser(), ns.shortPrefix("mcp"));
          try {
            assertClientConnects(
                profile,
                user,
                (server, authorize) -> signInAtSamlIdp(idp, server, authorize, user));
          } finally {
            hardDelete(user);
          }
        });
  }

  private static Map<String, String> signInAtSamlIdp(
      MockSamlIdp idp, JsonNode server, Map<String, String> authorize, User user) {
    SsoBrowser browser = new SsoBrowser();
    String authorizeUrl =
        MockHttp.withQuery(onTestServer(server.path("authorization_endpoint").asText()), authorize);
    SsoNavigation toIdp =
        browser.navigate(authorizeUrl, uri -> SAML_IDP_HOST.equals(uri.getHost()));
    Map<String, String> login = MockHttp.decode(toIdp.requirePendingUrl().getRawQuery());
    String requestId =
        Util.loadXML(Util.base64decodedInflated(login.get("SAMLRequest")))
            .getDocumentElement()
            .getAttribute("ID");
    String acsUrl = SsoServer.url(SsoServer.SAML_ACS_PATH);

    HttpResponse<String> acs =
        browser.postForm(
            acsUrl,
            Map.of(
                "SAMLResponse",
                idp.signedResponse(user.getEmail(), acsUrl, SAML_SP_ENTITY_ID, requestId),
                "RelayState",
                login.get("RelayState")));
    String consent =
        acs.headers()
            .firstValue(MockHttp.LOCATION)
            .map(location -> browser.navigate(onTestServer(location)).last().body())
            .orElse(acs.body());
    return decide(
        browser,
        consentPageIn(consent, "ACS answered " + acs.statusCode()),
        "approve",
        authorize.get("redirect_uri"));
  }

  private static InMemoryDirectoryServer startDirectory() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(LDAP_BASE_DN);
    config.addAdditionalBindCredentials(LDAP_BIND_DN, LDAP_BIND_PASSWORD);
    config.setListenerConfigs(
        InMemoryListenerConfig.createLDAPConfig(
            "default", InetAddress.getLoopbackAddress(), 0, null));
    config.setSchema(null);
    InMemoryDirectoryServer directory = new InMemoryDirectoryServer(config);
    directory.add("dn: " + LDAP_BASE_DN, "objectClass: domain", "dc: example");
    directory.add("dn: " + LDAP_USERS_DN, "objectClass: organizationalUnit", "ou: users");
    directory.startListening();
    return directory;
  }

  private static CreateUser withPassword() {
    return new CreateUser()
        .withPassword(PASSWORD)
        .withConfirmPassword(PASSWORD)
        .withCreatePasswordType(CreateUser.CreatePasswordType.ADMIN_CREATE);
  }

  private static SecurityConfiguration basicProvider(SecurityConfiguration config) {
    config
        .getAuthenticationConfiguration()
        .withProvider(AuthProvider.BASIC)
        .withProviderName("OpenMetadata")
        .withClientType(ClientType.PUBLIC);
    return config;
  }
}
