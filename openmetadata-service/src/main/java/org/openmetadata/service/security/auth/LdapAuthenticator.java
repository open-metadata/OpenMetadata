package org.openmetadata.service.security.auth;

import static jakarta.ws.rs.core.Response.Status.FORBIDDEN;
import static jakarta.ws.rs.core.Response.Status.INTERNAL_SERVER_ERROR;
import static jakarta.ws.rs.core.Response.Status.SERVICE_UNAVAILABLE;
import static jakarta.ws.rs.core.Response.Status.UNAUTHORIZED;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.auth.TokenType.REFRESH_TOKEN;
import static org.openmetadata.service.exception.CatalogExceptionMessage.INVALID_EMAIL_PASSWORD;
import static org.openmetadata.service.exception.CatalogExceptionMessage.INVALID_USER_OR_PASSWORD;
import static org.openmetadata.service.exception.CatalogExceptionMessage.LDAP_MISSING_ATTR;
import static org.openmetadata.service.exception.CatalogExceptionMessage.MAX_FAILED_LOGIN_ATTEMPT;
import static org.openmetadata.service.exception.CatalogExceptionMessage.MULTIPLE_EMAIL_ENTRIES;
import static org.openmetadata.service.util.UserUtil.getRoleListFromUser;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.GetEntryLDAPConnectionPoolHealthCheck;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPConnectionPoolHealthCheck;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchRequest;
import com.unboundid.ldap.sdk.SearchResult;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;
import com.unboundid.util.ssl.SSLUtil;
import freemarker.template.TemplateException;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.TokenInterface;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.LdapConfiguration;
import org.openmetadata.schema.auth.LoginRequest;
import org.openmetadata.schema.auth.RefreshToken;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.auth.TokenRefreshRequest;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.auth.JwtResponse;
import org.openmetadata.service.exception.CustomExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TokenRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.EmailFirstUserProvisioner;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.util.LdapUtil;
import org.openmetadata.service.util.TokenUtil;
import org.openmetadata.service.util.UserUtil;
import org.openmetadata.service.util.email.EmailUtil;
import org.springframework.beans.BeanUtils;
import org.springframework.util.CollectionUtils;

@Slf4j
public class LdapAuthenticator implements AuthenticatorHandler {
  static final String AD_RECURSIVE_GROUP_MATCHING_RULE = "1.2.840.113556.1.4.1941";
  static final String LDAP_ERR_MSG = "[LDAP] Issue in creating a LookUp Connection ";
  private static final String ROOT_DSE = "";
  // Below the idle timeout of common load balancers and firewalls, so the background probe also
  // keeps them from silently dropping pooled connections that sit idle between logins.
  private static final long POOL_HEALTH_CHECK_INTERVAL_MILLIS = 60_000L;
  private static final long POOL_HEALTH_CHECK_TIMEOUT_MILLIS = 5_000L;
  private static final int DIRECTORY_TIMEOUT_MILLIS = 5_000;
  private static final int MAX_RETRIES = 3;
  private static final int BASE_DELAY_MS = 500;
  private static final String DEFAULT_EMAIL_ATTRIBUTE = "mail";
  private static final String DEFAULT_DISPLAY_NAME_ATTRIBUTE = "displayName";
  private RoleRepository roleRepository;
  private UserRepository userRepository;
  private TokenRepository tokenRepository;
  private LdapConfiguration ldapConfiguration;
  private LDAPConnectionPool ldapLookupConnectionPool;
  private boolean isSelfSignUpEnabled;

  @Override
  public void init(OpenMetadataApplicationConfig config) {
    if (SecurityConfigurationManager.getCurrentAuthConfig().getProvider().equals(AuthProvider.LDAP)
        && SecurityConfigurationManager.getCurrentAuthConfig().getLdapConfiguration() != null) {
      ldapLookupConnectionPool =
          createLookupConnectionPool(
              SecurityConfigurationManager.getCurrentAuthConfig().getLdapConfiguration());
    } else {
      throw new IllegalStateException("Invalid or Missing Ldap Configuration.");
    }
    this.userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    this.roleRepository = (RoleRepository) Entity.getEntityRepository(Entity.ROLE);
    this.tokenRepository = Entity.getTokenRepository();
    this.ldapConfiguration =
        SecurityConfigurationManager.getCurrentAuthConfig().getLdapConfiguration();
    this.isSelfSignUpEnabled =
        SecurityConfigurationManager.getCurrentAuthConfig().getEnableSelfSignup();
  }

