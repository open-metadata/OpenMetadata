package org.openmetadata.service.security;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.SecurityUtil.findTeamsFromClaims;
import static org.openmetadata.service.security.SecurityUtil.getClaimAsList;
import static org.openmetadata.service.security.SecurityUtil.isEmailRegistrationDomainAllowed;
import static org.openmetadata.service.security.SecurityUtil.trustedRedirects;
import static org.openmetadata.service.security.SecurityUtil.writeJsonResponse;
import static org.openmetadata.service.security.jwt.JWTTokenGenerator.ROLES_CLAIM;
import static org.pac4j.core.util.CommonHelper.assertNotNull;
import static org.pac4j.core.util.CommonHelper.isNotEmpty;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.proc.BadJWTException;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.AuthorizationCodeGrant;
import com.nimbusds.oauth2.sdk.AuthorizationGrant;
import com.nimbusds.oauth2.sdk.ErrorObject;
import com.nimbusds.oauth2.sdk.TokenErrorResponse;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.TokenResponse;
import com.nimbusds.oauth2.sdk.auth.ClientAuthentication;
import com.nimbusds.oauth2.sdk.auth.ClientAuthenticationMethod;
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic;
import com.nimbusds.oauth2.sdk.auth.ClientSecretPost;
import com.nimbusds.oauth2.sdk.auth.PrivateKeyJWT;
import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import com.nimbusds.oauth2.sdk.http.HTTPResponse;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.pkce.CodeChallenge;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.AuthenticationErrorResponse;
import com.nimbusds.openid.connect.sdk.AuthenticationRequest;
import com.nimbusds.openid.connect.sdk.AuthenticationResponse;
import com.nimbusds.openid.connect.sdk.AuthenticationResponseParser;
import com.nimbusds.openid.connect.sdk.AuthenticationSuccessResponse;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponse;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponseParser;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.nimbusds.openid.connect.sdk.token.OIDCTokens;
import com.nimbusds.openid.connect.sdk.validators.BadJWTExceptions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.ServiceUnavailableException;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.audit.AuditLogRepository;
import org.openmetadata.service.auth.JwtResponse;
import org.openmetadata.service.exception.AuthenticationException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.session.SessionRefreshInProgressException;
import org.openmetadata.service.security.session.SessionService;
import org.openmetadata.service.security.session.SessionStatus;
import org.openmetadata.service.security.session.UserSession;
import org.openmetadata.service.util.TokenUtil;
import org.openmetadata.service.util.UserUtil;
import org.pac4j.core.exception.TechnicalException;
import org.pac4j.core.util.CommonHelper;
import org.pac4j.oidc.client.AzureAd2Client;
import org.pac4j.oidc.client.GoogleOidcClient;
import org.pac4j.oidc.client.OidcClient;
import org.pac4j.oidc.config.AzureAd2OidcConfiguration;
import org.pac4j.oidc.config.OidcConfiguration;
import org.pac4j.oidc.config.method.IPrivateKeyJwtClientAuthnMethodConfig;
import org.pac4j.oidc.credentials.OidcCredentials;

@Slf4j
public class AuthenticationCodeFlowHandler implements AuthServeletHandler {
  private static final Collection<ClientAuthenticationMethod> SUPPORTED_METHODS =
      Arrays.asList(
          ClientAuthenticationMethod.CLIENT_SECRET_POST,
          ClientAuthenticationMethod.CLIENT_SECRET_BASIC,
          ClientAuthenticationMethod.PRIVATE_KEY_JWT,
          ClientAuthenticationMethod.NONE);

  private static final Set<OidcClientConfig.ClientAuthenticationMethod>
      USABLE_CLIENT_AUTHENTICATION =
          Set.of(
              OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_BASIC,
              OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_POST);

  // OIDC spec error codes meaning "silent auth not possible; interactive login required"
  private static final Set<String> SILENT_AUTH_ERRORS =
      Set.of(
          "login_required",
          "interaction_required",
          "consent_required",
          "account_selection_required");

  public static final String DEFAULT_PRINCIPAL_DOMAIN = "openmetadata.org";
  public static final String REDIRECT_URI_KEY = "redirectUri";
  public static final String PROMPT_KEY = "prompt";

  private static final String SILENT_PROMPT = "none";
  // The only prompt a login request may ask for itself; any other value stays admin policy.
  private static final Set<String> REQUESTABLE_PROMPTS = Set.of(SILENT_PROMPT);
  private static final String FORCED_LOGIN_PROMPT = "login";
  private static final String FORCED_REAUTHENTICATION_MAX_AGE = "0";

  static final String MCP_CALLBACK_PATH = "/mcp/callback";
  private static final String AUTH_CALLBACK_PATH = "/auth/callback";
  private static final String CALLBACK_SERVLET_PATH = "/callback";
  private static final String SIGNIN_PATH = "/signin";
  private static final String LOGOUT_PATH = "/logout";

  static final String SESSION_REVOKED_DURING_REFRESH = "Session revoked during refresh";
  static final String AUTHORIZATION_CODE_REQUIRED = "Authorization code is required";
  static final String ACR_VALUES_PARAM = "acr_values";
  static final String ACR_CLAIM = "acr";
  static final String MISSING_ACR_CLAIM = "Missing JWT acr claim";
  static final String UNEXPECTED_ACR_CLAIM = "Unexpected JWT acr claim";

  /** The browser renews a minute before its token expires; a shorter-lived one would loop. */
  private static final long BROWSER_RENEWAL_MARGIN_MILLIS = TimeUnit.SECONDS.toMillis(60);

  public static final String OIDC_CREDENTIAL_PROFILE = "oidcCredentialProfile";
  public static final String SIGN_IN_FAILURE_ATTRIBUTE = "signInFailure";
  public static final String SESSION_REDIRECT_URI = "sessionRedirectUri";
  public static final String SESSION_SSO_CALLBACK_URL = "googleCallbackUrl";

  private static volatile AuthenticationCodeFlowHandler latestInstance;

  @Getter private final boolean publicMcpClient;
  private OidcClient client;
  private List<String> claimsOrder;
  private Map<String, String> claimsMapping;
  private String teamClaimMapping;
  private String serverUrl;
  private ClientAuthentication clientAuthentication;
  private String principalDomain;
  private String maxAge;
  private String promptType;

  /** Verification inputs from the same configuration that performs this provider code exchange. */
  public record McpTokenVerification(
      List<String> keySetUrls,
      String issuer,
      String audience,
      boolean publicClient,
      AuthProvider provider) {
    public McpTokenVerification {
      keySetUrls = List.copyOf(listOrEmpty(keySetUrls));
      CommonHelper.assertNotBlank("OIDC client ID", audience);
    }
  }

  @Getter private volatile McpTokenVerification mcpTokenVerification;
  @Getter private String providerIssuer;
  @Getter private URL providerKeySetUrl;
  private AuthenticationConfiguration authenticationConfiguration;
  private AuthorizerConfiguration authorizerConfiguration;
  private final SessionService sessionService;
  private final OidcProviderTokenRefresher providerTokenRefresher;

  private static volatile java.util.function.Predicate<String> mcpStateChecker;

  public static void setMcpStateChecker(java.util.function.Predicate<String> checker) {
    mcpStateChecker = checker;
  }

  public static boolean isMcpState(String state) {
    java.util.function.Predicate<String> checker = mcpStateChecker;
    if (checker == null || state == null) {
      return false;
    }
    try {
      return checker.test(state);
    } catch (Exception e) {
      LOG.debug("MCP state check failed: {}", e.getMessage());
      return false;
    }
  }

  // Persists the OIDC round-trip state/nonce/PKCE-verifier against the MCP pending request. It runs
  // inside handleLogin() before the provider redirect is issued, so the returning /callback?state=
  // is always resolvable (isMcpState -> findByPac4jState) even on a very fast round-trip. The MCP
  // module owns the pending-request store, so it registers the implementation here.
  @FunctionalInterface
  public interface McpPendingStatePersister {
    void persist(HttpServletRequest request, String state, String nonce, String codeVerifier);
  }

  private static volatile McpPendingStatePersister mcpPendingStatePersister;

  public static void setMcpPendingStatePersister(McpPendingStatePersister persister) {
    mcpPendingStatePersister = persister;
  }

  public AuthenticationCodeFlowHandler(
      AuthenticationConfiguration authenticationConfiguration,
      AuthorizerConfiguration authorizerConfiguration,
      SessionService sessionService) {
    this(authenticationConfiguration, authorizerConfiguration, sessionService, false);
  }

  AuthenticationCodeFlowHandler(
      AuthenticationConfiguration authenticationConfiguration,
      AuthorizerConfiguration authorizerConfiguration,
      SessionService sessionService,
      boolean publicMcpClient) {
    // Assert oidcConfig and Callback Url
    CommonHelper.assertNotNull(
        "OidcConfiguration", authenticationConfiguration.getOidcConfiguration());
    CommonHelper.assertNotBlank(
        "CallbackUrl", authenticationConfiguration.getOidcConfiguration().getCallbackUrl());
    CommonHelper.assertNotBlank(
        "ServerUrl", authenticationConfiguration.getOidcConfiguration().getServerUrl());

    // Build Required Params
    this.authenticationConfiguration = authenticationConfiguration;
    this.authorizerConfiguration = authorizerConfiguration;
    this.sessionService = sessionService;
    this.providerTokenRefresher =
        new OidcProviderTokenRefresher(
            grant -> createTokenRequest(client.getConfiguration(), clientAuthentication, grant),
            request -> executeTokenHttpRequest(client.getConfiguration(), request));
    this.publicMcpClient = publicMcpClient;
    initializeFields();
    if (!publicMcpClient) {
      latestInstance = this;
    }
  }