  static LDAPConnectionPool createLookupConnectionPool(LdapConfiguration ldapConfiguration) {
    warnWhenAnyCertificateIsTrusted(ldapConfiguration);
    try {
      LDAPConnectionPool connectionPool =
          new LDAPConnectionPool(
              openLookupConnection(ldapConfiguration), ldapConfiguration.getMaxPoolSize());
      connectionPool.setHealthCheck(rootDseHealthCheck());
      connectionPool.setHealthCheckIntervalMillis(POOL_HEALTH_CHECK_INTERVAL_MILLIS);
      connectionPool.setRetryFailedOperationsDueToInvalidConnections(true);
      return connectionPool;
    } catch (LDAPException | GeneralSecurityException e) {
      LOG.error("[LDAP] Issue in creating a LookUp Connection", e);
      throw new IllegalStateException(LDAP_ERR_MSG, e);
    }
  }

  private static void warnWhenAnyCertificateIsTrusted(LdapConfiguration ldapConfiguration) {
    boolean trustsAnyCertificate =
        Boolean.TRUE.equals(ldapConfiguration.getSslEnabled())
            && ldapConfiguration.getTruststoreConfigType()
                == LdapConfiguration.TruststoreConfigType.TRUST_ALL;
    if (trustsAnyCertificate) {
      LOG.warn(
          "[LDAP] The TrustAll trust store accepts any directory certificate. Use it for"
              + " development only; choose JVMDefault or CustomTrustStore in production.");
    }
  }

  private static LDAPConnection openLookupConnection(LdapConfiguration ldapConfiguration)
      throws LDAPException, GeneralSecurityException {
    LDAPConnection connection = openConnection(ldapConfiguration, new LDAPConnectionOptions());
    try {
      connection.bind(
          ldapConfiguration.getDnAdminPrincipal(), ldapConfiguration.getDnAdminPassword());
    } catch (LDAPException e) {
      connection.close();
      throw e;
    }
    return connection;
  }

  /**
   * Reads the root DSE to prove a pooled connection still gets answers: before each checkout, on
   * every background pass, and after an error that may have broken it. A connection that stays
   * silent past the timeout is replaced instead of stalling the login that drew it.
   */
  private static LDAPConnectionPoolHealthCheck rootDseHealthCheck() {
    boolean invokeOnCreate = false;
    boolean invokeOnCheckout = true;
    boolean invokeOnRelease = false;
    boolean invokeForBackgroundChecks = true;
    boolean invokeOnException = true;
    return new GetEntryLDAPConnectionPoolHealthCheck(
        ROOT_DSE,
        POOL_HEALTH_CHECK_TIMEOUT_MILLIS,
        invokeOnCreate,
        invokeOnCheckout,
        invokeOnRelease,
        invokeForBackgroundChecks,
        invokeOnException);
  }

  @Override
  public void close() {
    if (ldapLookupConnectionPool != null) {
      ldapLookupConnectionPool.close();
    }
  }

  @Override
  public JwtResponse loginUser(LoginRequest loginRequest) throws IOException {
    String email = loginRequest.getEmail();
    checkIfLoginBlocked(email);
    User omUser = lookUserInProvider(email, loginRequest.getPassword());
    Entity.getUserRepository().updateUserLastLoginTime(omUser, System.currentTimeMillis());
    return getJwtResponse(omUser, SecurityUtil.getLoginConfiguration().getJwtTokenExpiryTime());
  }

  /**
   * Gets an existing user by email or creates a new one following the email-first flow.
   * This method follows the same pattern as OIDC and SAML handlers.
   */
  private User getOrCreateLdapUser(String userDn, String email, String displayName)
      throws IOException {
    AuthorizerConfiguration authzConfig = SecurityConfigurationManager.getCurrentAuthzConfig();
    SecurityUtil.validateConfiguredEmailDomain(
        email,
        authzConfig.getAllowedEmailDomains() != null
            ? new ArrayList<>(authzConfig.getAllowedEmailDomains())
            : new ArrayList<>(),
        authzConfig.getPrincipalDomain(),
        authzConfig.getAllowedDomains(),
        authzConfig.getEnforcePrincipalDomain());

    return EmailFirstUserProvisioner.forProvider(
            "LDAP",
            authzConfig,
            userRepository,
            user -> syncLdapRoles(userDn, user),
            user -> assignLdapRoles(userDn, user))
        // LDAP has no subject claim to bind; the directory entry is located by email already.
        .getOrCreate(email, displayName, null, isSelfSignUpEnabled);
  }

  /** Assign directory roles to a user that is about to be created. */
  private void assignLdapRoles(String userDn, User user) {
    try {
      getRoleForLdap(userDn, user);
    } catch (JsonProcessingException ex) {
      LOG.error(
          "Failed to assign roles from LDAP for user {} due to {}",
          user.getName(),
          ex.getMessage());
    }
  }

  /** Returns whether the roles or the admin flag changed, so the provisioner saves either. */
  private boolean syncLdapRoles(String userDn, User user) {
    List<EntityReference> previousRoles = normalizeRoles(user.getRoles());
    boolean wasAdmin = Boolean.TRUE.equals(user.getIsAdmin());
    try {
      getRoleForLdap(userDn, user);
    } catch (JsonProcessingException ex) {
      LOG.error(
          "Failed to sync roles from LDAP for user {} due to {}", user.getName(), ex.getMessage());
    }
    return !Objects.equals(previousRoles, normalizeRoles(user.getRoles()))
        || wasAdmin != Boolean.TRUE.equals(user.getIsAdmin());
  }

  private List<EntityReference> normalizeRoles(List<EntityReference> roles) {
    return roles != null ? new ArrayList<>(roles) : new ArrayList<>();
  }

  @Override
  public void checkIfLoginBlocked(String email) {
    if (LoginAttemptCache.getInstance().isLoginBlocked(email)) {
      throw new AuthenticationException(MAX_FAILED_LOGIN_ATTEMPT);
    }
  }

  @Override
  public void recordFailedLoginAttempt(String email, String userName)
      throws TemplateException, IOException {
    LoginAttemptCache.getInstance().recordFailedLogin(email);
    int failedLoginAttempt = LoginAttemptCache.getInstance().getUserFailedLoginCount(email);
    if (failedLoginAttempt == SecurityUtil.getLoginConfiguration().getMaxLoginFailAttempts()) {
      EmailUtil.sendAccountStatus(
          userName,
          email,
          "Multiple Failed Login Attempts.",
          String.format(
              "Someone is tried accessing your account. Login is Blocked for %s seconds.",
              SecurityUtil.getLoginConfiguration().getAccessBlockTime()));
    }
  }

  @Override
  public void validatePassword(String userDn, String reqPassword, User dummy) {
    // Retry configuration for connection establishment
    final int maxRetries = 3;
    final int baseDelayMs = 500;

    for (int attempt = 1; attempt <= maxRetries; attempt++) {
      try {
        performLdapBind(userDn, reqPassword, dummy);
        return; // Success
      } catch (CustomExceptionMessage e) {
        handleRetryableException(e, attempt, "LDAP connection failed for authentication");
      }
    }

    throw new CustomExceptionMessage(
        SERVICE_UNAVAILABLE,
        "LDAP_CONNECTION_ERROR",
        "Unable to connect to authentication server after " + maxRetries + " attempts.");
  }