  public static AuthenticationCodeFlowHandler getInstance() {
    AuthenticationCodeFlowHandler instance = latestInstance;
    if (instance == null) {
      throw new IllegalStateException(
          "AuthenticationCodeFlowHandler has not been initialized. "
              + "Ensure an OIDC AuthServeletHandler is created via AuthServeletHandlerFactory first.");
    }
    return instance;
  }

  public static HttpSession getHttpSession(HttpServletRequest request, boolean createSession) {
    HttpSession session = request.getSession(false);
    if (session == null && createSession) {
      session = request.getSession(true);
    }
    return session;
  }

  public OidcClient getClient() {
    return client;
  }

  public synchronized void updateConfiguration(
      AuthenticationConfiguration authenticationConfiguration,
      AuthorizerConfiguration authorizerConfiguration) {
    this.authenticationConfiguration = authenticationConfiguration;
    this.authorizerConfiguration = authorizerConfiguration;
    initializeFields();
  }

  private void initializeFields() {
    this.client =
        buildOidcClient(
            authenticationConfiguration.getOidcConfiguration(),
            publicMcpClient ? authenticationConfiguration.getProvider() : null);
    client.setCallbackUrl(authenticationConfiguration.getOidcConfiguration().getCallbackUrl());
    // Create the OIDC metadata resolver during single-threaded startup so concurrent logins never
    // race to lazily initialize it. pac4j 6 normally does this in client.init(), but OM does not
    // call it. resolveProviderMetadata() then reads the initialized, cached resolver.
    client.getConfiguration().ensuresMetadataResolverInitialized();

    this.serverUrl = authenticationConfiguration.getOidcConfiguration().getServerUrl();
    this.claimsOrder = authenticationConfiguration.getJwtPrincipalClaims();
    // The same parsing the request filter and Test Login use, so a test cannot resolve a different
    // principal than this login does.
    this.claimsMapping =
        SecurityUtil.buildPrincipalClaimsMapping(
            authenticationConfiguration.getJwtPrincipalClaimsMapping());
    validatePrincipalClaimsMapping(claimsMapping);
    this.teamClaimMapping = authenticationConfiguration.getJwtTeamClaimMapping();
    this.principalDomain =
        SecurityUtil.resolvePrincipalDomain(
            authorizerConfiguration.getPrincipalDomain(),
            authorizerConfiguration.getAllowedEmailDomains(),
            authorizerConfiguration.getAllowedDomains());
    this.maxAge = normalizeMaxAge(authenticationConfiguration.getOidcConfiguration().getMaxAge());
    this.promptType =
        normalizePrompt(authenticationConfiguration.getOidcConfiguration().getPrompt());
    this.clientAuthentication = getClientAuthentication(client.getConfiguration());
    OIDCProviderMetadata providerMetadata = resolveProviderMetadata(client.getConfiguration());
    this.providerIssuer =
        providerMetadata.getIssuer() == null ? null : providerMetadata.getIssuer().getValue();
    this.providerKeySetUrl = keySetUrlOf(providerMetadata);
    this.mcpTokenVerification =
        new McpTokenVerification(
            authenticationConfiguration.getPublicKeyUrls(),
            providerIssuer,
            client.getConfiguration().getClientId(),
            publicMcpClient,
            authenticationConfiguration.getProvider());
  }

  private static URL keySetUrlOf(OIDCProviderMetadata providerMetadata) {
    URI keySetUri = providerMetadata.getJWKSetURI();
    try {
      return keySetUri == null ? null : keySetUri.toURL();
    } catch (MalformedURLException | IllegalArgumentException e) {
      throw new TechnicalException("Identity provider published an invalid jwks_uri", e);
    }
  }

  /** Whether this handler signs users in for {@code oidcClient}: same client, same provider. */
  public boolean servesClient(OidcClientConfig oidcClient) {
    OidcClientConfig current = authenticationConfiguration.getOidcConfiguration();
    return oidcClient != null
        && Objects.equals(current.getId(), oidcClient.getId())
        && StringUtils.trimToEmpty(current.getDiscoveryUri())
            .equals(StringUtils.trimToEmpty(oidcClient.getDiscoveryUri()));
  }

  /**
   * max_age=0 obliges the identity provider to make the user log in again on every authorization
   * request, which turns a silent re-authentication into a credential prompt even while the
   * provider session is alive. It was the shipped default for years, so treat it as unset; forced
   * re-authentication is what prompt=login is for.
   */
  static String normalizeMaxAge(String configuredMaxAge) {
    String maxAge = configuredMaxAge == null ? null : configuredMaxAge.trim();
    boolean forcesReauthentication = FORCED_REAUTHENTICATION_MAX_AGE.equals(maxAge);
    if (forcesReauthentication) {
      LOG.warn(
          "Ignoring OIDC maxAge=0: it makes the identity provider demand a fresh login on every "
              + "authorization request. Set the OIDC prompt to 'login' to force re-authentication.");
    }
    return nullOrEmpty(maxAge) || forcesReauthentication ? null : maxAge;
  }

  /**
   * A configured prompt=none makes every sign-in silent: a user without a live provider session
   * gets login_required, is sent back to the sign-in page, and auto-redirect starts the same request
   * again, so they can never reach the provider's login form. Silent re-authentication is already
   * requested per login when it can succeed, so treat it as unset.
   * ADR:2026-12-07-sign-in-ignores-a-configured-oidc-prompt-none-and-max-age-0
   */
  static String normalizePrompt(String configuredPrompt) {
    String prompt = configuredPrompt == null ? null : configuredPrompt.trim();
    boolean forcesSilentLogin = SILENT_PROMPT.equalsIgnoreCase(prompt);
    if (forcesSilentLogin) {
      LOG.warn(
          "Ignoring OIDC prompt=none: users without an identity provider session could never sign "
              + "in. Leave the prompt empty; OpenMetadata asks for silent sign-in when it can work.");
    }
    return nullOrEmpty(prompt) || forcesSilentLogin ? null : prompt;
  }

  static OidcClient buildOidcClient(OidcClientConfig clientConfig) {
    return buildOidcClient(clientConfig, null);
  }

  private static OidcClient buildOidcClient(
      OidcClientConfig clientConfig, AuthProvider publicProvider) {
    final boolean publicMcpClient = publicProvider != null;
    String id = clientConfig.getId();
    String secret = clientConfig.getSecret();
    if (CommonHelper.isNotBlank(id) && (publicMcpClient || CommonHelper.isNotBlank(secret))) {
      OidcConfiguration configuration =
          publicMcpClient ? new PublicOidcConfiguration(publicProvider) : new OidcConfiguration();
      configuration.setClientId(id);

      configuration.setResponseMode("query");

      // Add Secret
      if (!publicMcpClient && CommonHelper.isNotBlank(secret)) {
        configuration.setSecret(secret);
      }

      // Response Type
      String responseType = clientConfig.getResponseType();
      if (CommonHelper.isNotBlank(responseType)) {
        configuration.setResponseType(responseType);
      }

      String scope = clientConfig.getScope();
      if (CommonHelper.isNotBlank(scope)) {
        configuration.setScope(scope);
      }

      String discoveryUri = clientConfig.getDiscoveryUri();
      if (CommonHelper.isNotBlank(discoveryUri)) {
        configuration.setDiscoveryURI(discoveryUri);
      }

      String useNonce = clientConfig.getUseNonce();
      if (CommonHelper.isNotBlank(useNonce)) {
        configuration.setUseNonce(Boolean.parseBoolean(useNonce));
      }

      String jwsAlgo = clientConfig.getPreferredJwsAlgorithm();
      if (CommonHelper.isNotBlank(jwsAlgo)) {
        configuration.setPreferredJwsAlgorithm(JWSAlgorithm.parse(jwsAlgo));
      }

      String maxClockSkew = clientConfig.getMaxClockSkew();
      if (CommonHelper.isNotBlank(maxClockSkew)) {
        configuration.setMaxClockSkew(Integer.parseInt(maxClockSkew));
      }

      String clientAuthenticationMethod =
          clientConfig.getClientAuthenticationMethod() != null
              ? clientConfig.getClientAuthenticationMethod().value()
              : null;
      if (CommonHelper.isNotBlank(clientAuthenticationMethod)) {
        configuration.setClientAuthenticationMethod(
            ClientAuthenticationMethod.parse(clientAuthenticationMethod));
      }

      // Disable PKCE
      configuration.setDisablePkce(clientConfig.getDisablePkce());

      try {
        MCPConfiguration mcpConfig = SecurityConfigurationManager.getCurrentMcpConfig();
        if (mcpConfig != null) {
          if (mcpConfig.getConnectTimeout() != null) {
            configuration.setConnectTimeout(mcpConfig.getConnectTimeout());
          }
          if (mcpConfig.getReadTimeout() != null) {
            configuration.setReadTimeout(mcpConfig.getReadTimeout());
          }
        }
      } catch (Exception e) {
        LOG.warn(
            "Failed to configure OIDC client HTTP timeouts from MCP config: {}", e.getMessage());
      }

      // Add Custom Params
      if (clientConfig.getCustomParams() != null) {
        for (int j = 1; j <= 5; ++j) {
          if (clientConfig.getCustomParams().containsKey(String.format("customParamKey%d", j))) {
            configuration.addCustomParam(
                clientConfig.getCustomParams().get(String.format("customParamKey%d", j)),
                clientConfig.getCustomParams().get(String.format("customParamValue%d", j)));
          }
        }
      }

      String type = clientConfig.getType();
      OidcClient oidcClient;
      if ("azure".equalsIgnoreCase(type)) {
        AzureAd2OidcConfiguration azureAdConfiguration =
            new AzureAd2OidcConfiguration(configuration);
        azureAdConfiguration.setDisablePkce(configuration.isDisablePkce());
        String tenant = clientConfig.getTenant();
        if (CommonHelper.isNotBlank(tenant)) {
          azureAdConfiguration.setTenant(tenant);
        }

        oidcClient = new AzureAd2Client(azureAdConfiguration);
      } else if ("google".equalsIgnoreCase(type)) {
        oidcClient = new GoogleOidcClient(configuration);
        // Google needs it as param
        oidcClient.getConfiguration().getCustomParams().put("access_type", "offline");
      } else {
        oidcClient = new OidcClient(configuration);
      }

      if (publicMcpClient) {
        final OidcConfiguration publicConfiguration = oidcClient.getConfiguration();
        publicConfiguration.setWithState(true);
        publicConfiguration.setUseNonce(true);
        publicConfiguration.setDisablePkce(false);
        publicConfiguration.setPkceMethod(CodeChallengeMethod.S256);
      }
      oidcClient.setName(String.format("OMOidcClient%s", oidcClient.getName()));
      return oidcClient;
    }
    throw new IllegalArgumentException(
        "Client ID and Client Secret is required to create OidcClient");
  }