  private void performLdapBind(String userDn, String reqPassword, User dummy) {
    ResultCode resultCode = bind(userDn, reqPassword);
    if (ResultCode.SUCCESS.equals(resultCode)) {
      LoginAttemptCache.getInstance().recordSuccessfulLogin(dummy.getEmail());
      return;
    }
    if (ResultCode.INVALID_CREDENTIALS.equals(resultCode)) {
      recordFailedLogin(dummy);
      throw new CustomExceptionMessage(
          UNAUTHORIZED, INVALID_USER_OR_PASSWORD, INVALID_EMAIL_PASSWORD);
    }
    LOG.error("LDAP bind failed with unexpected result: {}", resultCode.getName());
    throw new CustomExceptionMessage(
        INTERNAL_SERVER_ERROR, "LDAP_AUTH_ERROR", "Authentication failed: " + resultCode.getName());
  }

  /**
   * The bind's result code. UnboundID reports a rejected bind by throwing rather than by returning a
   * result, so a wrong password arrives as an exception carrying {@code INVALID_CREDENTIALS}.
   */
  ResultCode bind(String userDn, String reqPassword) {
    LDAPConnection userConnection = null;
    try {
      userConnection = openConnection(ldapConfiguration, new LDAPConnectionOptions());
      return userConnection.bind(userDn, reqPassword).getResultCode();
    } catch (LDAPException ex) {
      if (ResultCode.INVALID_CREDENTIALS.equals(ex.getResultCode())) {
        return ResultCode.INVALID_CREDENTIALS;
      }
      throw ldapFailure(ex);
    } catch (Exception ex) {
      throw ldapFailure(ex);
    } finally {
      if (userConnection != null) {
        userConnection.close();
      }
    }
  }

  private void recordFailedLogin(User dummy) {
    try {
      recordFailedLoginAttempt(dummy.getEmail(), dummy.getName());
    } catch (TemplateException | IOException e) {
      LOG.warn("Could not send the failed-login notice for {}", dummy.getName(), e);
    }
  }

  @Override
  public User lookUserInProvider(String email, String pwd) throws IOException {
    LdapUserInfo ldapUserInfo = getLdapUserInfo(email);

    if (ldapUserInfo != null && !nullOrEmpty(ldapUserInfo.userDn)) {
      User dummy = getUserForLdap(ldapUserInfo.email);
      validatePassword(ldapUserInfo.userDn, pwd, dummy);

      String normalizedEmail = ldapUserInfo.email.toLowerCase(Locale.ROOT);
      return getOrCreateLdapUser(ldapUserInfo.userDn, normalizedEmail, ldapUserInfo.displayName);
    }

    throw new CustomExceptionMessage(
        UNAUTHORIZED, INVALID_USER_OR_PASSWORD, INVALID_EMAIL_PASSWORD);
  }

  private record LdapUserInfo(String userDn, String email, String displayName) {}

  private LdapUserInfo getLdapUserInfo(String email) {
    final int maxRetries = 3;

    for (int attempt = 1; attempt <= maxRetries; attempt++) {
      try {
        return performLdapUserSearch(email);
      } catch (CustomExceptionMessage e) {
        handleRetryableException(e, attempt, "LDAP connection failed for user lookup");
      }
    }
    throw new CustomExceptionMessage(
        SERVICE_UNAVAILABLE,
        "LDAP_CONNECTION_ERROR",
        "Unable to connect to authentication server after " + maxRetries + " attempts.");
  }

  private LdapUserInfo performLdapUserSearch(String email) {
    AuthenticationConfiguration authConfig = SecurityConfigurationManager.getCurrentAuthConfig();
    String emailAttribute = emailAttributeFor(authConfig, ldapConfiguration);
    String displayNameAttribute = displayNameAttributeFor(authConfig);

    try {
      Filter emailFilter = Filter.createEqualityFilter(emailAttribute, email);
      SearchRequest searchRequest =
          new SearchRequest(
              ldapConfiguration.getUserBaseDN(),
              SearchScope.SUB,
              emailFilter,
              emailAttribute,
              displayNameAttribute);
      SearchResult result = ldapLookupConnectionPool.search(searchRequest);

      if (result.getSearchEntries().size() == 1) {
        SearchResultEntry entry = result.getSearchEntries().get(0);
        String userDN = entry.getDN();
        Attribute emailAttr = entry.getAttribute(emailAttribute);

        if (CommonUtil.nullOrEmpty(userDN) || emailAttr == null) {
          throw new CustomExceptionMessage(FORBIDDEN, INVALID_USER_OR_PASSWORD, LDAP_MISSING_ATTR);
        }

        String ldapEmail = emailAttr.getValue();
        if (!SecurityUtil.sameIdentifier(email, ldapEmail)) {
          throw new CustomExceptionMessage(FORBIDDEN, INVALID_USER_OR_PASSWORD, LDAP_MISSING_ATTR);
        }

        // Keep displayName null when LDAP does not provide one: the provisioner only syncs
        // IdP-supplied display names and must not revert user-customized ones to a fallback.
        String displayName = null;
        Attribute displayNameAttr = entry.getAttribute(displayNameAttribute);
        if (displayNameAttr != null && !nullOrEmpty(displayNameAttr.getValue())) {
          displayName = displayNameAttr.getValue();
        }

        LOG.debug(
            "LDAP user info extracted - DN: {}, email: {}, displayName: {}",
            userDN,
            ldapEmail,
            displayName);

        return new LdapUserInfo(userDN, ldapEmail, displayName);
      } else if (result.getSearchEntries().size() > 1) {
        throw new CustomExceptionMessage(
            INTERNAL_SERVER_ERROR, MULTIPLE_EMAIL_ENTRIES, MULTIPLE_EMAIL_ENTRIES);
      } else {
        // An unknown user must get the same answer as a wrong password, lockout included, or the
        // response tells a caller which accounts exist. No notice is sent: there is no user.
        LoginAttemptCache.getInstance().recordFailedUnknownLogin(email);
        throw new CustomExceptionMessage(
            UNAUTHORIZED, INVALID_USER_OR_PASSWORD, INVALID_EMAIL_PASSWORD);
      }
    } catch (LDAPException ex) {
      ResultCode resultCode = ex.getResultCode();
      String errorMessage = ex.getMessage();

      if (resultCode == ResultCode.CONNECT_ERROR
          || resultCode == ResultCode.SERVER_DOWN
          || resultCode == ResultCode.UNAVAILABLE
          || resultCode == ResultCode.TIMEOUT
          || errorMessage.contains("Connection refused")
          || errorMessage.contains("Connection reset")
          || errorMessage.contains("No route to host")) {
        LOG.error("LDAP connection error for user lookup: {}", errorMessage);
        throw new CustomExceptionMessage(
            SERVICE_UNAVAILABLE,
            "LDAP_CONNECTION_ERROR",
            "Unable to connect to authentication server. Please try again later.");
      }
      LOG.error("LDAP error during user lookup: {}", errorMessage);
      throw new CustomExceptionMessage(
          INTERNAL_SERVER_ERROR, "LDAP_ERROR", "Authentication server error: " + errorMessage);
    }
  }

  private User getUserForLdap(String email) {
    // Placeholder for failed-login accounting only; it is never stored, so resolving a
    // collision-free name would be a pointless query on the authentication path.
    String userName = email.split("@")[0];
    return UserUtil.getUser(
            userName, new CreateUser().withName(userName).withEmail(email).withIsBot(false))
        .withIsEmailVerified(false)
        .withAuthenticationMechanism(null);
  }