  // Login
  public void handleLogin(HttpServletRequest req, HttpServletResponse resp) {
    try {
      String requestedRedirectUri = req.getParameter(REDIRECT_URI_KEY);

      // Determine the redirect URI to store in the pending session based on the flow:
      // 1. MCP OAuth flow: requestedRedirectUri contains /mcp/callback
      //    - MCP handles its own final redirect
      // 2. Web login flow: any other redirect URI
      String redirectUri;
      boolean isMcpFlow = isMcpRedirectUri(requestedRedirectUri);
      if (isMcpFlow) {
        redirectUri = requestedRedirectUri;
        LOG.debug(
            "MCP OAuth flow detected - using registered callback URL, final redirect: {}",
            redirectUri);
      } else {
        redirectUri = requireRedirectUri(requestedRedirectUri);
      }

      Map<String, String> params = buildLoginParams(client.getConfiguration());
      params.put(OidcConfiguration.REDIRECT_URI, client.getCallbackUrl());

      PendingLoginContext pendingLoginContext =
          addStateAndNonceParameters(client.getConfiguration(), params);
      if (isMcpFlow) {
        persistMcpPendingState(req, pendingLoginContext);
      }
      revokeTheSessionThisLoginReplaces(req, resp);
      sessionService.createPendingSession(
          req,
          resp,
          authenticationConfiguration.getProvider().value(),
          redirectUri,
          pendingLoginContext.state(),
          pendingLoginContext.nonce(),
          pendingLoginContext.pkceVerifier());

      String prompt = resolvePrompt(req.getParameter(PROMPT_KEY), isMcpFlow);
      if (!nullOrEmpty(prompt)) {
        params.put(OidcConfiguration.PROMPT, prompt);
      }

      if (!nullOrEmpty(maxAge)) {
        params.put(OidcConfiguration.MAX_AGE, maxAge);
      }

      String location = buildLoginAuthenticationRequestUrl(client.getConfiguration(), params);
      LOG.debug("Authentication request url: {}", location);
      resp.sendRedirect(location);
    } catch (IllegalArgumentException e) {
      try {
        org.openmetadata.service.security.SecurityUtil.writeErrorResponse(
            resp, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
      } catch (IOException ioException) {
        LOG.error("Failed to write invalid redirect response", ioException);
      }
    } catch (Exception e) {
      getErrorMessage(resp, new TechnicalException(e));
    }
  }

  /**
   * prompt=none asks the IdP to authenticate only if it can do so with no user interaction. The
   * browser requests it for a single login when it re-authenticates a user whose OpenMetadata
   * session ended while the IdP session may still be alive, unless the admin configured
   * prompt=login. An MCP client never gets it: it has just opened a fresh browser context precisely
   * so the user can log in, so silent auth there can only come back as login_required (#32671). The
   * configured prompt (login, consent, select_account) is deliberate admin policy and applies to
   * both; a configured prompt=none never reaches here, see {@link #normalizePrompt}.
   */
  private String resolvePrompt(String requestedPrompt, boolean isMcpFlow) {
    return isMcpFlow ? promptType : requestedPromptOrConfigured(requestedPrompt);
  }

  private String requestedPromptOrConfigured(String requestedPrompt) {
    boolean isRequestable =
        requestedPrompt != null && REQUESTABLE_PROMPTS.contains(requestedPrompt);
    if (!nullOrEmpty(requestedPrompt) && !isRequestable) {
      LOG.debug("Ignoring unsupported prompt request parameter '{}'", requestedPrompt);
    }
    return isRequestable && !isForcedLogin(promptType) ? requestedPrompt : promptType;
  }

  /**
   * prompt=login is the admin asking for credentials on every sign-in, so a silent request must not
   * replace it. The re-login is a full-page redirect, so the identity provider can show its form and
   * the user still lands back where they were.
   */
  private static boolean isForcedLogin(String prompt) {
    return prompt != null
        && Arrays.stream(prompt.split("\\s+")).anyMatch(FORCED_LOGIN_PROMPT::equalsIgnoreCase);
  }

  public String getMcpCallbackUrl() {
    return serverUrl + MCP_CALLBACK_PATH;
  }

  private boolean isMcpRedirectUri(String redirectUri) {
    return getMcpCallbackUrl().equals(redirectUri);
  }

  /**
   * Whether this request's cookie names the pending login that sent {@code state} to the provider.
   * Unlike {@link SessionService#getPendingSession}, it leaves the browser's cookie alone.
   */
  public boolean hasPendingLoginFor(HttpServletRequest req, String state) {
    return sessionService
        .getSession(req)
        .filter(session -> session.getStatus() == SessionStatus.PENDING)
        .filter(session -> !session.isExpired(System.currentTimeMillis()))
        .map(UserSession::getState)
        .filter(pendingState -> pendingState.equals(state))
        .isPresent();
  }

  /**
   * The pending session's cookie replaces the browser's current one, and nothing reaches that
   * session again. Left active, it would keep its refresh tokens until it expires and count toward
   * maxActiveSessionsPerUser, so signing in again on one browser could evict another device.
   */
  private void revokeTheSessionThisLoginReplaces(HttpServletRequest req, HttpServletResponse resp) {
    sessionService
        .getActiveSession(req, resp)
        .ifPresent(session -> sessionService.revokeSession(session.getId()));
  }

  private void persistMcpPendingState(HttpServletRequest req, PendingLoginContext context) {
    McpPendingStatePersister persister = mcpPendingStatePersister;
    if (persister != null) {
      persister.persist(req, context.state(), context.nonce(), context.pkceVerifier());
    }
  }

  @FunctionalInterface
  public interface McpIdTokenVerifier {
    JWTClaimsSet verify(String rawToken) throws GeneralSecurityException;
  }

  @Override
  public void handleCallback(HttpServletRequest req, HttpServletResponse resp) {
    if (publicMcpClient) {
      throw new IllegalStateException("Public MCP sign-in requires ID token verification");
    }
    completeCallback(req, resp, null);
  }

  public JWTClaimsSet handleMcpCallback(
      HttpServletRequest req, HttpServletResponse resp, McpIdTokenVerifier verifier) {
    return completeCallback(req, resp, Objects.requireNonNull(verifier));
  }

  private JWTClaimsSet completeCallback(
      HttpServletRequest req, HttpServletResponse resp, McpIdTokenVerifier mcpVerifier) {
    JWTClaimsSet completedClaims = null;
    UserSession pendingSession = null;
    try {
      Optional<UserSession> maybePendingSession = sessionService.getPendingSession(req, resp);
      if (maybePendingSession.isEmpty()) {
        // The cookie points at no live pending session (invalidated, restarted, or already
        // consumed). A 500 here strands the browser in a login loop; getPendingSession has
        // already cleared the stale cookie, so route the user to interactive signin instead.
        LOG.warn("No pending session found for callback, redirecting to signin");
        resp.sendRedirect(deploymentUrl(SIGNIN_PATH));
        return null;
      }
      pendingSession = maybePendingSession.get();

      LOG.debug(
          "Performing Auth Callback For User Session: {} ",
          SessionService.truncateId(pendingSession.getId()));
      String computedCallbackUrl = client.getCallbackUrl();
      Map<String, List<String>> parameters = retrieveCallbackParameters(req);
      AuthenticationResponse response =
          AuthenticationResponseParser.parse(new URI(computedCallbackUrl), parameters);

      if (response instanceof AuthenticationErrorResponse authenticationErrorResponse) {
        // login_required & friends are the IdP's spec-defined "silent auth not possible"
        // replies (e.g. prompt=none with no IdP session). Fall back to interactive signin
        // instead of a 500 the frontend cannot recover from.
        String errorCode = authenticationErrorResponse.getErrorObject().getCode();
        if (SILENT_AUTH_ERRORS.contains(errorCode)) {
          LOG.warn("Silent auth not possible (error={}), redirecting to signin", errorCode);
          resp.sendRedirect(deploymentUrl(SIGNIN_PATH));
          return null;
        }
        throw SignInFailure.PROVIDER_REFUSED.because(
            "Identity provider refused the sign-in: "
                + authenticationErrorResponse.getErrorObject(),
            null);
      }

      String redirectUri = requireRedirectUriOrDefault(pendingSession.getRedirectUri());
      if (mcpVerifier != null && !isMcpRedirectUri(redirectUri)) {
        throw new IllegalArgumentException("Pending sign-in is not for MCP");
      }
      LOG.debug("Authentication response successful");
      AuthenticationSuccessResponse successResponse = (AuthenticationSuccessResponse) response;

      validateResponseIssuer(client.getConfiguration(), successResponse);

      // Optional state validation
      validateStateIfRequired(pendingSession, resp, successResponse);

      OidcCredentials credentials = buildCredentials(successResponse);
      requireAuthorizationCode(pendingSession, credentials);
      redeemAuthorizationCode(pendingSession, credentials, computedCallbackUrl);

      if (nullOrEmpty(credentials.getIdToken())) {
        throw SignInFailure.TOKEN_EXCHANGE_FAILED.because(
            "ID token not returned by OIDC provider", null);
      }
      // Verify MCP identity before these claims can provision a user or activate a session.
      final JWTClaimsSet idTokenClaims =
          mcpVerifier == null
              ? credentials.toIdToken().getJWTClaimsSet()
              : mcpVerifier.verify(credentials.getIdToken());
      Date expirationTime = idTokenClaims.getExpirationTime();
      if (expirationTime != null
          && expirationTime.before(Calendar.getInstance(TimeZone.getTimeZone("UTC")).getTime())) {
        LOG.warn(
            "OIDC provider returned an expired ID token for session {}. Proceeding with claim extraction.",
            pendingSession.getId());
      }

      validateNonceIfRequired(pendingSession, idTokenClaims);
      validateAcrIfRequired(client.getConfiguration(), idTokenClaims);

      Map<String, Object> claims = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
      claims.putAll(idTokenClaims.getClaims());

      User user = provisionedUser(claims);
      syncRolesFromProvider(user, claims);

      Entity.getUserRepository().updateUserLastLoginTime(user, System.currentTimeMillis());
      if (Entity.getAuditLogRepository() != null) {
        Entity.getAuditLogRepository()
            .writeAuthEvent(AuditLogRepository.AUTH_EVENT_LOGIN, user.getName(), user.getId());
      }

      org.openmetadata.schema.auth.RefreshToken refreshToken =
          TokenUtil.getRefreshToken(user.getId(), UUID.randomUUID());
      Entity.getTokenRepository().insertToken(refreshToken);
      Optional<UserSession> maybeActiveSession =
          sessionService.activatePendingSession(
              req,
              resp,
              pendingSession,
              user,
              refreshToken.getToken().toString(),
              providerTokensAtLogin(credentials, expiresAtOrNow(expirationTime)));
      if (maybeActiveSession.isEmpty()) {
        Entity.getTokenRepository().deleteToken(refreshToken.getToken().toString());
        throw new TechnicalException("Failed to activate OIDC session");
      }

      // The browser presents the provider's own ID token: its claims are the ones the principal
      // configuration names, and its expiry is the provider's.
      sendRedirectWithToken(resp, redirectUri, user, credentials.getIdToken());
      if (isMcpRedirectUri(redirectUri)) {
        req.setAttribute(OIDC_CREDENTIAL_PROFILE, credentials);
        completedClaims = idTokenClaims;
      }
    } catch (SignInFailedException failure) {
      endFailedSignIn(req, resp, pendingSession, failure);
    } catch (IllegalArgumentException e) {
      try {
        org.openmetadata.service.security.SecurityUtil.writeErrorResponse(
            resp, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
      } catch (IOException ioException) {
        LOG.error("Failed to write invalid redirect response", ioException);
      }
    } catch (Exception e) {
      getErrorMessage(resp, e);
    }
    return completedClaims;
  }

  /**
   * A browser sign-in that fails for a reason the person can act on ends on the sign-in page, which
   * tells them why from a fixed code; a raw error page is a dead end they cannot recover from. An MCP
   * client's sign-in keeps the error status its callback reads
   * (ADR:2026-11-12-a-failed-sso-sign-in-returns-to-the-sign-in-page).
   */
  private void endFailedSignIn(
      HttpServletRequest req,
      HttpServletResponse resp,
      UserSession pendingSession,
      SignInFailedException failure) {
    boolean isMcpSignIn =
        pendingSession != null && isMcpRedirectUri(pendingSession.getRedirectUri());
    if (isMcpSignIn) {
      // The status stays as it was; the reason lets the MCP callback tell the person why.
      req.setAttribute(SIGN_IN_FAILURE_ATTRIBUTE, failure.failure());
      getErrorMessage(resp, failure);
    } else {
      returnToSignInPage(resp, failure);
    }
  }

  private void returnToSignInPage(HttpServletResponse resp, SignInFailedException failure) {
    logFailedSignIn(failure);
    try {
      resp.sendRedirect(signInPageExplaining(failure.failure()));
    } catch (IOException e) {
      LOG.error("[Auth Callback] Could not send the browser back to the sign-in page", e);
    }
  }

  String signInPageExplaining(SignInFailure failure) {
    return deploymentUrl(SIGNIN_PATH) + "?" + SignInFailure.QUERY_PARAMETER + "=" + failure.code();
  }

  private static void logFailedSignIn(SignInFailedException failure) {
    String code = failure.failure().code();
    if (failure.failure() == SignInFailure.TOKEN_EXCHANGE_FAILED) {
      // Usually the client configuration (a wrong secret) or an outage: an administrator's to fix.
      LOG.error(
          "[Auth Callback] Sign-in failed ({}): {}",
          code,
          failure.getMessage(),
          failure.getCause());
    } else {
      LOG.warn("[Auth Callback] Sign-in failed ({}): {}", code, failure.getMessage());
    }
  }

  /**
   * Redeems the callback's code at the provider's token endpoint. Each way that fails (a wrong
   * client secret, an error answer, a response that is not one, a timeout) is the provider's or its
   * configuration's, so the person signing in is told only that much and the log keeps the detail.
   */
  private void redeemAuthorizationCode(
      UserSession session, OidcCredentials credentials, String callbackUrl)
      throws URISyntaxException {
    try {
      validateAndSendTokenRequest(session, credentials, callbackUrl);
    } catch (IOException | com.nimbusds.oauth2.sdk.ParseException | TechnicalException e) {
      throw SignInFailure.TOKEN_EXCHANGE_FAILED.because(
          "Token request failed: " + e.getMessage(), e);
    }
  }

  /**
   * The account the provider vouched for. A refusal here applies this deployment's rules about who
   * may sign in (self-signup, allowed domains, verified addresses), which the person is told.
   */
  private User provisionedUser(Map<String, Object> claims) {
    try {
      OidcIdentityResolver.ResolvedOidcIdentity identity = resolveOidcIdentity(claims);
      return identity.emailFirstFlow()
          ? getOrCreateEmailFirstOidcUser(identity, claims)
          : getOrCreateOidcUser(identity, claims);
    } catch (AuthenticationException
        | org.openmetadata.service.security.AuthenticationException refused) {
      throw SignInFailure.ACCOUNT_NOT_ALLOWED.because(refused.getMessage(), refused);
    }
  }

  // Logout
  public void handleLogout(
      HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) {
    try {
      LOG.debug("Performing application logout");
      UserSession session = sessionService.getSession(httpServletRequest).orElse(null);
      if (session != null) {
        if (session.getUsername() != null) {
          SubjectCache.invalidateUser(session.getUsername());
        }
        String refreshToken = sessionService.decryptOmRefreshToken(session);
        if (refreshToken != null) {
          Entity.getTokenRepository().deleteToken(refreshToken);
        }
        if (session.getUserId() != null
            && session.getUsername() != null
            && Entity.getAuditLogRepository() != null) {
          try {
            Entity.getAuditLogRepository()
                .writeAuthEvent(
                    AuditLogRepository.AUTH_EVENT_LOGOUT,
                    session.getUsername(),
                    UUID.fromString(session.getUserId()));
          } catch (Exception e) {
            LOG.debug("Could not write logout audit event for user {}", session.getUsername(), e);
          }
        }
      }
      sessionService.revokeSession(httpServletRequest, httpServletResponse);
      httpServletResponse.sendRedirect(deploymentUrl(LOGOUT_PATH));
    } catch (Exception ex) {
      LOG.error("[Auth Logout] Error while performing logout", ex);
    }
  }

  // Refresh
  public void handleRefresh(
      HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) {
    UserSession leasedSession = null;
    try {
      leasedSession =
          sessionService.acquireRefreshLease(httpServletRequest, httpServletResponse).orElse(null);
      if (leasedSession == null) {
        httpServletResponse.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        writeJsonResponse(
            httpServletResponse,
            JsonUtils.pojoToJson(
                Map.of("error", sessionService.describeMissingSession(httpServletRequest))));
        return;
      }
      refreshLeasedSession(httpServletRequest, httpServletResponse, leasedSession);
    } catch (SessionRefreshInProgressException e) {
      writeRefreshContentionResponse(httpServletResponse, e);
    } catch (ServiceUnavailableException e) {
      // No verdict from the provider (outage, client misconfiguration): keep the session so a
      // later refresh can still renew it.
      sessionService.releaseRefreshLease(leasedSession);
      LOG.warn("[Auth Refresh] {}", e.getMessage());
      SecurityUtil.writeFailureResponse(httpServletResponse, e);
    } catch (AuthenticationException e) {
      // The session can never be refreshed again, so revoke it: the browser answers a 401 here by
      // re-authenticating at the identity provider, where a 500 would just sign the user out.
      LOG.info("[Auth Refresh] Ending session that cannot be refreshed: {}", e.getMessage());
      sessionService.revokeSession(httpServletRequest, httpServletResponse);
      SecurityUtil.writeFailureResponse(httpServletResponse, e);
    } catch (Exception e) {
      sessionService.releaseRefreshLease(leasedSession);
      LOG.error("[Auth Refresh] Failed to refresh session", e);
      SecurityUtil.writeFailureResponse(httpServletResponse, e);
    }
  }

  private void refreshLeasedSession(
      HttpServletRequest request, HttpServletResponse response, UserSession session)
      throws IOException {
    User user = getSessionUser(session);
    String currentRefreshToken = sessionService.decryptOmRefreshToken(session);
    if (user == null || nullOrEmpty(currentRefreshToken)) {
      throw new AuthenticationException("No refresh token in session");
    }
    requireUnexpiredRefreshToken(currentRefreshToken);
    // Ask the identity provider before rotating, so a rejected or failed check leaves the
    // session's stored refresh token untouched.
    RenewedIdToken renewed = renewProviderIdToken(session, currentRefreshToken);
    RefreshRotation rotation =
        new RefreshRotation(
            currentRefreshToken,
            rotateRefreshToken(user.getId(), currentRefreshToken),
            renewed.providerTokens());
    completeRefresh(session, rotation);
    writeRefreshedTokenResponse(response, renewed);
  }

  /**
   * The provider refresh token the session keeps: each refresh redeems it for the provider's next
   * ID token. A provider that issued none leaves nothing to renew, so the session lasts as long as
   * its first ID token, after which the browser signs in again at the provider.
   */
  SessionService.ProviderTokenUpdate providerTokensAtLogin(
      OidcCredentials credentials, long idTokenExpiresAt) {
    var providerRefreshToken = credentials.toRefreshToken();
    return providerRefreshToken == null
        ? SessionService.ProviderTokenUpdate.NONE
        : new SessionService.ProviderTokenUpdate.Replaced(
            providerRefreshToken.getValue(), idTokenExpiresAt);
  }

  /**
   * Redeems the session's provider refresh token for the provider's next ID token, which the
   * browser presents until it expires: the provider decides how long that is. A grant it rejects
   * (sign-out where its refresh tokens are bound to its session, a disabled user, a revoked token)
   * ends this session too. A successful grant never extends the session: refresh tokens can outlive
   * the provider's browser session, so only a new sign-in, which the browser attempts silently once
   * the session ends, starts a new session lifetime.
   */
  private RenewedIdToken renewProviderIdToken(UserSession session, String omRefreshToken) {
    String providerRefreshToken = sessionService.decryptProviderRefreshToken(session);
    if (nullOrEmpty(providerRefreshToken)) {
      throw endedSession(omRefreshToken, "Identity provider issued no refresh token");
    }
    OidcProviderTokenRefresher.Outcome outcome =
        providerTokenRefresher.refresh(providerRefreshToken);
    if (outcome.isRejected()) {
      throw endedSession(omRefreshToken, "Identity provider session ended");
    }
    if (!outcome.isRenewed()) {
      throw new ServiceUnavailableException(
          "Identity provider gave no verdict on the session; try again shortly");
    }
    return renewedIdToken(outcome, omRefreshToken);
  }

  /** A provider that does not rotate its refresh token on use leaves the session's one valid. */
  private RenewedIdToken renewedIdToken(
      OidcProviderTokenRefresher.Outcome outcome, String omRefreshToken) {
    long expiresAt = idTokenExpiresAt(outcome.idToken());
    if (!outlivesBrowserRenewal(expiresAt)) {
      throw endedSession(omRefreshToken, "Identity provider returned no usable ID token");
    }
    SessionService.ProviderTokenUpdate providerTokens =
        outcome.rotatedRefreshToken() == null
            ? new SessionService.ProviderTokenUpdate.Rescheduled(expiresAt)
            : new SessionService.ProviderTokenUpdate.Replaced(
                outcome.rotatedRefreshToken(), expiresAt);
    return new RenewedIdToken(outcome.idToken(), expiresAt, providerTokens);
  }

  /** Whether a token expiring then lasts past the browser's renewal margin. */
  static boolean outlivesBrowserRenewal(long expiresAt) {
    return expiresAt > System.currentTimeMillis() + BROWSER_RENEWAL_MARGIN_MILLIS;
  }

  /** Expiry of a provider ID token in epoch millis; 0 when there is none or it cannot be read. */
  static long idTokenExpiresAt(String idToken) {
    try {
      Date expirationTime =
          nullOrEmpty(idToken)
              ? null
              : JWTParser.parse(idToken).getJWTClaimsSet().getExpirationTime();
      return expirationTime == null ? 0 : expirationTime.getTime();
    } catch (java.text.ParseException e) {
      LOG.warn("[Auth Refresh] Unreadable ID token from the identity provider: {}", e.getMessage());
      return 0;
    }
  }

  private static long expiresAtOrNow(Date expirationTime) {
    return expirationTime == null ? System.currentTimeMillis() : expirationTime.getTime();
  }

  private AuthenticationException endedSession(String omRefreshToken, String reason) {
    deleteRefreshTokenIfPresent(omRefreshToken);
    return new AuthenticationException(reason);
  }

  private static void writeRefreshedTokenResponse(
      HttpServletResponse response, RenewedIdToken renewed) throws IOException {
    JwtResponse jwtResponse = new JwtResponse();
    jwtResponse.setTokenType("Bearer");
    jwtResponse.setAccessToken(renewed.idToken());
    jwtResponse.setExpiryDuration(renewed.expiresAt());
    response.setStatus(HttpServletResponse.SC_OK);
    writeJsonResponse(response, JsonUtils.pojoToJson(jwtResponse));
  }

  private static void writeRefreshContentionResponse(
      HttpServletResponse response, SessionRefreshInProgressException e) {
    try {
      response.setHeader("Retry-After", Integer.toString(e.getRetryAfterSeconds()));
      SecurityUtil.writeErrorResponse(
          response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, e.getMessage());
    } catch (IOException ioException) {
      LOG.error("[Auth Refresh] Failed to write refresh contention response", ioException);
    }
  }

  static String buildLoginAuthenticationRequestUrl(
      OidcConfiguration configuration, final Map<String, String> params) {
    // Build authentication request query string
    String queryString;
    try {
      queryString =
          AuthenticationRequest.parse(
                  params.entrySet().stream()
                      .collect(
                          Collectors.toMap(
                              Map.Entry::getKey, e -> Collections.singletonList(e.getValue()))))
              .toQueryString();
    } catch (Exception e) {
      throw new TechnicalException(e);
    }
    return resolveProviderMetadata(configuration).getAuthorizationEndpointURI().toString()
        + '?'
        + queryString;
  }

  static Map<String, String> buildLoginParams(OidcConfiguration configuration) {
    Map<String, String> authParams = new HashMap<>();
    authParams.put(OidcConfiguration.SCOPE, configuration.getScope());
    authParams.put(OidcConfiguration.RESPONSE_TYPE, configuration.getResponseType());
    authParams.put(OidcConfiguration.RESPONSE_MODE, "query");
    authParams.putAll(configuration.getCustomParams());
    authParams.put(OidcConfiguration.CLIENT_ID, configuration.getClientId());

    return new HashMap<>(authParams);
  }

  /**
   * A callback carries an authorization code for every configured response type: the client asks to
   * be redirected back in query mode, where providers return one.
   * ADR:2026-10-30-confidential-oidc-callback-takes-only-the-code
   */
  private void requireAuthorizationCode(UserSession session, OidcCredentials credentials) {
    if (credentials.getCode() == null) {
      LOG.warn(
          "Rejecting OIDC callback without an authorization code for session {}",
          SessionService.truncateId(session.getId()));
      throw new IllegalArgumentException(AUTHORIZATION_CODE_REQUIRED);
    }
  }

  private void validateAndSendTokenRequest(
      UserSession session, OidcCredentials oidcCredentials, String computedCallbackUrl)
      throws URISyntaxException, IOException, com.nimbusds.oauth2.sdk.ParseException {
    LOG.debug(
        "Initiating Token Request - Session: {}, redirect_uri: {}",
        session.getId(),
        computedCallbackUrl);
    CodeVerifier verifier =
        nullOrEmpty(session.getPkceVerifier()) ? null : new CodeVerifier(session.getPkceVerifier());
    TokenRequest request =
        createTokenRequest(
            client.getConfiguration(),
            clientAuthentication,
            new AuthorizationCodeGrant(
                oidcCredentials.toAuthorizationCode(), new URI(computedCallbackUrl), verifier));
    executeAuthorizationCodeTokenRequest(session, request, oidcCredentials);
  }

  private void validateStateIfRequired(
      UserSession session,
      HttpServletResponse resp,
      AuthenticationSuccessResponse successResponse) {
    if (client.getConfiguration().isWithState()) {
      String requestState = session.getState();
      if (CommonHelper.isBlank(requestState)) {
        throw new TechnicalException("Missing state parameter in session");
      }

      State responseState = successResponse.getState();
      if (responseState == null) {
        throw new TechnicalException("Missing state parameter");
      }

      LOG.debug("Request state: {}/response state: {}", requestState, responseState);
      if (!MessageDigest.isEqual(
          requestState.getBytes(StandardCharsets.UTF_8),
          responseState.getValue().getBytes(StandardCharsets.UTF_8))) {
        throw new TechnicalException(
            "State parameter is different from the one sent in authentication request.");
      }
    }
  }

  // pac4j 6 replaces provider-metadata accessors with a lazy IOidcOpMetadataResolver. OM does not
  // call client.init(), so ensure the resolver exists before loading its cached discovery document.
  static void validateResponseIssuer(
      OidcConfiguration configuration, AuthenticationSuccessResponse successResponse) {
    OIDCProviderMetadata metadata = resolveProviderMetadata(configuration);
    if (metadata.supportsAuthorizationResponseIssuerParam()
        && !metadata.getIssuer().equals(successResponse.getIssuer())) {
      throw new TechnicalException("Issuer mismatch, possible mix-up attack.");
    }
  }

  static OIDCProviderMetadata resolveProviderMetadata(OidcConfiguration configuration) {
    configuration.ensuresMetadataResolverInitialized();
    return configuration.getOpMetadataResolver().load();
  }

  /**
   * Keeps only the authorization code from the callback redirect; the ID token is the one the token
   * endpoint returns for that code. ADR:2026-10-30-confidential-oidc-callback-takes-only-the-code
   */
  static OidcCredentials buildCredentials(AuthenticationSuccessResponse successResponse) {
    OidcCredentials credentials = new OidcCredentials();
    AuthorizationCode code = successResponse.getAuthorizationCode();
    if (code != null) {
      // pac4j 6 stores the code as a String; toAuthorizationCode() reconstructs the nimbus type.
      credentials.setCode(code.getValue());
    }
    return credentials;
  }

  private void validateNonceIfRequired(UserSession session, JWTClaimsSet claimsSet)
      throws BadJOSEException {
    validateNonceIfRequired(client.getConfiguration(), session.getNonce(), claimsSet);
  }

  static void validateNonceIfRequired(
      OidcConfiguration configuration, String expectedNonce, JWTClaimsSet claimsSet)
      throws BadJOSEException {
    if (configuration.isUseNonce()) {
      if (CommonHelper.isNotBlank(expectedNonce)) {
        String tokenNonce;
        try {
          tokenNonce = claimsSet.getStringClaim("nonce");
        } catch (java.text.ParseException e) {
          throw new BadJWTException("Invalid JWT nonce (nonce) claim: " + e.getMessage());
        }

        if (tokenNonce == null) {
          throw BadJWTExceptions.MISSING_NONCE_CLAIM_EXCEPTION;
        }

        if (!MessageDigest.isEqual(
            expectedNonce.getBytes(StandardCharsets.UTF_8),
            tokenNonce.getBytes(StandardCharsets.UTF_8))) {
          throw new BadJWTException("Unexpected JWT nonce (nonce) claim");
        }
      } else {
        throw new TechnicalException("Missing nonce parameter from session.");
      }
    }
  }

  static Set<String> configuredAcrValues(OidcConfiguration configuration) {
    Map<String, String> customParams =
        configuration == null ? null : configuration.getCustomParams();
    String rawAcrValues = customParams == null ? null : customParams.get(ACR_VALUES_PARAM);
    return nullOrEmpty(rawAcrValues) || rawAcrValues.isBlank()
        ? Set.of()
        : Arrays.stream(rawAcrValues.trim().split("\\s+"))
            .filter(value -> !value.isBlank())
            .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * A configured {@code acr_values} is a requirement, not a hint: the browser can edit it on the
   * authorize redirect, so the ID token's {@code acr} must be exactly one of the configured values.
   * Refresh and bearer verification do not call this, because a provider may leave {@code acr} out
   * of a refreshed ID token (ADR:2026-11-28-a-configured-acr-values-is-a-sign-in-requirement).
   */
  static void validateAcrIfRequired(OidcConfiguration configuration, JWTClaimsSet claimsSet)
      throws BadJOSEException {
    Set<String> expectedAcrValues = configuredAcrValues(configuration);
    if (!expectedAcrValues.isEmpty()) {
      String tokenAcr = extractAcrClaim(claimsSet);
      if (nullOrEmpty(tokenAcr) || tokenAcr.isBlank()) {
        throw new BadJWTException(MISSING_ACR_CLAIM);
      }
      if (!expectedAcrValues.contains(tokenAcr)) {
        throw new BadJWTException(UNEXPECTED_ACR_CLAIM);
      }
    }
  }

  private static String extractAcrClaim(JWTClaimsSet claimsSet) throws BadJWTException {
    try {
      return claimsSet.getStringClaim(ACR_CLAIM);
    } catch (java.text.ParseException e) {
      throw new BadJWTException("Invalid JWT acr claim: " + e.getMessage());
    }
  }

  protected Map<String, List<String>> retrieveCallbackParameters(HttpServletRequest request) {
    Map<String, String[]> requestParameters = request.getParameterMap();
    Map<String, List<String>> map = new HashMap<>();
    for (var entry : requestParameters.entrySet()) {
      map.put(entry.getKey(), Arrays.asList(entry.getValue()));
    }
    return map;
  }

  static ClientAuthentication getClientAuthentication(OidcConfiguration configuration) {
    ClientID clientID = new ClientID(configuration.getClientId());
    ClientAuthentication clientAuthenticationMechanism = null;
    if (configuration.getSecret() != null) {
      // check authentication methods
      List<ClientAuthenticationMethod> metadataMethods =
          resolveProviderMetadata(configuration).getTokenEndpointAuthMethods();

      ClientAuthenticationMethod preferredMethod = getPreferredAuthenticationMethod(configuration);

      final ClientAuthenticationMethod chosenMethod;
      if (isNotEmpty(metadataMethods)) {
        if (preferredMethod != null) {
          if (metadataMethods.contains(preferredMethod)) {
            chosenMethod = preferredMethod;
          } else {
            throw new TechnicalException(
                "Preferred authentication method ("
                    + preferredMethod
                    + ") not supported "
                    + "by provider according to provider metadata ("
                    + metadataMethods
                    + ").");
          }
        } else {
          chosenMethod = firstSupportedMethod(metadataMethods);
        }
      } else {
        chosenMethod =
            preferredMethod != null ? preferredMethod : ClientAuthenticationMethod.getDefault();
        LOG.info(
            "Provider metadata does not provide Token endpoint authentication methods. Using: {}",
            chosenMethod);
      }

      if (ClientAuthenticationMethod.CLIENT_SECRET_POST.equals(chosenMethod)) {
        Secret clientSecret = new Secret(configuration.getSecret());
        clientAuthenticationMechanism = new ClientSecretPost(clientID, clientSecret);
      } else if (ClientAuthenticationMethod.CLIENT_SECRET_BASIC.equals(chosenMethod)) {
        Secret clientSecret = new Secret(configuration.getSecret());
        clientAuthenticationMechanism = new ClientSecretBasic(clientID, clientSecret);
      } else if (ClientAuthenticationMethod.PRIVATE_KEY_JWT.equals(chosenMethod)) {
        IPrivateKeyJwtClientAuthnMethodConfig privateKeyJwtConfig =
            configuration.getPrivateKeyJWTClientAuthnMethodConfig();
        assertNotNull("privateKeyJwtConfig", privateKeyJwtConfig);
        JWSAlgorithm jwsAlgo = privateKeyJwtConfig.getJwsAlgorithm();
        assertNotNull("privateKeyJwtConfig.getJwsAlgorithm()", jwsAlgo);
        PrivateKey privateKey = privateKeyJwtConfig.getPrivateKey();
        assertNotNull("privateKeyJwtConfig.getPrivateKey()", privateKey);
        String keyID = privateKeyJwtConfig.getKeyID();
        try {
          clientAuthenticationMechanism =
              new PrivateKeyJWT(
                  clientID,
                  resolveProviderMetadata(configuration).getTokenEndpointURI(),
                  jwsAlgo,
                  privateKey,
                  keyID,
                  null);
        } catch (final JOSEException e) {
          throw new TechnicalException(
              "Cannot instantiate private key JWT client authentication method", e);
        }
      }
    }

    return clientAuthenticationMechanism;
  }

  /**
   * Why this server cannot authenticate with the client authentication method {@code clientConfig}
   * names, if it cannot. It never signs a client assertion, so client_secret_jwt and private_key_jwt
   * would build a client that cannot redeem any code.
   */
  public static Optional<String> unusableClientAuthentication(OidcClientConfig clientConfig) {
    OidcClientConfig.ClientAuthenticationMethod method =
        clientConfig == null ? null : clientConfig.getClientAuthenticationMethod();
    boolean isUsable = method == null || USABLE_CLIENT_AUTHENTICATION.contains(method);
    return isUsable
        ? Optional.empty()
        : Optional.of(
            String.format(
                "Client authentication method '%s' is not supported; use %s or %s",
                method.value(),
                OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_BASIC.value(),
                OidcClientConfig.ClientAuthenticationMethod.CLIENT_SECRET_POST.value()));
  }

  private static ClientAuthenticationMethod getPreferredAuthenticationMethod(
      OidcConfiguration config) {
    ClientAuthenticationMethod configurationMethod = config.getClientAuthenticationMethod();
    if (configurationMethod == null) {
      return null;
    }

    if (!SUPPORTED_METHODS.contains(configurationMethod)) {
      throw new TechnicalException(
          "Configured authentication method (" + configurationMethod + ") is not supported.");
    }

    return configurationMethod;
  }

  private static ClientAuthenticationMethod firstSupportedMethod(
      final List<ClientAuthenticationMethod> metadataMethods) {
    Optional<ClientAuthenticationMethod> firstSupported =
        metadataMethods.stream().filter(SUPPORTED_METHODS::contains).findFirst();
    if (firstSupported.isPresent()) {
      return firstSupported.get();
    } else {
      throw new TechnicalException(
          "None of the Token endpoint provider metadata authentication methods are supported: "
              + metadataMethods);
    }
  }

  @SneakyThrows
  public static void getErrorMessage(HttpServletResponse resp, Exception e) {
    LOG.error("[Auth Callback Servlet] Failed in Auth Login : {}", e.getMessage(), e);
    org.openmetadata.service.security.SecurityUtil.writeErrorResponse(
        resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getMessage());
  }

  private void sendRedirectWithToken(
      HttpServletResponse response, String redirectUri, User user, String accessToken)
      throws IOException {
    String validatedRedirectUri = requireRedirectUriOrDefault(redirectUri);
    SecurityUtil.sendRedirectWithToken(
        response, validatedRedirectUri, accessToken, user.getEmail(), user.getName());
  }

  /** Public so the MCP callback resolves the same identity as the web login it wraps. */
  public OidcIdentityResolver.ResolvedOidcIdentity resolveOidcIdentity(Map<String, Object> claims) {
    return new OidcIdentityResolver(
            authenticationConfiguration,
            authorizerConfiguration,
            claimsMapping,
            claimsOrder,
            principalDomain)
        .resolve(claims);
  }

  private User getOrCreateEmailFirstOidcUser(
      OidcIdentityResolver.ResolvedOidcIdentity identity, Map<String, Object> claims) {
    List<String> teamsFromClaim = findTeamsFromClaims(teamClaimMapping, claims);
    return EmailFirstUserProvisioner.forProvider(
            "OIDC",
            authorizerConfiguration,
            Entity.getUserRepository(),
            user -> applyTeamsAndPicture(user, teamsFromClaim, identity.picture()),
            user -> applyTeamsAndPicture(user, teamsFromClaim, identity.picture()))
        .getOrCreate(
            identity.email(),
            identity.displayName(),
            SecurityUtil.getClaimOrObject(claims.get(JWTTokenGenerator.SUBJECT_CLAIM)),
            Boolean.TRUE.equals(authenticationConfiguration.getEnableSelfSignup()));
  }

  private static boolean applyTeamsAndPicture(User user, List<String> teams, URI picture) {
    boolean teamsAssigned = UserUtil.assignTeamsFromClaim(user, teams);
    boolean pictureChanged = UserProfileClaims.syncPicture(user, picture);
    return teamsAssigned || pictureChanged;
  }

  private static boolean applyDisplayNameAndPicture(
      User user, OidcIdentityResolver.ResolvedOidcIdentity identity) {
    boolean displayNameFilled = UserProfileClaims.fillDisplayName(user, identity.displayName());
    boolean pictureChanged = UserProfileClaims.syncPicture(user, identity.picture());
    return displayNameFilled || pictureChanged;
  }

  private boolean isUserAdmin(String email, String username) {
    return UserUtil.isConfiguredAdmin(authorizerConfiguration, email, username);
  }

  private User getOrCreateOidcUser(
      OidcIdentityResolver.ResolvedOidcIdentity identity, Map<String, Object> claims) {
    String userName = identity.userName();
    String email = identity.email();
    // Extract teams from claims if configured (supports array claims like groups)
    List<String> teamsFromClaim = findTeamsFromClaims(teamClaimMapping, claims);

    try {
      User user = Entity.getUserRepository().getUserByNameForAuthUpdate(userName);

      boolean shouldBeAdmin = isUserAdmin(email, userName);
      boolean needsUpdate = false;

      LOG.debug(
          "OIDC login - Username: {}, Email: {}, Should be admin: {}, Current admin status: {}",
          userName,
          email,
          shouldBeAdmin,
          user.getIsAdmin());

      if (shouldBeAdmin && !Boolean.TRUE.equals(user.getIsAdmin())) {
        LOG.debug("Updating user {} to admin based on adminPrincipals", userName);
        user.setIsAdmin(true);
        needsUpdate = true;
      }

      // Assign teams from claims if provided (this only adds, doesn't remove existing teams)
      boolean teamsAssigned = UserUtil.assignTeamsFromClaim(user, teamsFromClaim);
      boolean profileChanged = applyDisplayNameAndPicture(user, identity);
      needsUpdate = needsUpdate || teamsAssigned || profileChanged;

      if (needsUpdate) {
        UserUtil.addOrUpdateUser(user);
      }

      return user;
    } catch (EntityNotFoundException e) {
      LOG.debug("User not found, will create new user: {}", userName);
    }

    if (authenticationConfiguration.getEnableSelfSignup()) {
      boolean isAdmin = isUserAdmin(email, userName);
      LOG.debug("Creating new OIDC user - Username: {}, isAdmin: {}", userName, isAdmin);

      String domain = email.split("@")[1];

      // Validate email domain against allowed registration domains
      if (!isEmailRegistrationDomainAllowed(
          email, authorizerConfiguration.getAllowedEmailRegistrationDomains())) {
        LOG.warn(
            "SECURITY: Blocked OAuth signup for disallowed domain: {} (user: {})", domain, email);
        throw new AuthenticationException("Email domain not allowed for self-signup: " + domain);
      }

      User newUser =
          UserUtil.getUser(
                  userName, new CreateUser().withName(userName).withEmail(email).withIsBot(false))
              .withIsAdmin(isAdmin)
              .withIsEmailVerified(true);
      applyDisplayNameAndPicture(newUser, identity);

      // Assign default role if configured
      String defaultRoleName = authorizerConfiguration.getDefaultOAuthRole();
      if (defaultRoleName != null && !defaultRoleName.isEmpty()) {
        try {
          Role defaultRole =
              Entity.getEntityByName(Entity.ROLE, defaultRoleName, "", Include.NON_DELETED);
          newUser.setRoles(List.of(defaultRole.getEntityReference()));
          LOG.debug("Assigned default OAuth role '{}' to new user: {}", defaultRoleName, userName);
        } catch (EntityNotFoundException ex) {
          LOG.error(
              "Default OAuth role '{}' not found. User will be created without roles.",
              defaultRoleName);
        }
      }

      // Assign teams from claims if provided
      UserUtil.assignTeamsFromClaim(newUser, teamsFromClaim);

      return UserUtil.createOrAdoptConcurrentlyCreatedUser(
          () -> UserUtil.addOrUpdateUser(newUser),
          () -> Entity.getUserRepository().getUserByNameForAuthUpdate(userName),
          email);
    }
    throw new AuthenticationException("User not found and self-signup is disabled");
  }

  /**
   * Applies the identity provider's roles claim to the user at sign-in, so the roles are current
   * before the browser's first request. The sync on {@code /users/loggedInUser} reads the same
   * claim from the provider's ID token the browser then presents.
   */
  private void syncRolesFromProvider(User user, Map<String, Object> claims) {
    if (!Boolean.TRUE.equals(authorizerConfiguration.getUseRolesFromProvider())) {
      return;
    }
    // An id_token with no roles claim revokes them all: Entra ID leaves the claim out once a
    // user's last app role is removed, rather than sending an empty one.
    UserUtil.reSyncUserRolesFromToken(
        null,
        user,
        new HashSet<>(getClaimAsList(claims.get(ROLES_CLAIM))),
        authorizerConfiguration);
  }

  private void executeAuthorizationCodeTokenRequest(
      UserSession session, TokenRequest request, OidcCredentials credentials)
      throws IOException, com.nimbusds.oauth2.sdk.ParseException {
    HTTPResponse httpResponse = executeTokenHttpRequest(client.getConfiguration(), request);
    OIDCTokenResponse tokenSuccessResponse = parseTokenResponseFromHttpResponse(httpResponse);
    populateCredentialsFromTokenResponse(tokenSuccessResponse, credentials);
  }

  public static boolean isJWT(String token) {
    return token.split("\\.").length == 3;
  }

  // Delegate to SecurityUtil which has the stronger validation (rejects unrecognized keys)
  public static void validatePrincipalClaimsMapping(Map<String, String> mapping) {
    SecurityUtil.validatePrincipalClaimsMapping(mapping);
  }

  static HTTPResponse executeTokenHttpRequest(OidcConfiguration configuration, TokenRequest request)
      throws IOException {
    HTTPRequest tokenHttpRequest = request.toHTTPRequest();
    configuration.configureHttpRequest(tokenHttpRequest);

    HTTPResponse httpResponse = tokenHttpRequest.send();
    LOG.debug("Token response: status={}", httpResponse.getStatusCode());

    return httpResponse;
  }

  static TokenRequest createTokenRequest(
      OidcConfiguration configuration,
      ClientAuthentication clientAuthentication,
      final AuthorizationGrant grant) {
    if (clientAuthentication != null) {
      return new TokenRequest(
          resolveProviderMetadata(configuration).getTokenEndpointURI(),
          clientAuthentication,
          grant);
    } else {
      return new TokenRequest(
          resolveProviderMetadata(configuration).getTokenEndpointURI(),
          new ClientID(configuration.getClientId()),
          grant);
    }
  }

  static PendingLoginContext addStateAndNonceParameters(
      OidcConfiguration configuration, Map<String, String> params) {
    String state = null;
    String nonce = null;
    String pkceVerifier = null;

    if (configuration.isWithState()) {
      state = new State(CommonHelper.randomString(32)).getValue();
      params.put(OidcConfiguration.STATE, state);
    }

    if (configuration.isUseNonce()) {
      nonce = new Nonce().getValue();
      params.put(OidcConfiguration.NONCE, nonce);
    }

    CodeChallengeMethod pkceMethod = configuration.findPkceMethod();
    if (pkceMethod == null && !configuration.isDisablePkce()) {
      pkceMethod = CodeChallengeMethod.S256;
    }
    if (pkceMethod != null) {
      CodeVerifier verifier = new CodeVerifier(CommonHelper.randomString(43));
      pkceVerifier = verifier.getValue();
      params.put(
          OidcConfiguration.CODE_CHALLENGE, CodeChallenge.compute(pkceMethod, verifier).getValue());
      params.put(OidcConfiguration.CODE_CHALLENGE_METHOD, pkceMethod.getValue());
    }

    return new PendingLoginContext(state, nonce, pkceVerifier);
  }

  static void populateCredentialsFromTokenResponse(
      OIDCTokenResponse tokenSuccessResponse, OidcCredentials credentials) {
    OIDCTokens oidcTokens = tokenSuccessResponse.getOIDCTokens();
    // pac4j 6 exposes Map-based setters plus set*Object() overloads that retain the nimbus types;
    // the id token is stored as a serialized String and re-parsed via toIdToken().
    credentials.setAccessTokenObject(oidcTokens.getAccessToken());
    if (oidcTokens.getRefreshToken() != null) {
      credentials.setRefreshTokenObject(oidcTokens.getRefreshToken());
    }
    if (oidcTokens.getIDToken() != null) {
      credentials.setIdToken(oidcTokens.getIDToken().serialize());
    }
  }

  static OIDCTokenResponse parseTokenResponseFromHttpResponse(HTTPResponse httpResponse)
      throws com.nimbusds.oauth2.sdk.ParseException {
    TokenResponse response = OIDCTokenResponseParser.parse(httpResponse);
    if (response instanceof TokenErrorResponse tokenErrorResponse) {
      ErrorObject errorObject = tokenErrorResponse.getErrorObject();
      throw new TechnicalException(
          "Bad token response, error="
              + errorObject.getCode()
              + ","
              + " description="
              + errorObject.getDescription());
    }
    LOG.debug("Token response successful");
    return (OIDCTokenResponse) response;
  }

  /**
   * Redirect targets a login round-trip may land on.
   *
   * <p>The browser asks to land on {@code <its own origin>/auth/callback}. Besides the {@code
   * serverUrl} entries, that landing page is trusted on the host of the configured OIDC callback
   * URL: it has to be right for login to work at all, since the identity provider rejects any other
   * {@code redirect_uri}, while {@code serverUrl} is routinely left at its localhost default (issue
   * #26311). Nothing is read from the request, so no header can add a trusted target.
   */
  private Set<String> trustedRedirectUris() {
    Set<String> trusted =
        trustedRedirects(
            authenticationConfiguration.getCallbackUrl(),
            serverUrl + AUTH_CALLBACK_PATH,
            serverUrl + MCP_CALLBACK_PATH,
            landingPageOnCallbackHost());
    trusted.addAll(listOrEmpty(authenticationConfiguration.getAdditionalTrustedRedirectUris()));
    return trusted;
  }

  private String landingPageOnCallbackHost() {
    String callbackOrigin = SecurityUtil.originOf(client.getCallbackUrl());
    return callbackOrigin == null ? null : callbackOrigin + AUTH_CALLBACK_PATH;
  }

  private String requireRedirectUri(String redirectUri) {
    Set<String> trusted = trustedRedirectUris();
    try {
      return SecurityUtil.validateRedirectUri(redirectUri, trusted);
    } catch (IllegalArgumentException e) {
      // Without the candidate set on the wire-facing 400 this is undiagnosable from the outside.
      LOG.warn(
          "Rejected login redirect URI [{}] - trusted targets are {}: {}",
          redirectUri,
          trusted,
          e.getMessage());
      throw e;
    }
  }

  private String requireRedirectUriOrDefault(String redirectUri) {
    String targetRedirectUri =
        nullOrEmpty(redirectUri) ? serverUrl + AUTH_CALLBACK_PATH : redirectUri;
    return requireRedirectUri(targetRedirectUri);
  }

  /**
   * {@code path} under the deployment's base URL, taken from the configured OIDC callback URL minus
   * its trailing {@code /callback} for the same reason the landing page is trusted on its host: it
   * has to be right for login to work, while {@code serverUrl} may be stale (#26311). A base path
   * survives, as it would in {@code serverUrl}; a callback URL that is not the callback servlet's
   * keeps {@code serverUrl}.
   */
  private String deploymentUrl(String path) {
    String callbackBaseUrl = publicMcpClient ? serverUrl : baseUrlOf(client.getCallbackUrl());
    return (callbackBaseUrl == null ? serverUrl : callbackBaseUrl) + path;
  }

  private static String baseUrlOf(String callbackUrl) {
    String origin = SecurityUtil.originOf(callbackUrl);
    String path = origin == null ? null : URI.create(callbackUrl.trim()).getPath();
    boolean isCallbackServletUrl = path != null && path.endsWith(CALLBACK_SERVLET_PATH);
    return isCallbackServletUrl
        ? origin + path.substring(0, path.length() - CALLBACK_SERVLET_PATH.length())
        : null;
  }

  private User getSessionUser(UserSession session) {
    try {
      if (!nullOrEmpty(session.getUserId())) {
        return Entity.getUserRepository()
            .get(
                null,
                UUID.fromString(session.getUserId()),
                Entity.getUserRepository().getFieldsWithUserAuth("id,name,email,roles,isAdmin"));
      }
      if (!nullOrEmpty(session.getUsername())) {
        return Entity.getEntityByName(
            Entity.USER, session.getUsername(), "id,name,email,roles,isAdmin", Include.NON_DELETED);
      }
    } catch (Exception e) {
      LOG.debug(
          "Failed to load session user for session {}",
          SessionService.truncateId(session.getId()),
          e);
    }
    return null;
  }

  private static void requireUnexpiredRefreshToken(String refreshToken) {
    org.openmetadata.schema.auth.RefreshToken storedRefreshToken;
    try {
      storedRefreshToken =
          (org.openmetadata.schema.auth.RefreshToken)
              Entity.getTokenRepository().findByToken(refreshToken);
    } catch (EntityNotFoundException e) {
      throw new AuthenticationException("Refresh token not found. Please login again.", e);
    }
    if (storedRefreshToken.getExpiryDate().compareTo(Instant.now().toEpochMilli()) < 0) {
      throw new AuthenticationException("Expired token. Please login again.");
    }
  }

  private static String rotateRefreshToken(UUID userId, String currentRefreshToken) {
    Entity.getTokenRepository().deleteToken(currentRefreshToken);
    org.openmetadata.schema.auth.RefreshToken newRefreshToken =
        TokenUtil.getRefreshToken(userId, UUID.randomUUID());
    Entity.getTokenRepository().insertToken(newRefreshToken);
    return newRefreshToken.getToken().toString();
  }

  /**
   * Stores the rotation on the leased session.
   *
   * @throws AuthenticationException when the session was revoked or expired while this refresh held
   *     its lease; {@link #handleRefresh} then revokes it and answers 401
   */
  private UserSession completeRefresh(UserSession session, RefreshRotation rotation) {
    Optional<UserSession> completedSession =
        sessionService.completeRefresh(
            session, rotation.updatedRefreshToken(), rotation.providerTokens());
    if (completedSession.isEmpty() || completedSession.get().getStatus() != SessionStatus.ACTIVE) {
      deleteOrphanedRefreshToken(rotation.previousRefreshToken(), rotation.updatedRefreshToken());
      throw new AuthenticationException(SESSION_REVOKED_DURING_REFRESH);
    }
    cleanupUnusedRefreshToken(
        rotation.previousRefreshToken(), rotation.updatedRefreshToken(), completedSession.get());
    return completedSession.get();
  }

  private void cleanupUnusedRefreshToken(
      String previousRefreshToken, String updatedRefreshToken, UserSession completedSession) {
    if (updatedRefreshToken == null || updatedRefreshToken.equals(previousRefreshToken)) {
      return;
    }
    String persistedRefreshToken = sessionService.decryptOmRefreshToken(completedSession);
    if (!updatedRefreshToken.equals(persistedRefreshToken)) {
      deleteRefreshTokenIfPresent(updatedRefreshToken);
    }
  }

  private void deleteOrphanedRefreshToken(String previousRefreshToken, String updatedRefreshToken) {
    if (updatedRefreshToken != null && !updatedRefreshToken.equals(previousRefreshToken)) {
      deleteRefreshTokenIfPresent(updatedRefreshToken);
    }
  }

  private void deleteRefreshTokenIfPresent(String refreshToken) {
    if (refreshToken != null) {
      Entity.getTokenRepository().deleteToken(refreshToken);
    }
  }

  record PendingLoginContext(String state, String nonce, String pkceVerifier) {}

  private record RenewedIdToken(
      String idToken, long expiresAt, SessionService.ProviderTokenUpdate providerTokens) {}

  private record RefreshRotation(
      String previousRefreshToken,
      String updatedRefreshToken,
      SessionService.ProviderTokenUpdate providerTokens) {}

  public static void validateConfig(
      AuthenticationConfiguration authConfig, AuthorizerConfiguration authzConfig) {
    try {
      CommonHelper.assertNotNull("OidcConfiguration", authConfig.getOidcConfiguration());
      CommonHelper.assertNotBlank(
          "CallbackUrl", authConfig.getOidcConfiguration().getCallbackUrl());
      CommonHelper.assertNotBlank("ServerUrl", authConfig.getOidcConfiguration().getServerUrl());
      validatePrincipalClaimsMapping(
          SecurityUtil.buildPrincipalClaimsMapping(authConfig.getJwtPrincipalClaimsMapping()));
      Optional<String> unusableMethod =
          unusableClientAuthentication(authConfig.getOidcConfiguration());
      if (unusableMethod.isPresent()) {
        throw new IllegalArgumentException(unusableMethod.get());
      }

      OidcClient validationClient = buildOidcClient(authConfig.getOidcConfiguration());
      validationClient.setCallbackUrl(authConfig.getOidcConfiguration().getCallbackUrl());

      if (validationClient == null) {
        throw new IllegalArgumentException("Failed to initialize OIDC client");
      }

      OIDCProviderMetadata providerMetadata =
          resolveProviderMetadata(validationClient.getConfiguration());
      if (providerMetadata == null) {
        throw new IllegalArgumentException("Failed to retrieve provider metadata from server URL");
      }

      if (providerMetadata.getAuthorizationEndpointURI() == null) {
        throw new IllegalArgumentException("Authorization endpoint not found in provider metadata");
      }

      if (providerMetadata.getTokenEndpointURI() == null) {
        throw new IllegalArgumentException("Token endpoint not found in provider metadata");
      }
      // What the login handler builds from the same configuration, so a method the provider does
      // not offer is refused here instead of leaving the server unable to sign anyone in.
      getClientAuthentication(validationClient.getConfiguration());

    } catch (Exception e) {
      throw new IllegalArgumentException(
          "OIDC configuration validation failed: " + e.getMessage(), e);
    }
  }
}