  /**
   * Sets the user's roles and admin flag from the directory groups the user is in now, a user in no
   * group included. The caller saves the user. A configured admin principal stays admin.
   */
  private void getRoleForLdap(String userDn, User user) throws JsonProcessingException {
    // Get user's groups from LDAP server using the DN of the user
    try {
      Filter groupFilter =
          Filter.createEqualityFilter(
              ldapConfiguration.getGroupAttributeName(),
              ldapConfiguration.getGroupAttributeValue());
      Filter groupMemberAttr = buildGroupMemberFilter(ldapConfiguration, userDn);
      Filter groupAndMemberFilter = Filter.createANDFilter(groupFilter, groupMemberAttr);
      SearchRequest searchRequest =
          new SearchRequest(
              ldapConfiguration.getGroupBaseDN(),
              SearchScope.SUB,
              groupAndMemberFilter,
              ldapConfiguration.getAllAttributeName());
      SearchResult searchResult = ldapLookupConnectionPool.search(searchRequest);

      Map<String, List<String>> roleMapping =
          CollectionUtils.isEmpty(searchResult.getSearchEntries())
              ? Map.of()
              : JsonUtils.readValue(
                  ldapConfiguration.getAuthRolesMapping(), new TypeReference<>() {});
      List<EntityReference> roleReferenceList = new ArrayList<>();

      boolean adminFlag = isUserAdmin(user.getEmail(), user.getName());

      // match the user's ldap groups with the role mapping according to groupDN
      for (SearchResultEntry searchResultEntry : searchResult.getSearchEntries()) {
        String groupDN = searchResultEntry.getDN();
        if (roleMapping.containsKey(groupDN)
            && !CollectionUtils.isEmpty(roleMapping.get(groupDN))) {
          List<String> roles = roleMapping.get(groupDN);
          for (String roleName : roles) {
            if (ldapConfiguration.getRoleAdminName().equals(roleName)) {
              adminFlag = Boolean.TRUE;
            } else {
              // Check if the role exists in OM Database
              try {
                Role roleOm =
                    roleRepository.getByName(null, roleName, roleRepository.getFields("id,name"));
                EntityReference entityReference = new EntityReference();
                BeanUtils.copyProperties(roleOm, entityReference);
                entityReference.setType(Entity.ROLE);
                roleReferenceList.add(entityReference);
              } catch (EntityNotFoundException ex) {
                // Role does not exist
                LOG.error("Role {} does not exist in OM Database", roleName);
              }
            }
          }
        }
      }
      // Remove duplicate roles by role name
      roleReferenceList =
          new ArrayList<>(
              roleReferenceList.stream()
                  .collect(
                      Collectors.toMap(
                          EntityReference::getName,
                          Function.identity(),
                          (entityReference1, entityReference2) -> entityReference1,
                          LinkedHashMap::new))
                  .values());
      user.setRoles(this.getReassignRoles(user, roleReferenceList, adminFlag));
    } catch (Exception ex) {
      LOG.warn(
          "Failed to get user's groups from LDAP server using the DN of the user {} due to {}",
          user.getName(),
          ex.getMessage());
    }
  }

  /**
   * Opens a connection to the directory the configuration names, over LDAPS when it asks for SSL.
   * Shared with the Test Login dry-run so a candidate directory is reached exactly the way login
   * reaches the live one.
   */
  static LDAPConnection openConnection(
      LdapConfiguration ldapConfiguration, LDAPConnectionOptions connectionOptions)
      throws LDAPException, GeneralSecurityException {
    if (Boolean.TRUE.equals(ldapConfiguration.getSslEnabled())) {
      SSLUtil sslUtil =
          new SSLUtil(new LdapUtil().getLdapSSLConnection(ldapConfiguration, connectionOptions));
      return new LDAPConnection(
          sslUtil.createSSLSocketFactory(),
          connectionOptions,
          ldapConfiguration.getHost(),
          ldapConfiguration.getPort());
    }
    return new LDAPConnection(
        connectionOptions, ldapConfiguration.getHost(), ldapConfiguration.getPort());
  }

  /** For a connection opened on a request thread: an unreachable directory must fail in seconds. */
  static LDAPConnectionOptions boundedConnectionOptions() {
    LDAPConnectionOptions options = new LDAPConnectionOptions();
    options.setConnectTimeoutMillis(DIRECTORY_TIMEOUT_MILLIS);
    options.setResponseTimeoutMillis(DIRECTORY_TIMEOUT_MILLIS);
    return options;
  }

  /** The attribute login matches the entered email against: emailClaim, else mailAttributeName. */
  static String emailAttributeFor(
      AuthenticationConfiguration authConfig, LdapConfiguration ldapConfiguration) {
    String emailAttribute = authConfig.getEmailClaim();
    if (nullOrEmpty(emailAttribute)) {
      emailAttribute = ldapConfiguration.getMailAttributeName();
    }
    return nullOrEmpty(emailAttribute) ? DEFAULT_EMAIL_ATTRIBUTE : emailAttribute;
  }

  static String displayNameAttributeFor(AuthenticationConfiguration authConfig) {
    String displayNameAttribute = authConfig.getDisplayNameClaim();
    return nullOrEmpty(displayNameAttribute)
        ? DEFAULT_DISPLAY_NAME_ATTRIBUTE
        : displayNameAttribute;
  }

  static Filter buildGroupMemberFilter(LdapConfiguration ldapConfiguration, String userDn) {
    final Filter filter;
    if (Boolean.TRUE.equals(ldapConfiguration.getRecursiveGroupMembership())) {
      filter =
          Filter.createExtensibleMatchFilter(
              ldapConfiguration.getGroupMemberAttributeName(),
              AD_RECURSIVE_GROUP_MATCHING_RULE,
              false,
              userDn);
    } else {
      filter = Filter.createEqualityFilter(ldapConfiguration.getGroupMemberAttributeName(), userDn);
    }
    return filter;
  }

  private boolean isUserAdmin(String email, String username) {
    return UserUtil.isConfiguredAdmin(
        SecurityConfigurationManager.getCurrentAuthzConfig(), email, username);
  }

  private List<EntityReference> getReassignRoles(
      User user, List<EntityReference> mapRoleList, Boolean adminFlag) {
    Set<String> reassignRolesSet = ldapConfiguration.getAuthReassignRoles();
    // if setting indicates that all roles should be reassigned, just return the mapping roles
    if (!reassignRolesSet.contains(ldapConfiguration.getAllAttributeName())) {
      // if the ldap mapping roles shouldn't be reassigned, remove it
      if (!CollectionUtils.isEmpty(mapRoleList)) {
        for (int i = mapRoleList.size() - 1; i >= 0; i--) {
          EntityReference mappingRole = mapRoleList.get(i);
          if (!reassignRolesSet.contains(mappingRole.getName())) {
            mapRoleList.remove(i);
          }
        }
      }
      // if the old role shouldn't be reassigned, add it to the mapping list
      List<EntityReference> oldRoleList = user.getRoles();
      if (!CollectionUtils.isEmpty(oldRoleList)) {
        for (EntityReference oldRole : oldRoleList) {
          if (!reassignRolesSet.contains(oldRole.getName())) {
            mapRoleList.add(oldRole);
          }
        }
      }
      // check whether to reassign Admin or not
      if (reassignRolesSet.contains(ldapConfiguration.getRoleAdminName())) {
        user.setIsAdmin(adminFlag);
      }
    } else {
      user.setIsAdmin(adminFlag);
    }
    return mapRoleList;
  }

  @Override
  public RefreshToken createRefreshTokenForLogin(UUID currentUserId) {
    // just delete the existing token
    tokenRepository.deleteTokenByUserAndType(currentUserId, REFRESH_TOKEN.toString());
    RefreshToken newRefreshToken =
        TokenUtil.getRefreshTokenForLDAP(currentUserId, UUID.randomUUID());
    // save Refresh Token in Database
    tokenRepository.insertToken(newRefreshToken);

    return newRefreshToken;
  }

  @Override
  public JwtResponse getNewAccessToken(TokenRefreshRequest request) {
    if (CommonUtil.nullOrEmpty(request.getRefreshToken())) {
      throw new AuthenticationException("Refresh token is required. Please login again.");
    }
    TokenInterface tokenInterface = tokenRepository.findByToken(request.getRefreshToken());
    User storedUser =
        userRepository.get(
            null, tokenInterface.getUserId(), userRepository.getFieldsWithUserAuth("*"));
    if (storedUser.getIsBot() != null && storedUser.getIsBot()) {
      throw new IllegalArgumentException("User are only allowed to login");
    }
    RefreshToken refreshToken = validateAndReturnNewRefresh(storedUser.getId(), request);
    JWTAuthMechanism jwtAuthMechanism =
        JWTTokenGenerator.getInstance()
            .generateJWTToken(
                storedUser.getName(),
                getRoleListFromUser(storedUser),
                !nullOrEmpty(storedUser.getIsAdmin()) && storedUser.getIsAdmin(),
                storedUser.getEmail(),
                SecurityUtil.getLoginConfiguration().getJwtTokenExpiryTime(),
                false,
                ServiceTokenType.OM_USER);
    JwtResponse response = new JwtResponse();
    response.setTokenType("Bearer");
    response.setAccessToken(jwtAuthMechanism.getJWTToken());
    response.setRefreshToken(refreshToken.getToken().toString());
    response.setExpiryDuration(jwtAuthMechanism.getJWTTokenExpiresAt());

    return response;
  }

  public RefreshToken validateAndReturnNewRefresh(
      UUID currentUserId, TokenRefreshRequest tokenRefreshRequest) {
    String requestRefreshToken = tokenRefreshRequest.getRefreshToken();
    RefreshToken storedRefreshToken =
        (RefreshToken) tokenRepository.findByToken(requestRefreshToken);
    if (storedRefreshToken.getExpiryDate().compareTo(Instant.now().toEpochMilli()) < 0) {
      throw new AuthenticationException("Refresh token expired. Please login again.");
    }

    // Used once, as in BasicAuthenticator: a token deleted while this request ran is not renewed.
    RefreshToken newRefreshToken =
        TokenUtil.getRefreshTokenForLDAP(currentUserId, UUID.randomUUID());
    if (!tokenRepository.replaceToken(requestRefreshToken, newRefreshToken)) {
      throw new AuthenticationException("Refresh token is no longer valid. Please login again.");
    }
    return newRefreshToken;
  }

  private void handleRetryableException(CustomExceptionMessage e, int attempt, String logMessage) {
    if (e.getMessage().contains("Unable to connect to authentication server")
        && attempt < MAX_RETRIES) {
      int delayMs = BASE_DELAY_MS * attempt;
      LOG.warn(
          "{} (attempt {}/{}). Retrying in {}ms...", logMessage, attempt, MAX_RETRIES, delayMs);
      try {
        Thread.sleep(delayMs);
      } catch (InterruptedException ie) {
        Thread.currentThread().interrupt();
        LOG.error("LDAP retry interrupted");
        throw e;
      }
    } else {
      throw e;
    }
  }

  private CustomExceptionMessage ldapFailure(Exception ex) {
    if (ex instanceof LDAPException ldapEx) {
      ResultCode resultCode = ldapEx.getResultCode();
      String errorMessage = ldapEx.getMessage();

      // Check if it's a connection/network error
      if (resultCode == ResultCode.CONNECT_ERROR
          || resultCode == ResultCode.SERVER_DOWN
          || resultCode == ResultCode.UNAVAILABLE
          || resultCode == ResultCode.TIMEOUT
          || errorMessage.contains("Connection refused")
          || errorMessage.contains("Connection reset")
          || errorMessage.contains("No route to host")) {
        LOG.error("LDAP connection error during authentication: {}", errorMessage);
        return new CustomExceptionMessage(
            SERVICE_UNAVAILABLE,
            "LDAP_CONNECTION_ERROR",
            "Unable to connect to authentication server. Please try again later.");
      }
      LOG.error("LDAP error during authentication: {}", errorMessage);
      return new CustomExceptionMessage(
          INTERNAL_SERVER_ERROR, "LDAP_ERROR", "Authentication server error: " + errorMessage);
    } else if (ex instanceof GeneralSecurityException) {
      LOG.error("SSL/TLS error during LDAP authentication", ex);
      return new CustomExceptionMessage(
          INTERNAL_SERVER_ERROR,
          "LDAP_SSL_ERROR",
          "SSL/TLS configuration error: " + ex.getMessage());
    } else {
      LOG.error("Unexpected error during LDAP authentication", ex);
      return new CustomExceptionMessage(
          INTERNAL_SERVER_ERROR,
          "LDAP_UNEXPECTED_ERROR",
          "Unexpected authentication error: " + ex.getMessage());
    }
  }
}
