/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.resources.teams;

import static jakarta.ws.rs.core.Response.Status.BAD_REQUEST;
import static jakarta.ws.rs.core.Response.Status.CONFLICT;
import static jakarta.ws.rs.core.Response.Status.FORBIDDEN;
import static jakarta.ws.rs.core.Response.Status.OK;
import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.api.teams.CreateUser.CreatePasswordType.ADMIN_CREATE;
import static org.openmetadata.schema.auth.ChangePasswordRequest.RequestType.SELF;
import static org.openmetadata.schema.entity.teams.AuthenticationMechanism.AuthType.BASIC;
import static org.openmetadata.schema.entity.teams.AuthenticationMechanism.AuthType.JWT;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.exception.CatalogExceptionMessage.EMAIL_SENDING_ISSUE;
import static org.openmetadata.service.jdbi3.RoleRepository.DEFAULT_BOT_ROLE;
import static org.openmetadata.service.jdbi3.RoleRepository.DOMAIN_ONLY_ACCESS_ROLE;
import static org.openmetadata.service.jdbi3.UserRepository.AUTH_MECHANISM_FIELD;
import static org.openmetadata.service.secrets.ExternalSecretsManager.NULL_SECRET_STRING;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;
import static org.openmetadata.service.security.SecurityUtil.isEmailRegistrationDomainAllowed;
import static org.openmetadata.service.security.SecurityUtil.sameIdentifier;
import static org.openmetadata.service.security.jwt.JWTTokenGenerator.getExpiryDate;
import static org.openmetadata.service.util.UserUtil.generateUsernameFromEmail;
import static org.openmetadata.service.util.UserUtil.getRoleListFromUser;
import static org.openmetadata.service.util.UserUtil.getRolesFromAuthorizationToken;
import static org.openmetadata.service.util.UserUtil.getUser;
import static org.openmetadata.service.util.UserUtil.reSyncUserRolesFromToken;
import static org.openmetadata.service.util.UserUtil.validateAndGetRolesRef;
import static org.openmetadata.service.util.UserUtil.validateEmailDomain;
import static org.openmetadata.service.util.email.EmailUtil.getSmtpSettings;

import at.favre.lib.crypto.bcrypt.BCrypt;
import freemarker.template.TemplateException;
import io.dropwizard.jersey.PATCH;
import io.dropwizard.jersey.errors.ErrorMessage;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nullable;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.TokenInterface;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.teams.UserPreferences;
import org.openmetadata.schema.api.teams.preferences.AppModePreference;
import org.openmetadata.schema.auth.ActiveSession;
import org.openmetadata.schema.auth.BasicAuthMechanism;
import org.openmetadata.schema.auth.ChangePasswordRequest;
import org.openmetadata.schema.auth.CreatePersonalToken;
import org.openmetadata.schema.auth.EmailRequest;
import org.openmetadata.schema.auth.GenerateTokenRequest;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.auth.LoginRequest;
import org.openmetadata.schema.auth.LogoutRequest;
import org.openmetadata.schema.auth.PasswordResetRequest;
import org.openmetadata.schema.auth.PersonalAccessToken;
import org.openmetadata.schema.auth.RegistrationRequest;
import org.openmetadata.schema.auth.RevokePersonalTokenRequest;
import org.openmetadata.schema.auth.RevokeTokenRequest;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.auth.TokenRefreshRequest;
import org.openmetadata.schema.auth.TokenType;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.alerting.channel.ProfileWebhookSecrets;
import org.openmetadata.service.auth.JwtResponse;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.CustomExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.jdbi3.TokenRepository;
import org.openmetadata.service.jdbi3.UserPreferencesRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.jdbi3.UserRepository.UserCsv;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.security.AuthServeletHandlerRegistry;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.CatalogPrincipal;
import org.openmetadata.service.security.IdentityEndpoint;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.auth.AuthenticatorHandler;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.credentials.Credentials;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.saml.JwtTokenCacheManager;
import org.openmetadata.service.security.session.SessionCookieUtil;
import org.openmetadata.service.security.session.SessionService;
import org.openmetadata.service.util.CSVExportResponse;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.JsonPatchUtils;
import org.openmetadata.service.util.PasswordUtil;
import org.openmetadata.service.util.RestUtil.PutResponse;
import org.openmetadata.service.util.TokenUtil;
import org.openmetadata.service.util.email.EmailUtil;
import org.openmetadata.service.util.email.TemplateConstants;

@Slf4j
@Path("/v1/users")
@Tag(
    name = "Users",
    description =
        "A `User` represents a user of OpenMetadata. A user can be part of 0 or more teams. A special type of user called Bot is used for automation. A user can be an owner of zero or more data assets. A user can also follow zero or more data assets.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(
    name = "users",
    order = 3,
    requiredForOps = true) // Initialize user resource before bot resource (at default order 9)
public class UserResource extends EntityResource<User, UserRepository> {
  public static final String COLLECTION_PATH = "/v1/users/";
  public static final String USER_PROTECTED_FIELDS = "authenticationMechanism";
  static final String USERS_EXPORT_NEEDS_EMAIL_ACCESS =
      "Exporting users requires access to their emails, which only admins and bots have";
  static final String BOT_TOKENS_ONLY =
      "This endpoint can only generate tokens for bot users. "
          + "Use PUT /users/security/token to create a personal access token.";
  private static final String WAIT_FOR_PROPAGATION_DESCRIPTION =
      "When every server runs the same `credentialVerification` settings, respond only once"
          + " every server rejects the revoked tokens. The wait adds the receiving server's"
          + " `credentialVerification.maxStaleness` (5 seconds by default) to the call, so while"
          + " a change to `maxStaleness` rolls out it covers only the servers whose"
          + " `maxStaleness` is no larger than the receiving server's."
          + " (Default = `false`)";
  private final JWTTokenGenerator jwtTokenGenerator;
  private final TokenRepository tokenRepository;
  private final RoleRepository roleRepository;
  private final UserPreferencesRepository preferencesRepository;
  private final AuthenticatorHandler authHandler;
  static final String FIELDS =
      "profile,roles,teams,follows,owns,domains,personas,defaultPersona,defaultDomain,personaPreferences,extension";

  @Override
  public User addHref(UriInfo uriInfo, User user) {
    super.addHref(uriInfo, user);
    Entity.withHref(uriInfo, user.getTeams());
    Entity.withHref(uriInfo, user.getRoles());
    Entity.withHref(uriInfo, user.getPersonas());
    Entity.withHref(uriInfo, user.getInheritedRoles());
    Entity.withHref(uriInfo, user.getOwns());
    Entity.withHref(uriInfo, user.getFollows());
    return user;
  }

  public UserResource(
      Authorizer authorizer, Limits limits, AuthenticatorHandler authenticatorHandler) {
    super(Entity.USER, authorizer, limits);
    jwtTokenGenerator = JWTTokenGenerator.getInstance();
    allowedFields.remove(USER_PROTECTED_FIELDS);
    tokenRepository = Entity.getTokenRepository();
    roleRepository = Entity.getRoleRepository();
    preferencesRepository = new UserPreferencesRepository();
    authHandler = authenticatorHandler;
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation("profile,roles,teams,follows,owns", MetadataOperation.VIEW_BASIC);
    return listOf(MetadataOperation.EDIT_TEAMS, MetadataOperation.IMPERSONATE);
  }

  /**
   * A stored user carries its password hash, or for a bot its token, and its profile webhooks carry
   * their secrets encrypted, which no snapshot shows.
   */
  @Override
  protected Optional<UnaryOperator<User>> snapshotRedaction(SecurityContext securityContext) {
    return Optional.of(withoutCredentials(securityContext, false));
  }

  /**
   * The user as a response may carry it: without the stored password hash or bot token, which the
   * write paths load to carry them over, with its profile webhook secrets masked, and with another
   * person's email masked like a read masks it.
   */
  private UnaryOperator<User> withoutCredentials(
      SecurityContext securityContext, boolean ownAccount) {
    return user -> {
      user.setAuthenticationMechanism(null);
      ProfileWebhookSecrets.mask(user);
      return ownAccount ? user : PIIMasker.maskUser(authorizer, securityContext, user);
    };
  }

  /**
   * A users CSV names the team it covers, not a user, so the check is on users as a whole. Checked
   * against a user who happens to share the team's name, it would let that user, who owns only
   * their own account, import into the team. An export also carries each member's email in the
   * clear, which reads of a user mask for anyone but an admin or a bot, so only they may export one:
   * masking the file instead would let a re-import write the mask over the emails.
   * ADR:2026-10-30-a-users-csv-export-needs-access-to-the-emails-it-carries
   */
  @Override
  protected void authorizeCsv(
      SecurityContext securityContext, String team, MetadataOperation operation) {
    authorizer.authorize(
        securityContext, new OperationContext(entityType, operation), getResourceContext());
    if (operation == MetadataOperation.VIEW_ALL
        && !authorizer.authorizePII(securityContext, null)) {
      throw new AuthorizationException(USERS_EXPORT_NEEDS_EMAIL_ACCESS);
    }
  }

  @Override
  public void initialize(OpenMetadataApplicationConfig config) throws IOException {
    super.initialize(config);
    this.repository.initializeUsers(config);
  }

  /**
   * Read per request from the configuration in effect: a change saved in the UI, or applied from
   * another server, then holds here too instead of only after a restart.
   */
  private static boolean usesRolesFromProvider() {
    AuthorizerConfiguration authorizer = SecurityConfigurationManager.getCurrentAuthzConfig();
    return authorizer != null && Boolean.TRUE.equals(authorizer.getUseRolesFromProvider());
  }

  private static boolean isSelfSignUpEnabled() {
    AuthenticationConfiguration authConfig = SecurityConfigurationManager.getCurrentAuthConfig();
    return authConfig != null && Boolean.TRUE.equals(authConfig.getEnableSelfSignup());
  }

  public static class UserList extends ResultList<User> {
    /* Required for serde */
  }

  public static class PersonalAccessTokenList extends ResultList<PersonalAccessToken> {
    /* Required for serde */
  }

  public static class ActiveSessionList extends ResultList<ActiveSession> {
    /* Required for serde */
  }

  @GET
  @Valid
  @Operation(
      operationId = "listUsers",
      summary = "List users",
      description =
          "Get a list of users. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = UserList.class)))
      })
  public ResultList<User> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Filter users by team",
              schema = @Schema(type = "string", example = "Legal"))
          @QueryParam("team")
          String teamParam,
      @Parameter(description = "Limit the number users returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description = "Returns list of users before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of users after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(
              description = "Returns list of admin users if set to true",
              schema = @Schema(type = "boolean"))
          @QueryParam("isAdmin")
          Boolean isAdmin,
      @Parameter(
              description = "Returns list of bot users if set to true",
              schema = @Schema(type = "boolean"))
          @QueryParam("isBot")
          Boolean isBot,
      @Parameter(
              description =
                  "When fields contains owns, only include owned entities of this entity type.",
              schema = @Schema(type = "string", example = "pipeline"))
          @QueryParam("ownsEntityType")
          String ownsEntityType,
      @Parameter(
              description =
                  "When fields contains owns, only include entities directly owned by the user.",
              schema = @Schema(type = "boolean"))
          @QueryParam("directOwnsOnly")
          Boolean directOwnsOnly,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    ListFilter filter = new ListFilter(include).addQueryParam("team", teamParam);
    if (teamParam != null) {
      // Non-Group teams (Department/Division/BusinessUnit) hold no direct members; list the members
      // inherited from their sub-group descendants (empty for Group/Organization teams).
      TeamRepository teamRepository = (TeamRepository) Entity.getEntityRepository(Entity.TEAM);
      List<String> subtreeTeamIds = teamRepository.getSubtreeTeamIds(teamParam);
      if (!subtreeTeamIds.isEmpty()) {
        filter.addQueryParam("teamIds", String.join(",", subtreeTeamIds));
      }
    }
    if (isAdmin != null) {
      filter.addQueryParam("isAdmin", String.valueOf(isAdmin));
    }
    if (isBot != null) {
      filter.addQueryParam("isBot", String.valueOf(isBot));
    }
    if (ownsEntityType != null) {
      filter.addQueryParam("ownsEntityType", ownsEntityType);
    }
    if (directOwnsOnly != null) {
      filter.addQueryParam("directOwnsOnly", String.valueOf(directOwnsOnly));
    }
    ResultList<User> users =
        listInternal(uriInfo, securityContext, fieldsParam, filter, limitParam, before, after);
    users.getData().forEach(user -> decryptOrNullify(securityContext, user));
    return users;
  }

  @GET
  @Path("/online")
  @Operation(
      operationId = "listOnlineUsers",
      summary = "List online users",
      description =
          "Get a list of users who have been active within the specified time window. Admin access only.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of online users",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = UserList.class))),
        @ApiResponse(responseCode = "403", description = "Forbidden - Admin access required")
      })
  public ResultList<User> listOnlineUsers(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Time window in minutes (default: 5). Use 0 for all time. Examples: 0 (all time), 1 (last minute), 5 (last 5 minutes), 60 (last hour), 1440 (last day)",
              schema = @Schema(type = "integer", example = "5"))
          @QueryParam("timeWindow")
          @DefaultValue("5")
          @Min(value = 0, message = "must be greater than or equal to 0")
          int timeWindow,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(description = "Limit the number users returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description = "Returns list of users before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of users after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after) {
    // Admin access check
    authorizer.authorizeAdmin(securityContext);

    // Calculate the timestamp threshold
    long currentTimeMillis = System.currentTimeMillis();
    long timeWindowMillis = timeWindow * 60 * 1000L; // Convert minutes to milliseconds
    long thresholdTimestamp = currentTimeMillis - timeWindowMillis;

    // Create filter for online users - uses both lastLoginTime and lastActivityTime
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("isBot", "false"); // Exclude bots from online users
    if (timeWindow > 0) {
      filter.addQueryParam("lastActivityTimeGreaterThan", String.valueOf(thresholdTimestamp));
    }

    ResultList<User> users =
        listInternal(uriInfo, securityContext, fieldsParam, filter, limitParam, before, after);
    users.getData().forEach(user -> decryptOrNullify(securityContext, user));
    return users;
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllUserVersion",
      summary = "List user versions",
      description = "Get a list of all the versions of a user identified by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of user versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/generateRandomPwd")
  @IdentityEndpoint
  @Operation(
      operationId = "generateRandomPwd",
      summary = "Generate a random password",
      description = "Generate a random password",
      responses = {@ApiResponse(responseCode = "200", description = "Random pwd")})
  public Response generateRandomPassword(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    return Response.status(OK).entity(PasswordUtil.generateRandomPassword()).build();
  }

  @GET
  @Valid
  @Path("/{id}")
  @Operation(
      operationId = "getUserByID",
      summary = "Get a user",
      description = "Get a user by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(responseCode = "404", description = "User for instance {id} is not found")
      })
  public User get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    User user = getInternal(uriInfo, securityContext, id, fieldsParam, include);
    decryptOrNullify(securityContext, user);
    return user;
  }

  @GET
  @Valid
  @Path("/name/{name}")
  @Operation(
      operationId = "getUserByFQN",
      summary = "Get a user by name",
      description = "Get a user by `name`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(responseCode = "404", description = "User for instance {name} is not found")
      })
  public User getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the user", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    User user = getByNameInternal(uriInfo, securityContext, name, fieldsParam, include);
    decryptOrNullify(securityContext, user);
    return user;
  }

  @GET
  @Valid
  @Path("/email/{email}")
  @Operation(
      operationId = "getUserByEmail",
      summary = "Get a user by email",
      description =
          "Get a user by `email`. Restricted to admins and bots since user emails are not indexed"
              + " in search.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(responseCode = "403", description = "Forbidden"),
        @ApiResponse(responseCode = "404", description = "User for email {email} is not found")
      })
  public User getByEmail(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Email of the user", schema = @Schema(type = "string"))
          @PathParam("email")
          String email,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    authorizer.authorizeAdminOrBot(securityContext);
    User user = repository.getByEmail(uriInfo, email, getFields(fieldsParam), include);
    decryptOrNullify(securityContext, user);
    return user;
  }

  @GET
  @Valid
  @Path("/loggedInUser")
  @Operation(
      operationId = "getCurrentLoggedInUser",
      summary = "Get current logged in user",
      description = "Get the user who is authenticated and is currently logged in.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(responseCode = "404", description = "User not found")
      })
  public User getCurrentLoggedInUser(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Context ContainerRequestContext containerRequestContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam) {
    CatalogSecurityContext catalogSecurityContext =
        (CatalogSecurityContext) containerRequestContext.getSecurityContext();
    Fields fields = getFields(fieldsParam);
    String currentEmail = ((CatalogPrincipal) catalogSecurityContext.getUserPrincipal()).getEmail();
    User user =
        repository.getLoggedInUserByNameAndEmail(
            uriInfo, catalogSecurityContext.getUserPrincipal().getName(), currentEmail, fields);

    // Sync the Roles from token to User
    if (usesRolesFromProvider() && !(user.getIsBot() != null && user.getIsBot())) {
      reSyncUserRolesFromToken(
          uriInfo,
          user,
          getRolesFromAuthorizationToken(catalogSecurityContext),
          SecurityConfigurationManager.getCurrentAuthzConfig());
    }
    return addHref(uriInfo, ProfileWebhookSecrets.mask(user));
  }

  @GET
  @Valid
  @Path("/loggedInUser/groupTeams")
  @Operation(
      operationId = "getCurrentLoggedInUserGroupTeams",
      summary = "Get group type of teams for current logged in user",
      description =
          "Get the group type of teams of user who is authenticated and is currently logged in.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The teams of type 'Group' that a user belongs to",
            content =
                @Content(
                    mediaType = "application/json",
                    array =
                        @ArraySchema(schema = @Schema(implementation = EntityReference.class)))),
        @ApiResponse(responseCode = "404", description = "User not found")
      })
  public List<EntityReference> getCurrentLoggedInUser(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Context ContainerRequestContext containerRequestContext) {
    CatalogSecurityContext catalogSecurityContext =
        (CatalogSecurityContext) containerRequestContext.getSecurityContext();
    String currentEmail = ((CatalogPrincipal) catalogSecurityContext.getUserPrincipal()).getEmail();
    return repository.getGroupTeams(uriInfo, catalogSecurityContext, currentEmail);
  }

  @POST
  @Path("/logout")
  @IdentityEndpoint
  @Operation(
      operationId = "logoutUser",
      summary = "Logout a User(Only called for saml and basic Auth)",
      description = "Logout a User(Only called for saml and basic Auth)",
      responses = {
        @ApiResponse(responseCode = "200", description = "The user "),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response logoutUser(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Context HttpServletRequest httpServletRequest,
      @Context HttpServletResponse httpServletResponse,
      @Valid LogoutRequest request) {
    Date logoutTime = Date.from(LocalDateTime.now().atZone(ZoneId.systemDefault()).toInstant());
    // The token retired is the one the filter verified for this request, never one from the body
    // (ADR:2026-11-03-logout-retires-the-token-that-signed-the-request).
    String verifiedToken =
        JwtFilter.extractToken(httpServletRequest.getHeader(JwtFilter.AUTHORIZATION_HEADER));
    JwtTokenCacheManager.getInstance()
        .markLogoutEventForToken(
            new LogoutRequest()
                .withUsername(securityContext.getUserPrincipal().getName())
                .withToken(verifiedToken)
                .withLogoutTime(logoutTime));
    if (isBasicAuth() && request.getRefreshToken() != null) {
      // need to clear the refresh token as well
      tokenRepository.deleteToken(request.getRefreshToken());
    }
    SessionService sessionService =
        AuthServeletHandlerRegistry.getSessionService(httpServletRequest.getServletContext());
    if (sessionService != null) {
      sessionService.revokeSession(httpServletRequest, httpServletResponse);
    }
    return Response.status(200).entity("Logout Successful").build();
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificUserVersion",
      summary = "Get a version of the user",
      description = "Get a version of the user by given `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "user",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(
            responseCode = "404",
            description = "User for instance {id} and version {version} is not found")
      })
  public User getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "User version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @POST
  @IdentityEndpoint
  @Operation(
      operationId = "createUser",
      summary = "Create a user",
      description = "Create a new user.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createUser(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Context ContainerRequestContext containerRequestContext,
      @Valid CreateUser create) {
    if (grantsPrivileges(create)) {
      authorizeAdminForPrivilegedFields(securityContext, containerRequestContext);
    }
    User user = getUser(securityContext.getUserPrincipal().getName(), create);
    if (Boolean.TRUE.equals(user.getIsBot())) {
      addAuthMechanismToBot(user, create, uriInfo);
      addRolesToBot(user, uriInfo);
    }
    // Outside the try below, which would turn this 400 into a 409
    validateEmailDomain(
        user,
        SecurityConfigurationManager.getCurrentAuthConfig(),
        SecurityConfigurationManager.getCurrentAuthzConfig());

    try {
      validateEmailAlreadyExists(user.getEmail());
      addUserAuthForBasic(user, create);
      ensureUniqueUsername(user);
    } catch (RuntimeException ex) {
      return Response.status(CONFLICT)
          .type(MediaType.APPLICATION_JSON_TYPE)
          .entity(
              new ErrorMessage(
                  CONFLICT.getStatusCode(), CatalogExceptionMessage.ENTITY_ALREADY_EXISTS))
          .build();
    }

    // Add the roles on user creation
    updateUserRolesIfRequired(user, containerRequestContext);

    Response createdUserRes;
    try {
      createdUserRes = create(uriInfo, securityContext, user);
    } catch (EntityNotFoundException ex) {
      if (isSelfSignUpEnabled()) {
        if (isOwnSignUp(securityContext, user)) {
          if (!isRegistrationAllowed(user, SecurityConfigurationManager.getCurrentAuthzConfig())) {
            throw new CustomExceptionMessage(
                FORBIDDEN,
                CatalogExceptionMessage.SELF_SIGNUP_DOMAIN_NOT_ALLOWED,
                CatalogExceptionMessage.SELF_SIGNUP_DOMAIN_NOT_ALLOWED_MESSAGE);
          }
          User created =
              addHref(
                  uriInfo,
                  repository.create(uriInfo, user.withLastLoginTime(System.currentTimeMillis())));
          createdUserRes = Response.created(created.getHref()).entity(created).build();
        } else {
          throw new CustomExceptionMessage(
              FORBIDDEN,
              CatalogExceptionMessage.OTHER_USER_SIGN_UP_ERROR,
              CatalogExceptionMessage.OTHER_USER_SIGN_UP);
        }
      } else {
        throw new CustomExceptionMessage(
            FORBIDDEN,
            CatalogExceptionMessage.SELF_SIGNUP_NOT_ENABLED,
            CatalogExceptionMessage.SELF_SIGNUP_DISABLED_MESSAGE);
      }
    }

    if (createdUserRes != null) {
      // Send Invite mail to user
      sendInviteMailToUserForBasicAuth(uriInfo, user, create);

      // Update response to remove auth fields
      decryptOrNullify(securityContext, (User) createdUserRes.getEntity());
      return createdUserRes;
    }
    return Response.status(BAD_REQUEST).entity("User Cannot be created Successfully.").build();
  }

  /**
   * Self sign-up creates the caller's own account only: both the name and the email must be the
   * ones the caller's token carries. The email decides whether {@code adminEmails} makes the
   * account an admin, so it cannot be taken from the request body alone.
   */
  static boolean isOwnSignUp(SecurityContext securityContext, User user) {
    return securityContext.getUserPrincipal() instanceof CatalogPrincipal principal
        && principal.getName().equals(user.getName())
        && sameIdentifier(principal.getEmail(), user.getEmail());
  }

  /**
   * Self sign-up here applies the registration domains every sign-in flow that creates accounts
   * applies.
   */
  static boolean isRegistrationAllowed(User user, AuthorizerConfiguration authorizer) {
    return isEmailRegistrationDomainAllowed(
        user.getEmail(),
        authorizer == null ? null : authorizer.getAllowedEmailRegistrationDomains());
  }

  private void addUserAuthForBasic(User user, CreateUser create) {
    if (isBasicAuth()) {
      if (Boolean.FALSE.equals(create.getIsBot())
          && create.getCreatePasswordType() == ADMIN_CREATE) {
        addAuthMechanismToUser(user, create);
      }
    }
  }

  private void ensureUniqueUsername(User user) {
    if (!isBasicAuth() && repository.checkUserNameExists(user.getName())) {
      String username = generateUsernameFromEmail(user.getEmail(), repository::checkUserNameExists);
      user.setName(username);
      user.setFullyQualifiedName(EntityInterfaceUtil.quoteName(username));
    }
  }

  private void updateUserRolesIfRequired(
      User user, ContainerRequestContext containerRequestContext) {
    CatalogSecurityContext catalogSecurityContext =
        (CatalogSecurityContext) containerRequestContext.getSecurityContext();
    if (usesRolesFromProvider() && !(user.getIsBot() != null && user.getIsBot())) {
      user.setRoles(validateAndGetRolesRef(getRolesFromAuthorizationToken(catalogSecurityContext)));
    }
  }

  private void sendInviteMailToUserForBasicAuth(UriInfo uriInfo, User user, CreateUser create) {
    if (isBasicAuth() && getSmtpSettings().getEnableSmtpServer()) {
      try {
        SecurityConfigurationManager.getInstance()
            .getAuthenticatorHandler()
            .sendInviteMailToUser(
                uriInfo,
                user,
                String.format("Welcome to %s", EmailUtil.getSmtpSettings().getEmailingEntity()),
                create.getCreatePasswordType(),
                create.getPassword());
      } catch (Exception ex) {
        LOG.error("Error in sending invite to User{}", ex.getMessage());
      }
    }
  }

  private boolean isBasicAuth() {
    return SecurityConfigurationManager.isNativePasswordProvider(
        SecurityConfigurationManager.getCurrentAuthConfig().getProvider());
  }

  @PUT
  @Operation(
      summary = "Update user",
      description = "Create or Update a user.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CreateUser.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createOrUpdateUser(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Context ContainerRequestContext containerRequestContext,
      @Valid CreateUser create) {
    User user = getUser(securityContext.getUserPrincipal().getName(), create);
    repository.setFullyQualifiedName(user);
    User existingUser = repository.findByNameOrNull(user.getFullyQualifiedName(), ALL);
    repository.prepareInternal(user, existingUser != null);
    boolean createsOrRestores =
        existingUser == null || Boolean.TRUE.equals(existingUser.getDeleted());
    if (createsOrRestores) {
      // Impersonated requests update active users only.
      rejectPrivilegedImpersonation(containerRequestContext);
    }
    if (existingUser == null) {
      validateEmailDomain(
          user,
          SecurityConfigurationManager.getCurrentAuthConfig(),
          SecurityConfigurationManager.getCurrentAuthzConfig());
      limits.enforceLimits(
          securityContext,
          getResourceContextByName(user.getFullyQualifiedName()),
          new OperationContext(entityType, MetadataOperation.CREATE));
    }
    ResourceContext<?> resourceContext = getResourceContextByName(user.getFullyQualifiedName());
    // Privileged fields are admin only whoever the target is. This has to be checked before the
    // ownership branch below, otherwise a principal holding EDIT on users would be able to grant
    // roles to somebody else through PUT while PATCH refuses the same change.
    if (grantsPrivileges(create, existingUser, user)) {
      authorizeAdminForPrivilegedFields(securityContext, containerRequestContext);
    } else if (sameIdentifier(securityContext.getUserPrincipal().getName(), user.getName())) {
      // The caller edits its own record. The authorizer lets a user through for its own record via
      // the owner rule while its subject is still cached, so a just-deleted self would slip past
      // it;
      // a deleted self is refused here, and an unknown self is a sign-up.
      authorizeSelfUpdate(securityContext, existingUser, user);
    } else {
      // The principal name comes from the token unmodified while user.getName() is normalized to
      // lower case, so the comparison above ignores case. One option is to set users.owner as user,
      // however that is not supported for User.
      OperationContext createOperationContext =
          new OperationContext(entityType, EntityUtil.createOrUpdateOperation(resourceContext));
      authorizer.authorize(securityContext, createOperationContext, resourceContext);
    }
    if (Boolean.TRUE.equals(create.getIsBot())) {
      return createOrUpdateBotUser(user, create, uriInfo, securityContext);
    }
    if (existingUser != null && !mayChangeAdminFlag(securityContext, containerRequestContext)) {
      // A PUT carries the whole user, so a non-admin keeps the stored privileged fields: the admin
      // and bot flags, and the roles and teams when the request omits them. A request that changes
      // the roles or a closed team's membership was already refused above (grantsPrivileges).
      User stored = loadPrivilegedFields(existingUser);
      user.setIsAdmin(existingUser.getIsAdmin());
      user.setIsBot(stored.getIsBot());
      if (nullOrEmpty(create.getRoles())) {
        user.setRoles(stored.getRoles());
      }
      if (nullOrEmpty(create.getTeams())) {
        user.setTeams(stored.getTeams());
      }
    }
    PutResponse<User> response =
        repository.createOrUpdate(uriInfo, user, securityContext.getUserPrincipal().getName());
    addHref(uriInfo, response.getEntity());
    return withRedactedEntity(
        response.toResponse(),
        withoutCredentials(
            securityContext,
            sameIdentifier(securityContext.getUserPrincipal().getName(), user.getName())));
  }

  /**
   * Deleting your own account is for admins alone: the owner rule otherwise lets any user delete
   * itself, and a non-admin could then shed deny roles by deleting and signing up again
   * (ADR:2026-11-03-a-user-cannot-delete-its-own-account). Deleting another user still needs the
   * usual authorization, applied by the delete implementation.
   */
  private void authorizeSelfDelete(SecurityContext securityContext, UUID id) {
    if (getSubjectContext(securityContext).user().getId().equals(id)) {
      authorizer.authorizeAdmin(securityContext);
    }
  }

  // The name is resolved as the delete resolves it, quoting and unquoting included, so the check
  // compares accounts rather than spellings of a name.
  private void authorizeSelfDeleteByName(SecurityContext securityContext, String name) {
    User target = repository.findByNameOrNull(name, ALL);
    if (target != null) {
      authorizeSelfDelete(securityContext, target.getId());
    }
  }

  /**
   * A PUT that names the caller's own account. A deleted self is refused with the 404 the authorizer
   * gives that principal elsewhere, so a soft-deleted user cannot PUT itself back. An unknown self is
   * a sign-up, allowed only on the same terms as POST (ADR:2026-11-03-a-user-cannot-restore-or-sign-up-another-account).
   */
  private void authorizeSelfUpdate(SecurityContext securityContext, User existingUser, User user) {
    if (existingUser != null) {
      if (Boolean.TRUE.equals(existingUser.getDeleted())) {
        throw new EntityNotFoundException(
            CatalogExceptionMessage.entityNotFound(Entity.USER, user.getName()));
      }
      return; // a live self-update
    }
    if (!isSelfSignUpEnabled()) {
      throw new CustomExceptionMessage(
          FORBIDDEN,
          CatalogExceptionMessage.SELF_SIGNUP_NOT_ENABLED,
          CatalogExceptionMessage.SELF_SIGNUP_DISABLED_MESSAGE);
    }
    if (!isOwnSignUp(securityContext, user)
        || !isRegistrationAllowed(user, SecurityConfigurationManager.getCurrentAuthzConfig())) {
      throw new CustomExceptionMessage(
          FORBIDDEN,
          CatalogExceptionMessage.SELF_SIGNUP_DOMAIN_NOT_ALLOWED,
          CatalogExceptionMessage.SELF_SIGNUP_DOMAIN_NOT_ALLOWED_MESSAGE);
    }
  }

  /**
   * Granting or revoking admin is for admins alone. A PUT carries the whole user, so for anyone else
   * the flag keeps its stored value: leaving it out of the request must not revoke it.
   * ADR:2026-10-30-only-admins-grant-or-revoke-a-users-admin-flag
   */
  private static boolean mayChangeAdminFlag(
      SecurityContext securityContext, ContainerRequestContext requestContext) {
    return !isImpersonated(requestContext) && getSubjectContext(securityContext).isAdmin();
  }

  @PUT
  @Path("/generateToken/{id}")
  @IdentityEndpoint
  @Operation(
      operationId = "generateJWTTokenForBotUser",
      summary = "Generate JWT Token for a Bot User",
      description = "Generate JWT Token for a Bot User.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = JWTTokenExpiry.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response generateToken(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid GenerateTokenRequest generateTokenRequest) {
    // Users with EDIT permission on the bot can generate tokens
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    ResourceContext<?> resourceContext = getResourceContextById(id);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    User user = repository.get(uriInfo, id, repository.getFieldsWithUserAuth("*"));

    // Only allow token generation for bot users via this endpoint
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      throw new AuthorizationException(BOT_TOKENS_ONLY);
    }

    JWTAuthMechanism jwtAuthMechanism =
        jwtTokenGenerator.generateJWTToken(user, generateTokenRequest.getJWTTokenExpiry());
    AuthenticationMechanism authenticationMechanism =
        new AuthenticationMechanism()
            .withConfig(jwtAuthMechanism)
            .withAuthType(AuthenticationMechanism.AuthType.JWT);
    user.setAuthenticationMechanism(authenticationMechanism);
    repository.createOrUpdate(uriInfo, user, securityContext.getUserPrincipal().getName());

    return Response.status(Response.Status.OK).entity(jwtAuthMechanism).build();
  }

  @POST
  @Path("/generateToken")
  @IdentityEndpoint
  @Operation(
      operationId = "generateJWTTokenForUser",
      summary = "Generate JWT Token for a Bot User",
      description =
          "Generate JWT Token for a bot user. Users with EDIT permission on the bot can generate its "
              + "token. Users create their own tokens as personal access tokens through "
              + "PUT /users/security/token.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The JWT auth mechanism with the generated token",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = JWTAuthMechanism.class))),
        @ApiResponse(responseCode = "400", description = "Bad request"),
        @ApiResponse(responseCode = "403", description = "Forbidden - User not authorized")
      })
  public Response generateTokenWithId(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid GenerateTokenRequest generateTokenRequest) {
    UUID userId = generateTokenRequest.getId();
    if (userId == null) {
      throw new IllegalArgumentException("User ID is required for token generation");
    }

    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(userId));
    User user = repository.get(uriInfo, userId, repository.getFieldsWithUserAuth("*"));
    // The minted token is a bot token stored as the account's authentication mechanism. A person's
    // account would lose its own mechanism and get a token that bot revocation does not cover;
    // personal access tokens are the revocable equivalent for people.
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      throw new AuthorizationException(BOT_TOKENS_ONLY);
    }

    JWTAuthMechanism jwtAuthMechanism =
        jwtTokenGenerator.generateJWTToken(user, generateTokenRequest.getJWTTokenExpiry());
    AuthenticationMechanism authenticationMechanism =
        new AuthenticationMechanism()
            .withConfig(jwtAuthMechanism)
            .withAuthType(AuthenticationMechanism.AuthType.JWT);
    user.setAuthenticationMechanism(authenticationMechanism);
    repository.createOrUpdate(uriInfo, user, securityContext.getUserPrincipal().getName());
    return Response.status(Response.Status.OK).entity(jwtAuthMechanism).build();
  }

  @PUT
  @Path("/revokeToken")
  @IdentityEndpoint
  @Operation(
      operationId = "revokeJWTTokenForBotUser",
      summary = "Revoke JWT Token for a Bot User",
      description = "Revoke JWT Token for a Bot User.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = JWTAuthMechanism.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response revokeToken(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = WAIT_FOR_PROPAGATION_DESCRIPTION)
          @QueryParam("waitForPropagation")
          @DefaultValue("false")
          boolean waitForPropagation,
      @Valid RevokeTokenRequest revokeTokenRequest) {
    authorizer.authorizeAdmin(securityContext);
    User user =
        repository.get(uriInfo, revokeTokenRequest.getId(), repository.getFieldsWithUserAuth("*"));
    if (Boolean.FALSE.equals(user.getIsBot())) {
      throw new IllegalStateException(CatalogExceptionMessage.INVALID_BOT_USER);
    }
    JWTAuthMechanism jwtAuthMechanism = new JWTAuthMechanism().withJWTToken(StringUtils.EMPTY);
    AuthenticationMechanism authenticationMechanism =
        new AuthenticationMechanism().withConfig(jwtAuthMechanism).withAuthType(JWT);
    user.setAuthenticationMechanism(authenticationMechanism);
    PutResponse<User> response =
        repository.createOrUpdate(uriInfo, user, securityContext.getUserPrincipal().getName());
    if (waitForPropagation) {
      Credentials.awaitPropagation();
    }
    addHref(uriInfo, ProfileWebhookSecrets.mask(response.getEntity()));
    return response.toResponse();
  }

  @GET
  @Path("/token/{id}")
  @IdentityEndpoint
  @Operation(
      operationId = "getJWTTokenForBotUser",
      summary = "Get JWT Token for a Bot User",
      description = "Get JWT Token for a Bot User.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = JWTAuthMechanism.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public JWTAuthMechanism getToken(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {

    User user = repository.get(uriInfo, id, new Fields(Set.of(AUTH_MECHANISM_FIELD)));
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      throw new IllegalArgumentException("JWT token is only supported for bot users");
    }
    decryptOrNullify(securityContext, user);
    authorizer.authorizeAdmin(securityContext);
    AuthenticationMechanism authenticationMechanism = user.getAuthenticationMechanism();
    if (authenticationMechanism != null
        && authenticationMechanism.getConfig() != null
        && authenticationMechanism.getAuthType() == JWT) {
      return JsonUtils.convertValue(authenticationMechanism.getConfig(), JWTAuthMechanism.class);
    }
    return new JWTAuthMechanism();
  }

  @GET
  @Path("/auth-mechanism/{id}")
  @IdentityEndpoint
  @Operation(
      operationId = "getAuthenticationMechanismBotUser",
      summary = "Get Authentication Mechanism for a Bot User",
      description = "Get Authentication Mechanism for a Bot User.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = AuthenticationMechanism.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public AuthenticationMechanism getAuthenticationMechanism(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    User user = repository.get(uriInfo, id, new Fields(Set.of(AUTH_MECHANISM_FIELD)));
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      throw new IllegalArgumentException("JWT token is only supported for bot users");
    }
    limits.enforceLimits(
        securityContext,
        getResourceContext(),
        new OperationContext(entityType, MetadataOperation.GENERATE_TOKEN));
    decryptOrNullify(securityContext, user);
    authorizer.authorizeAdmin(securityContext);
    return user.getAuthenticationMechanism();
  }

  @PATCH
  @Path("/{id}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(
      operationId = "patchUser",
      summary = "Update a user",
      description = "Update an existing user using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Context ContainerRequestContext containerRequestContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    boolean isSelf = getSubjectContext(securityContext).user().getId().equals(id);
    // Editing another user needs EDIT_ALL on that user, as PUT requires, so broad grants on all
    // resources (e.g. DataConsumer's EditDescription) only ever reach the caller's own profile.
    if (!isSelf) {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, MetadataOperation.EDIT_ALL),
          getResourceContextById(id));
    }
    for (JsonValue patchOp : patch.toJsonArray()) {
      JsonObject patchOpObject = patchOp.asJsonObject();
      if (!patchOpObject.containsKey("path")) {
        continue;
      }
      // A move or copy also touches its "from" location
      // (ADR:2026-11-03-a-patch-is-authorized-at-every-location-it-touches).
      List<String> locations = JsonPatchUtils.touchedLocations(patchOpObject);
      boolean copiesValue = locations.size() > 1;
      if (!isSelf && locations.stream().anyMatch(l -> l.startsWith("/defaultDomain"))) {
        throw new AuthorizationException("Users can only update their own default domain");
      }
      if (locations.stream().anyMatch(UserResource::isPrivilegedUserPatchPath)) {
        authorizeAdminForPrivilegedFields(securityContext, containerRequestContext);
        continue;
      }
      if (patchOpObject.containsKey("value") || copiesValue) {
        // Check if updating personaPreferences - users can only update their own
        if (!isSelf && locations.stream().anyMatch(l -> l.startsWith("/personaPreferences"))) {
          throw new AuthorizationException("Users can only update their own persona preferences");
        }
      }
    }
    if (JsonUtils.extractPatchedFields(patch).contains(TEAMS_FIELD)) {
      checkTeamChangesByPatch(securityContext, containerRequestContext, id, patch);
    }
    if (changesDefaultPersona(patch)) {
      authorizeDefaultPersonaPatch(securityContext, containerRequestContext, id, patch);
    }
    return withRedactedEntity(
        patchInternal(uriInfo, securityContext, id, patch),
        withoutCredentials(securityContext, isSelf));
  }

  private static final String IS_ADMIN_PATCH_PATH = "/isAdmin";
  private static final String IS_BOT_PATCH_PATH = "/isBot";
  private static final String ROLES_FIELD = "roles";
  private static final String TEAMS_FIELD = "teams";
  private static final String PERSONAS_FIELD = "personas";
  private static final String DEFAULT_PERSONA_FIELD = "defaultPersona";
  private static final String PRIVILEGED_FIELDS =
      String.join(
          ",",
          ROLES_FIELD,
          TEAMS_FIELD,
          Entity.FIELD_DOMAINS,
          PERSONAS_FIELD,
          DEFAULT_PERSONA_FIELD);
  private static final String ROLES_PATCH_PATH_SEGMENT = "/" + ROLES_FIELD;
  private static final String DOMAINS_PATCH_PATH = "/" + Entity.FIELD_DOMAINS;
  private static final String PERSONAS_PATCH_PATH = "/" + PERSONAS_FIELD;
  private static final String DEFAULT_PERSONA_PATCH_PATH = "/" + DEFAULT_PERSONA_FIELD;

  // A root-level operation (path "") replaces the whole user document, so it covers the same
  // fields as the explicit paths below. Domains grant access through hasDomain(), so only an admin
  // changes them: ADR:2026-10-21-only-admins-change-a-users-domains. Holding a persona opens its
  // AI context, so only an admin changes a user's persona list:
  // ADR:2026-11-03-only-admins-assign-personas
  private static boolean isPrivilegedUserPatchPath(String path) {
    return path.isEmpty()
        || path.equals(IS_ADMIN_PATCH_PATH)
        || path.equals(IS_BOT_PATCH_PATH)
        || path.contains(ROLES_PATCH_PATH_SEGMENT)
        || path.startsWith(DOMAINS_PATCH_PATH)
        || path.startsWith(PERSONAS_PATCH_PATH);
  }

  private static boolean changesDefaultPersona(JsonPatch patch) {
    return patch.toJsonArray().stream()
        .map(JsonValue::asJsonObject)
        .anyMatch(op -> op.getString("path", "").startsWith(DEFAULT_PERSONA_PATCH_PATH));
  }

  // A user may pick their default among the personas they already hold, which is what the UI
  // offers; any other persona would be handed out by the change. One change spans several
  // operations (/defaultPersona/id, /defaultPersona/name, ...), so the patch is applied to a copy
  // to read the persona it settles on.
  private void authorizeDefaultPersonaPatch(
      SecurityContext securityContext,
      ContainerRequestContext containerRequestContext,
      UUID id,
      JsonPatch patch) {
    User currentUser = repository.get(null, id, repository.getPatchFields(), ALL, false);
    EntityReference requested =
        JsonUtils.applyPatch(currentUser, patch, User.class).getDefaultPersona();
    if (grantsDefaultPersona(currentUser, requested)) {
      authorizeAdminForPrivilegedFields(securityContext, containerRequestContext);
    }
  }

  // Fields on an update that only an admin may set, whoever the user being changed is. The teams
  // are read from the request rather than from updatedUser: prepareInternal() substitutes the
  // organization for an absent team list, and that default is the server's doing, not something
  // the caller asked for.
  private boolean grantsPrivileges(CreateUser create, User existingUser, User updatedUser) {
    if (Boolean.TRUE.equals(create.getIsAdmin()) || Boolean.TRUE.equals(create.getIsBot())) {
      return true;
    }
    if (nullOrEmpty(updatedUser.getRoles())
        && nullOrEmpty(create.getTeams())
        && nullOrEmpty(updatedUser.getDomains())
        && nullOrEmpty(updatedUser.getPersonas())
        && updatedUser.getDefaultPersona() == null) {
      return false;
    }
    // Reading back what the user already holds only pays off once the request names a role, a
    // team, a domain or a persona - nothing else can be an elevation.
    User currentUser = loadPrivilegedFields(existingUser);
    // An omitted team list keeps the stored teams (see createOrUpdateUser), so it leaves none.
    return changesRoles(currentUser, updatedUser)
        || (!nullOrEmpty(create.getTeams())
            && repository.changesClosedTeamMembership(currentUser, create.getTeams()))
        || hasDomainElevation(currentUser, updatedUser)
        || hasPersonaElevation(currentUser, updatedUser)
        || grantsDefaultPersona(currentUser, updatedUser.getDefaultPersona());
  }

  // findByNameOrNull() sets core fields only, so the roles, teams and domains the user already
  // holds have to be loaded before the request can be compared against them. A null existingUser
  // means the user is being created, so everything the request asks for is new.
  private User loadPrivilegedFields(User existingUser) {
    if (existingUser == null) {
      return null;
    }
    return repository.get(null, existingUser.getId(), getFields(PRIVILEGED_FIELDS), ALL, false);
  }

  // True when the request names roles that differ from the stored set, in either direction.
  // Shedding
  // a role is an admin action as much as gaining one: a deny role a user cannot drop themselves is
  // the point of assigning it (this reverses the self role-shedding of #32323). A request that
  // omits
  // roles is not a change here - the stored roles are kept before the write instead.
  private boolean changesRoles(User currentUser, User updatedUser) {
    if (nullOrEmpty(updatedUser.getRoles())) {
      return false;
    }
    Set<UUID> updatedRoleIds = entityIds(updatedUser.getRoles());
    Set<UUID> currentRoleIds = currentUser == null ? Set.of() : entityIds(currentUser.getRoles());
    return !updatedRoleIds.equals(currentRoleIds);
  }

  // True when the request asks for a persona the user is not already assigned.
  private static boolean hasPersonaElevation(User currentUser, User updatedUser) {
    Set<UUID> heldPersonaIds =
        currentUser == null ? Set.of() : entityIds(currentUser.getPersonas());
    return !heldPersonaIds.containsAll(entityIds(updatedUser.getPersonas()));
  }

  // True when the requested default persona is not one the user already holds. hasPersona() counts
  // personas inherited from teams and the current default, which may be the system default that
  // is assigned to nobody explicitly.
  private static boolean grantsDefaultPersona(User currentUser, EntityReference defaultPersona) {
    if (defaultPersona == null) {
      return false;
    }
    return currentUser == null
        || !new SubjectContext(currentUser, null).hasPersona(defaultPersona.getId());
  }

  // True when the request asks for a domain the user does not already hold as their own. A domain
  // inherited from a team goes away when the user leaves the team, so it does not count as held.
  private boolean hasDomainElevation(final User currentUser, final User updatedUser) {
    final Set<UUID> heldDomainIds = currentUser == null ? Set.of() : ownDomainIds(currentUser);
    return !heldDomainIds.containsAll(entityIds(updatedUser.getDomains()));
  }

  private static Set<UUID> ownDomainIds(final User user) {
    return listOrEmpty(user.getDomains()).stream()
        .filter(domain -> !Boolean.TRUE.equals(domain.getInherited()))
        .map(EntityReference::getId)
        .collect(Collectors.toSet());
  }

  // Decided on the teams the patched user is left in, not on each operation's shape: a replace, a
  // write of the whole list or of one reference's id changes a membership as surely as an add or a
  // remove. The user is loaded with the fields the PATCH itself loads, so the operations apply here
  // as they will there.
  private void checkTeamChangesByPatch(
      SecurityContext securityContext,
      ContainerRequestContext requestContext,
      UUID id,
      JsonPatch patch) {
    User stored = repository.get(null, id, repository.getPatchFields(), Include.NON_DELETED, false);
    List<UUID> patchedTeamIds =
        listOrEmpty(JsonUtils.applyPatch(stored, patch, User.class).getTeams()).stream()
            .map(EntityReference::getId)
            .filter(Objects::nonNull)
            .toList();
    if (repository.changesClosedTeamMembership(stored, patchedTeamIds)) {
      authorizeAdminForPrivilegedFields(securityContext, requestContext);
    }
    repository.validateTeamsListedOnce(stored, patchedTeamIds);
  }

  // Fields on CreateUser that only an admin may set, whoever the user being created is. Every team,
  // domain and persona named on a create request is one the user does not hold yet.
  private boolean grantsPrivileges(CreateUser create) {
    return Boolean.TRUE.equals(create.getIsAdmin())
        || Boolean.TRUE.equals(create.getIsBot())
        || grantsRolesFromRequestBody(create)
        || repository.changesClosedTeamMembership(null, create.getTeams())
        || !nullOrEmpty(create.getDomains())
        || !nullOrEmpty(create.getPersonas())
        || create.getDefaultPersona() != null;
  }

  // updateUserRolesIfRequired() discards the request body roles in favour of the ones in the
  // authorization token when useRolesFromProvider is on, so there the body has no effect.
  private boolean grantsRolesFromRequestBody(CreateUser create) {
    return !nullOrEmpty(create.getRoles()) && !usesRolesFromProvider();
  }

  // The principal is not in the database yet during self sign-up, and authorizeAdmin() resolves the
  // subject from it, so a plain call would surface the outcome as a 404 instead of a 403.
  private void authorizeAdminForPrivilegedFields(
      SecurityContext securityContext, ContainerRequestContext requestContext) {
    rejectPrivilegedImpersonation(requestContext);
    String principal = securityContext.getUserPrincipal().getName();
    try {
      authorizer.authorizeAdmin(securityContext);
    } catch (EntityNotFoundException e) {
      throw new AuthorizationException(CatalogExceptionMessage.notAdmin(principal));
    }
  }

  /**
   * Minting a bot token, granting admin or elevating roles while impersonating would outlive the
   * request-scoped grant, so a privileged user mutation is closed to impersonated callers even
   * though the impersonated principal is itself an admin. Read from the request context: the
   * injected {@link SecurityContext} is a Jersey proxy that hides the impersonation.
   */
  private static void rejectPrivilegedImpersonation(ContainerRequestContext requestContext) {
    if (isImpersonated(requestContext)) {
      throw new AuthorizationException(
          "Impersonated requests cannot grant privileges or mint credentials for a user");
    }
  }

  private static boolean isImpersonated(ContainerRequestContext requestContext) {
    return SecurityUtil.isImpersonated(requestContext.getSecurityContext());
  }

  private static Set<UUID> entityIds(List<EntityReference> references) {
    if (nullOrEmpty(references)) {
      return Set.of();
    }
    return references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  /** Preference {@code type} discriminator -> the concrete POJO it deserializes to. */
  private static final Map<String, Class<?>> PREFERENCE_TYPES =
      Map.of(AppModePreference.Type.APP_MODE.value(), AppModePreference.class);

  @GET
  @Path("/{userId}/preferences")
  @Operation(
      operationId = "getUserPreferences",
      summary = "Get user preferences",
      description =
          "Get the per-user UI preferences list. Users can read their own; admins can read anyone's.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "User preferences",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = UserPreferences.class)))
      })
  public UserPreferences getPreferences(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID"))
          @PathParam("userId")
          UUID userId) {
    authorizeSelfOrAdmin(uriInfo, securityContext, userId);
    List<Object> preferences = preferencesRepository.get(userId);
    return new UserPreferences().withUserId(userId).withPreferences(preferences);
  }

  @PUT
  @Path("/{userId}/preferences/{type}")
  @Consumes(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "putUserPreference",
      summary = "Create or replace a user preference",
      description =
          "Create or replace the preference entry of the given `type`. The request body is a "
              + "typed discriminated union `{type, config}` (see "
              + "`api/teams/preferences/*.json`). Users can update their own; admins can update "
              + "anyone's.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "User preferences",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = UserPreferences.class)))
      })
  public UserPreferences putPreference(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID"))
          @PathParam("userId")
          UUID userId,
      @Parameter(description = "Discriminator of the preference entry, e.g. `appMode`")
          @PathParam("type")
          String type,
      @RequestBody(
              description = "Typed preference entry `{type, config}`",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON,
                      examples = {
                        @ExampleObject("{\"type\": \"appMode\", \"config\": {\"value\": \"ai\"}}")
                      }))
          Map<String, Object> preference) {
    authorizeSelfOrAdmin(uriInfo, securityContext, userId);
    Object typedPreference = convertPreference(type, preference);
    List<Object> preferences = preferencesRepository.putByType(userId, type, typedPreference);
    return new UserPreferences().withUserId(userId).withPreferences(preferences);
  }

  @DELETE
  @Path("/{userId}/preferences/{type}")
  @Operation(
      operationId = "deleteUserPreference",
      summary = "Delete a user preference",
      description =
          "Remove the preference entry of the given `type`, if present. Users can update their "
              + "own; admins can update anyone's.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "User preferences",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = UserPreferences.class)))
      })
  public UserPreferences deletePreference(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID"))
          @PathParam("userId")
          UUID userId,
      @Parameter(description = "Discriminator of the preference entry, e.g. `appMode`")
          @PathParam("type")
          String type) {
    authorizeSelfOrAdmin(uriInfo, securityContext, userId);
    List<Object> preferences = preferencesRepository.deleteByType(userId, type);
    return new UserPreferences().withUserId(userId).withPreferences(preferences);
  }

  /**
   * Converts the raw request body into the concrete POJO registered for {@code type} in {@link
   * #PREFERENCE_TYPES}, so JAX-RS can accept a single generic body shape for the `{type}`
   * path-templated endpoint while still storing (and returning) fully typed preference entries.
   * Adding a new preference type only requires a new schema + a new map entry here.
   */
  private static Object convertPreference(String type, Map<String, Object> preference) {
    Class<?> preferenceClass = PREFERENCE_TYPES.get(type);
    if (preferenceClass == null) {
      throw new BadRequestException("Unsupported user preference type: " + type);
    }
    Object bodyType = preference == null ? null : preference.get("type");
    if (!type.equals(bodyType)) {
      throw new BadRequestException(
          String.format(
              "Preference type in path (%s) does not match request body (%s)", type, bodyType));
    }
    return JsonUtils.convertValue(preference, preferenceClass);
  }

  /** Users can act on their own preferences; anyone else requires admin. */
  private void authorizeSelfOrAdmin(UriInfo uriInfo, SecurityContext securityContext, UUID userId) {
    String authenticatedUserName = securityContext.getUserPrincipal().getName();
    User authenticatedUser =
        repository.getByName(uriInfo, authenticatedUserName, new Fields(Set.of("id")));
    if (!authenticatedUser.getId().equals(userId)) {
      authorizer.authorizeAdmin(securityContext);
    }
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteUser",
      summary = "Delete a user",
      description = "Users can't be deleted but are soft-deleted.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "User for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    authorizeSelfDelete(securityContext, id);
    Response response = delete(uriInfo, securityContext, id, false, hardDelete);
    decryptOrNullify(securityContext, (User) response.getEntity());
    return response;
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteUserAsync",
      summary = "Asynchronously delete a user",
      description = "Users can't be deleted but are soft-deleted.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "User for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    authorizeSelfDelete(securityContext, id);
    return deleteByIdAsync(uriInfo, securityContext, id, false, hardDelete);
  }

  @DELETE
  @Path("/name/{name}")
  @Operation(
      operationId = "deleteUserByName",
      summary = "Delete a user",
      description = "Users can't be deleted but are soft-deleted.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "User for instance {name} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Name of the user", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    authorizeSelfDeleteByName(securityContext, name);
    return withSecretsRedacted(deleteByName(uriInfo, securityContext, name, false, hardDelete));
  }

  @PUT
  @Path("/restore")
  @IdentityEndpoint
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted User.",
      description = "Restore a soft deleted User.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the User ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class)))
      })
  public Response restoreTable(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return withSecretsRedacted(restoreEntity(uriInfo, securityContext, restore.getId()));
  }

  @GET
  @Path("/{id}/assets")
  @Operation(
      operationId = "listUserAssets",
      summary = "List assets owned by this user or their teams",
      description =
          "Get a paginated list of assets that are owned by this user or any of the teams they belong to. "
              + "Use limit and offset query params for pagination.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of assets",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityReference.class))),
        @ApiResponse(responseCode = "404", description = "User for instance {id} is not found")
      })
  public Response listUserAssets(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the user", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(description = "Limit the number of assets returned. (1 to 1000, default = 100)")
          @DefaultValue("10")
          @Min(1)
          @Max(1000)
          @QueryParam("limit")
          int limit,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(0)
          @QueryParam("offset")
          int offset) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContextById(id));
    return Response.ok(
            repository.getUserAssets(id, limit, offset, getSubjectContext(securityContext)))
        .build();
  }

  @GET
  @Path("/name/{name}/assets")
  @Operation(
      operationId = "listUserAssetsByName",
      summary = "List assets owned by this user or their teams by name",
      description =
          "Get a paginated list of assets that are owned by this user or any of the teams they belong to. "
              + "Use limit and offset query params for pagination.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of assets",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityReference.class))),
        @ApiResponse(responseCode = "404", description = "User for instance {name} is not found")
      })
  public Response listUserAssetsByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the user", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(description = "Limit the number of assets returned. (1 to 1000, default = 100)")
          @DefaultValue("10")
          @Min(1)
          @Max(1000)
          @QueryParam("limit")
          int limit,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(0)
          @QueryParam("offset")
          int offset) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContextByName(name));
    return Response.ok(
            repository.getUserAssetsByName(name, limit, offset, getSubjectContext(securityContext)))
        .build();
  }

  @POST
  @Path("/signup")
  @Operation(
      operationId = "registerUser",
      summary = "Register User",
      description = "Register a new User",
      responses = {
        @ApiResponse(responseCode = "200", description = "The user "),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response registerNewUser(@Context UriInfo uriInfo, @Valid RegistrationRequest create)
      throws IOException {
    User registeredUser =
        SecurityConfigurationManager.getInstance().getAuthenticatorHandler().registerUser(create);
    SecurityConfigurationManager.getInstance()
        .getAuthenticatorHandler()
        .sendEmailVerification(uriInfo, registeredUser);
    return Response.status(Response.Status.CREATED.getStatusCode(), "User Registration Successful.")
        .entity(ProfileWebhookSecrets.mask(registeredUser))
        .build();
  }

  @PUT
  @Path("/registrationConfirmation")
  @Operation(
      operationId = "confirmUserEmail",
      summary = "Confirm User Email",
      description = "Confirm User Email",
      responses = {
        @ApiResponse(responseCode = "200", description = "The user "),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response confirmUserEmail(
      @Context UriInfo uriInfo,
      @Parameter(
              description = "Token sent for Email Confirmation",
              schema = @Schema(type = "string"))
          @QueryParam("token")
          String token) {
    SecurityConfigurationManager.getInstance()
        .getAuthenticatorHandler()
        .confirmEmailRegistration(uriInfo, token);
    return Response.status(Response.Status.OK).entity("Email Verified Successfully").build();
  }

  @PUT
  @Path("/resendRegistrationToken")
  @Operation(
      operationId = "resendRegistrationToken",
      summary = "Resend Registration Token",
      description = "Resend Registration Token",
      responses = {
        @ApiResponse(responseCode = "200", description = "The user "),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response resendRegistrationToken(
      @Context UriInfo uriInfo,
      @Parameter(
              description = "Token sent for Email Confirmation Earlier",
              schema = @Schema(type = "string"))
          @QueryParam("user")
          String user)
      throws IOException {
    User registeredUser = repository.getByName(uriInfo, user, getFields("isEmailVerified"));
    if (Boolean.TRUE.equals(registeredUser.getIsEmailVerified())) {
      return Response.status(Response.Status.OK).entity("Email Already Verified.").build();
    }
    SecurityConfigurationManager.getInstance()
        .getAuthenticatorHandler()
        .resendRegistrationToken(uriInfo, registeredUser);
    return Response.status(Response.Status.OK)
        .entity("Email Verification Mail Sent. Please check your Mailbox.")
        .build();
  }

  @POST
  @Path("/generatePasswordResetLink")
  @Operation(
      operationId = "generatePasswordResetLink",
      summary = "Generate Password Reset Link",
      description = "Generate Password Reset Link",
      responses = {
        @ApiResponse(responseCode = "200", description = "The user "),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response generateResetPasswordLink(@Context UriInfo uriInfo, @Valid EmailRequest request) {
    User registeredUser;
    try {
      registeredUser =
          repository.getByEmail(
              uriInfo,
              request.getEmail().toLowerCase(),
              new Fields(Set.of(USER_PROTECTED_FIELDS), USER_PROTECTED_FIELDS));
    } catch (EntityNotFoundException ex) {
      LOG.error(
          "[GeneratePasswordReset] Got Error while fetching user : {},  error message {}",
          request.getEmail(),
          ex.getMessage());
      return Response.status(Response.Status.OK)
          .entity("Please check your mail to for Reset Password Link.")
          .build();
    }
    try {
      // send a mail to the User with the Update
      SecurityConfigurationManager.getInstance()
          .getAuthenticatorHandler()
          .sendPasswordResetLink(
              uriInfo,
              registeredUser,
              EmailUtil.getPasswordResetSubject(),
              TemplateConstants.RESET_LINK_TEMPLATE);
    } catch (Exception ex) {
      LOG.error("Error in sending mail for reset password{}", ex.getMessage());
      return Response.status(424).entity(new ErrorMessage(424, EMAIL_SENDING_ISSUE)).build();
    }
    return Response.status(Response.Status.OK)
        .entity("Please check your mail to for Reset Password Link.")
        .build();
  }

  @POST
  @Path("/password/reset")
  @Operation(
      operationId = "resetUserPassword",
      summary = "Reset Password For User",
      description = "Reset User Password",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response resetUserPassword(@Context UriInfo uriInfo, @Valid PasswordResetRequest request)
      throws IOException {
    SecurityConfigurationManager.getInstance()
        .getAuthenticatorHandler()
        .resetUserPasswordWithToken(uriInfo, request);
    return Response.status(200).entity("Password Changed Successfully").build();
  }

  @PUT
  @Path("/changePassword")
  @IdentityEndpoint
  @Operation(
      operationId = "changeUserPassword",
      summary = "Change Password For User",
      description = "Create a new user.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = User.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response changeUserPassword(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid ChangePasswordRequest request)
      throws IOException {
    if (request.getRequestType() == SELF) {
      SecurityConfigurationManager.getInstance()
          .getAuthenticatorHandler()
          .changeUserPwdWithOldPwd(uriInfo, securityContext.getUserPrincipal().getName(), request);
    } else {
      authorizer.authorizeAdmin(securityContext);
      SecurityConfigurationManager.getInstance()
          .getAuthenticatorHandler()
          .changeUserPwdWithOldPwd(uriInfo, request.getUsername(), request);
    }
    return Response.status(OK).entity("Password Updated Successfully").build();
  }

  @POST
  @Path("/checkEmailVerified")
  @Operation(
      operationId = "checkEmailIsVerified",
      summary = "Check if a mail is verified",
      description = "Check if a mail is already in use",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Return true or false",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Boolean.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response checkEmailVerified(@Context UriInfo uriInfo, @Valid EmailRequest request) {
    User user =
        repository.getByEmail(
            uriInfo, request.getEmail().toLowerCase(), getFields("isEmailVerified"));
    return Response.status(Response.Status.OK).entity(user.getIsEmailVerified()).build();
  }

  @POST
  @Path("/login")
  @Operation(
      operationId = "loginUserWithPwd",
      summary = "Login User with email (plain-text) and Password (encoded in base 64)",
      description = "Login User with email(plain-text) and Password (encoded in base 64)",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Returns the Jwt Token Response ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = JwtResponse.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response loginUserWithPassword(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid LoginRequest loginRequest)
      throws IOException, TemplateException {
    byte[] decodedBytes;
    try {
      decodedBytes = Base64.getDecoder().decode(loginRequest.getPassword());
    } catch (Exception ex) {
      throw new IllegalArgumentException("Password needs to be encoded in Base-64.");
    }
    loginRequest.withPassword(new String(decodedBytes));
    return Response.status(Response.Status.OK)
        .entity(
            SecurityConfigurationManager.getInstance()
                .getAuthenticatorHandler()
                .loginUser(loginRequest))
        .build();
  }

  @POST
  @Path("/refresh")
  @Operation(
      operationId = "refreshToken",
      summary = "Provide access token to User with refresh token",
      description = "Provide access token to User with refresh token",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = JwtResponse.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response refreshToken(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid TokenRefreshRequest refreshRequest) {
    return Response.status(Response.Status.OK)
        .entity(
            SecurityConfigurationManager.getInstance()
                .getAuthenticatorHandler()
                .getNewAccessToken(refreshRequest))
        .build();
  }

  @GET
  @Path("/security/token")
  @IdentityEndpoint
  @Operation(
      operationId = "getPersonalAccessToken",
      summary = "Get personal access token to User",
      description = "Get a personal access token",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List Of Personal Access Tokens ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = PersonalAccessTokenList.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response getPersonalAccessToken(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "User Name of the User for which to get. (Default = `false`)")
          @QueryParam("username")
          String userName) {
    limits.enforceLimits(
        securityContext,
        getResourceContext(),
        new OperationContext(entityType, MetadataOperation.GENERATE_TOKEN));
    if (userName != null) {
      authorizer.authorizeAdmin(securityContext);
    } else {
      userName = securityContext.getUserPrincipal().getName();
    }
    User user = repository.getByName(null, userName, getFields("id"), Include.NON_DELETED, true);
    List<TokenInterface> tokens =
        tokenRepository.findByUserIdAndType(user.getId(), TokenType.PERSONAL_ACCESS_TOKEN.value());
    return Response.status(Response.Status.OK).entity(new ResultList<>(tokens)).build();
  }

  @PUT
  @Path("/security/token/revoke")
  @IdentityEndpoint
  @Operation(
      operationId = "revokePersonalAccessToken",
      summary = "Revoke personal access token to User",
      description = "Revoke personal access token",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Personal access token ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = PersonalAccessTokenList.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response revokePersonalAccessToken(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Username in case admin is revoking. (Default = `false`)")
          @QueryParam("username")
          String userName,
      @Parameter(description = "Remove All tokens of the user. (Default = `false`)")
          @QueryParam("removeAll")
          @DefaultValue("false")
          boolean removeAll,
      @Parameter(description = WAIT_FOR_PROPAGATION_DESCRIPTION)
          @QueryParam("waitForPropagation")
          @DefaultValue("false")
          boolean waitForPropagation,
      @Valid RevokePersonalTokenRequest request) {
    if (!CommonUtil.nullOrEmpty(userName)) {
      authorizer.authorizeAdmin(securityContext);
    } else {
      userName = securityContext.getUserPrincipal().getName();
    }
    User user = repository.getByName(null, userName, getFields("id"), Include.NON_DELETED, false);
    if (removeAll) {
      tokenRepository.revokeAllPersonalAccessTokens(user.getName(), user.getId());
    } else {
      tokenRepository.revokePersonalAccessTokens(
          user.getName(), user.getId(), request.getTokenIds());
    }
    if (waitForPropagation) {
      Credentials.awaitPropagation();
    }
    List<TokenInterface> tokens =
        tokenRepository.findByUserIdAndType(user.getId(), TokenType.PERSONAL_ACCESS_TOKEN.value());
    return Response.status(Response.Status.OK).entity(new ResultList<>(tokens)).build();
  }

  @GET
  @Path("/security/sessions")
  @IdentityEndpoint
  @Operation(
      operationId = "listActiveSessions",
      summary = "List the current user's active sessions",
      description =
          "List the signed-in sessions of the calling user with device and location details. "
              + "Only logins that create a server-side session (basic, LDAP, SAML and confidential "
              + "OIDC) are listed.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Active sessions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActiveSessionList.class)))
      })
  public Response listActiveSessions(
      @Context SecurityContext securityContext, @Context HttpServletRequest httpServletRequest) {
    return Response.ok(activeSessionsOf(securityContext, httpServletRequest)).build();
  }

  @DELETE
  @Path("/security/sessions/{handle}")
  @IdentityEndpoint
  @Operation(
      operationId = "revokeActiveSession",
      summary = "Revoke one of the current user's sessions",
      description = "Sign out one session of the calling user. Returns the remaining sessions.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Remaining active sessions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActiveSessionList.class))),
        @ApiResponse(responseCode = "404", description = "Session not found")
      })
  public Response revokeActiveSession(
      @Context SecurityContext securityContext,
      @Context HttpServletRequest httpServletRequest,
      @Parameter(description = "Id of the session to revoke, as listed") @PathParam("handle")
          String handle) {
    SessionService sessionService = sessionServiceOf(httpServletRequest);
    boolean isRevoked =
        sessionService != null
            && sessionService.revokeUserSession(currentUserId(securityContext), handle);
    if (!isRevoked) {
      throw EntityNotFoundException.byMessage("Session not found");
    }
    return Response.ok(activeSessionsOf(securityContext, httpServletRequest)).build();
  }

  @DELETE
  @Path("/security/sessions")
  @IdentityEndpoint
  @Operation(
      operationId = "revokeActiveSessions",
      summary = "Sign out the current user's other sessions",
      description =
          "Sign out every session of the calling user, keeping the session that made this "
              + "request unless `exceptCurrent` is false. A caller with no session (a personal "
              + "access token, a bot token, or a public-client OIDC token) has nothing to keep, "
              + "so every session is signed out. Returns the remaining sessions.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Remaining active sessions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActiveSessionList.class)))
      })
  public Response revokeActiveSessions(
      @Context SecurityContext securityContext,
      @Context HttpServletRequest httpServletRequest,
      @Parameter(description = "Keep the session that made this request. (Default = `true`)")
          @QueryParam("exceptCurrent")
          @DefaultValue("true")
          boolean exceptCurrent) {
    SessionService sessionService = sessionServiceOf(httpServletRequest);
    if (sessionService != null) {
      String keepSessionId = exceptCurrent ? currentSessionIdOf(httpServletRequest) : null;
      sessionService.revokeOtherSessions(currentUserId(securityContext), keepSessionId);
    }
    return Response.ok(activeSessionsOf(securityContext, httpServletRequest)).build();
  }

  private ResultList<ActiveSession> activeSessionsOf(
      SecurityContext securityContext, HttpServletRequest httpServletRequest) {
    SessionService sessionService = sessionServiceOf(httpServletRequest);
    String currentSessionId = currentSessionIdOf(httpServletRequest);
    List<ActiveSession> sessions =
        sessionService == null
            ? List.of()
            : sessionService.listActiveSessions(currentUserId(securityContext)).stream()
                .map(session -> session.toActiveSession(currentSessionId))
                .sorted(Comparator.comparing(ActiveSession::getCurrent).reversed())
                .toList();
    return new ResultList<>(sessions);
  }

  private String currentUserId(SecurityContext securityContext) {
    String userName = securityContext.getUserPrincipal().getName();
    return repository
        .getByName(null, userName, getFields("id"), Include.NON_DELETED, true)
        .getId()
        .toString();
  }

  private static SessionService sessionServiceOf(HttpServletRequest httpServletRequest) {
    return AuthServeletHandlerRegistry.getSessionService(httpServletRequest.getServletContext());
  }

  /**
   * The session the verified bearer token is bound to, which is what JwtFilter authenticated; the
   * cookie is only a fallback, so a stale cookie from another session can never make the caller sign
   * out its own session.
   */
  private static String currentSessionIdOf(HttpServletRequest httpServletRequest) {
    return Optional.ofNullable(sessionIdOfBearerToken(httpServletRequest))
        .or(() -> SessionCookieUtil.getSessionId(httpServletRequest))
        .orElse(null);
  }

  private static String sessionIdOfBearerToken(HttpServletRequest httpServletRequest) {
    String authorization = httpServletRequest.getHeader(JwtFilter.AUTHORIZATION_HEADER);
    return CommonUtil.nullOrEmpty(authorization)
        ? null
        : JWTTokenGenerator.sessionIdOf(JwtFilter.extractToken(authorization));
  }

  @PUT
  @Path("/security/token")
  @IdentityEndpoint
  @Operation(
      operationId = "createPersonalAccessToken",
      summary = "Provide access token to User",
      description = "Provide access token to User",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The user ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = PersonalAccessToken.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createAccessToken(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreatePersonalToken tokenRequest) {
    limits.enforceLimits(
        securityContext,
        getResourceContext(),
        new OperationContext(entityType, MetadataOperation.GENERATE_TOKEN));
    String userName = securityContext.getUserPrincipal().getName();
    User user =
        repository.getByName(
            null, userName, getFields("roles,email,isBot"), Include.NON_DELETED, false);
    if (user.getIsBot() == null || Boolean.FALSE.equals(user.getIsBot())) {
      // Create Personal Access Token
      JWTAuthMechanism authMechanism =
          JWTTokenGenerator.getInstance()
              .getJwtAuthMechanism(
                  userName,
                  getRoleListFromUser(user),
                  user.getIsAdmin(),
                  user.getEmail(),
                  false,
                  ServiceTokenType.PERSONAL_ACCESS,
                  getExpiryDate(tokenRequest.getJWTTokenExpiry()),
                  null);
      PersonalAccessToken personalAccessToken =
          TokenUtil.getPersonalAccessToken(tokenRequest, user, authMechanism);
      tokenRepository.insertPersonalAccessToken(user.getName(), personalAccessToken);
      return Response.status(Response.Status.OK).entity(personalAccessToken).build();
    }
    throw new CustomExceptionMessage(
        BAD_REQUEST, "NO_PERSONAL_TOKEN_FOR_BOTS", "Bots cannot have a Personal Access Token.");
  }

  @GET
  @Path("/documentation/csv")
  @Valid
  @Operation(
      operationId = "getCsvDocumentation",
      summary = "Get CSV documentation for user import/export")
  public String getUserCsvDocumentation(@Context SecurityContext securityContext) {
    return JsonUtils.pojoToJson(UserCsv.DOCUMENTATION);
  }

  @GET
  @Path("/exportAsync")
  @Produces(MediaType.APPLICATION_JSON)
  @Valid
  @Operation(
      operationId = "exportUsers",
      summary = "Export users in a team in CSV format",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported csv with user information",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CSVExportResponse.class)))
      })
  public Response exportUsersCsvAsync(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Name of the team to under which the users are imported to",
              required = true,
              schema = @Schema(type = "string"))
          @QueryParam("team")
          String team) {
    return exportCsvInternalAsync(securityContext, team, false);
  }

  @GET
  @Path("/export")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportUsers",
      summary = "Export users in a team in CSV format",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported csv with user information",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = String.class)))
      })
  public String exportUsersCsv(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Name of the team to under which the users are imported to",
              required = true,
              schema = @Schema(type = "string"))
          @QueryParam("team")
          String team)
      throws IOException {
    return exportCsvInternal(securityContext, team, false);
  }

  @PUT
  @Path("/import")
  @IdentityEndpoint
  @Consumes(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "importTeams",
      summary = "Import from CSV to create, and update teams.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CsvImportResult.class)))
      })
  public CsvImportResult importCsv(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Name of the team to under which the users are imported to",
              required = true,
              schema = @Schema(type = "string"))
          @QueryParam("team")
          String team,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun,
      String csv)
      throws IOException {
    return importCsvInternal(uriInfo, securityContext, team, csv, dryRun, false);
  }

  @PUT
  @Path("/importAsync")
  @IdentityEndpoint
  @Consumes(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "importTeamsAsync",
      summary = "Import from CSV to create, and update teams asynchronously.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CsvImportResult.class)))
      })
  public Response importCsvAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Name of the team to under which the users are imported to",
              required = true,
              schema = @Schema(type = "string"))
          @QueryParam("team")
          String team,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun,
      String csv) {
    return importCsvInternalAsync(uriInfo, securityContext, team, csv, dryRun, false);
  }

  public void validateEmailAlreadyExists(String email) {
    if (repository.checkEmailAlreadyExists(email)) {
      throw new CustomExceptionMessage(
          BAD_REQUEST, "EMAIL_EXISTS", "User with Email Already Exists");
    }
  }

  private Response createOrUpdateBotUser(
      User user, CreateUser create, UriInfo uriInfo, SecurityContext securityContext) {
    User original = retrieveBotUser(user, uriInfo);
    String botName = create.getBotName();
    EntityInterface<?> bot = retrieveBot(botName);
    // check if the bot user exists
    if (original != null
        && (original.getIsBot() == null || Boolean.FALSE.equals(original.getIsBot()))) {
      throw new IllegalArgumentException(
          String.format("User [%s] already exists.", original.getName()));
    } else if (!botHasRelationshipWithUser(bot, original)
        && original != null
        && userHasRelationshipWithAnyBot(original, bot)) {
      // throw an exception if user already has a relationship with a bot
      List<CollectionDAO.EntityRelationshipRecord> userBotRelationship =
          retrieveBotRelationshipsFor(original);
      bot =
          Entity.getEntityRepository(Entity.BOT)
              .get(
                  null,
                  userBotRelationship.stream().findFirst().orElseThrow().getId(),
                  Fields.EMPTY_FIELDS);
      throw new IllegalArgumentException(
          CatalogExceptionMessage.userAlreadyBot(user.getName(), bot.getName()));
    }
    // TODO: review this flow on https://github.com/open-metadata/OpenMetadata/issues/8321
    if (original != null) {
      EntityMaskerFactory.getEntityMasker()
          .unmaskAuthenticationMechanism(
              user.getName(),
              create.getAuthenticationMechanism(),
              original.getAuthenticationMechanism());
      user.setRoles(original.getRoles());
    }
    addAuthMechanismToBot(user, create, uriInfo);
    addRolesToBot(user, uriInfo);
    PutResponse<User> response =
        repository.createOrUpdate(uriInfo, user, securityContext.getUserPrincipal().getName());
    decryptOrNullify(securityContext, response.getEntity());
    return response.toResponse();
  }

  private EntityInterface<?> retrieveBot(String botName) {
    try {
      return Entity.getEntityRepository(Entity.BOT).getByName(null, botName, Fields.EMPTY_FIELDS);
    } catch (Exception e) {
      return null;
    }
  }

  private boolean userHasRelationshipWithAnyBot(User user, EntityInterface<?> botUser) {
    List<CollectionDAO.EntityRelationshipRecord> userBotRelationship =
        retrieveBotRelationshipsFor(user);
    return !userBotRelationship.isEmpty()
        && (botUser == null
            || (userBotRelationship.stream()
                .anyMatch(relationship -> !relationship.getId().equals(botUser.getId()))));
  }

  private List<CollectionDAO.EntityRelationshipRecord> retrieveBotRelationshipsFor(User user) {
    return repository.findFromRecords(user.getId(), Entity.USER, Relationship.CONTAINS, Entity.BOT);
  }

  private boolean botHasRelationshipWithUser(EntityInterface<?> bot, User user) {
    if (bot == null || user == null) {
      return false;
    }
    List<CollectionDAO.EntityRelationshipRecord> botUserRelationships =
        retrieveBotRelationshipsFor(bot);
    return !botUserRelationships.isEmpty()
        && botUserRelationships.get(0).getId().equals(user.getId());
  }

  private List<CollectionDAO.EntityRelationshipRecord> retrieveBotRelationshipsFor(
      EntityInterface<?> bot) {
    return repository.findToRecords(bot.getId(), Entity.BOT, Relationship.CONTAINS, Entity.USER);
  }

  private void addAuthMechanismToBot(User user, @Valid CreateUser create, UriInfo uriInfo) {
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      throw new IllegalArgumentException(
          "Authentication mechanism change is only supported for bot users");
    }
    AuthenticationMechanism authMechanism = create.getAuthenticationMechanism();
    User original = retrieveBotUser(user, uriInfo);
    if (original == null || !hasAJWTAuthMechanism(user, original.getAuthenticationMechanism())) {
      JWTAuthMechanism jwtAuthMechanism =
          JsonUtils.convertValue(authMechanism.getConfig(), JWTAuthMechanism.class);
      authMechanism.setConfig(
          jwtTokenGenerator.generateJWTToken(user, jwtAuthMechanism.getJWTTokenExpiry()));
    } else {
      authMechanism = original.getAuthenticationMechanism();
    }
    user.setAuthenticationMechanism(authMechanism);
  }

  private void addRolesToBot(User user, UriInfo uriInfo) {
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      throw new IllegalArgumentException("Bot roles are only supported for bot users");
    }
    User original = retrieveBotUser(user, uriInfo);
    ArrayList<EntityReference> defaultBotRoles = getDefaultBotRoles(user);
    // Keep the incoming roles of the created user
    if (!nullOrEmpty(user.getRoles())) {
      defaultBotRoles.addAll(user.getRoles());
    }
    // If user existed, merge roles
    if (original != null && !nullOrEmpty(original.getRoles())) {
      defaultBotRoles.addAll(original.getRoles());
    }
    user.setRoles(defaultBotRoles);
  }

  private ArrayList<EntityReference> getDefaultBotRoles(User user) {
    ArrayList<EntityReference> defaultBotRoles = new ArrayList<>();
    EntityReference defaultBotRole =
        roleRepository.getReferenceByName(DEFAULT_BOT_ROLE, Include.NON_DELETED);
    defaultBotRoles.add(defaultBotRole);

    if (!nullOrEmpty(user.getDomains())) {
      EntityReference domainOnlyAccessRole =
          roleRepository.getReferenceByName(DOMAIN_ONLY_ACCESS_ROLE, Include.NON_DELETED);
      defaultBotRoles.add(domainOnlyAccessRole);
    }
    return defaultBotRoles;
  }

  @Nullable
  private User retrieveBotUser(User user, UriInfo uriInfo) {
    User original;
    try {
      original =
          repository.getByName(
              uriInfo, user.getFullyQualifiedName(), repository.getFieldsWithUserAuth("*"));
    } catch (EntityNotFoundException exc) {
      LOG.debug("User not found when adding auth mechanism for: [{}]", user.getName());
      original = null;
    }
    return original;
  }

  private void addAuthMechanismToUser(User user, @Valid CreateUser create) {
    if (!create.getPassword().equals(create.getConfirmPassword())) {
      throw new IllegalArgumentException("Password and Confirm Password should be same.");
    }
    PasswordUtil.validatePassword(create.getPassword());
    String newHashedPwd =
        BCrypt.withDefaults().hashToString(12, create.getPassword().toCharArray());
    BasicAuthMechanism newAuthForUser = new BasicAuthMechanism().withPassword(newHashedPwd);
    user.setAuthenticationMechanism(
        new AuthenticationMechanism().withAuthType(BASIC).withConfig(newAuthForUser));
  }

  private boolean hasAJWTAuthMechanism(User user, AuthenticationMechanism authMechanism) {
    if (authMechanism != null && JWT.equals(authMechanism.getAuthType())) {
      SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
      secretsManager.decryptAuthenticationMechanism(user.getName(), authMechanism);
      JWTAuthMechanism jwtAuthMechanism =
          JsonUtils.convertValue(authMechanism.getConfig(), JWTAuthMechanism.class);
      return jwtAuthMechanism != null
          && jwtAuthMechanism.getJWTToken() != null
          && !Objects.equals(jwtAuthMechanism.getJWTToken(), NULL_SECRET_STRING)
          && !StringUtils.EMPTY.equals(jwtAuthMechanism.getJWTToken());
    }
    return false;
  }

  private boolean isValidAuthenticationMechanism(CreateUser create) {
    if (create.getAuthenticationMechanism() == null) {
      return false;
    }
    if (create.getAuthenticationMechanism().getConfig() != null
        && create.getAuthenticationMechanism().getAuthType() != null) {
      return true;
    }
    throw new IllegalArgumentException(
        String.format(
            "Incomplete authentication mechanism parameters for bot user: [%s]", create.getName()));
  }

  private Response withSecretsRedacted(Response response) {
    return withRedactedEntity(response, UserResource::redacted);
  }

  /** A user as a response shows it: no person's mechanism, and profile webhook secrets masked. */
  private static User redacted(User user) {
    return ProfileWebhookSecrets.mask(withoutPersonsAuthenticationMechanism(user));
  }

  /**
   * A person's mechanism holds their password hash, which no response needs. A bot's is left as it
   * is, for the callers that handle bot tokens to decide on.
   * ADR:2026-10-30-a-users-authentication-mechanism-never-leaves-in-a-response-or-change-event
   */
  private static User withoutPersonsAuthenticationMechanism(User user) {
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      user.setAuthenticationMechanism(null);
    }
    return user;
  }

  private void decryptOrNullify(SecurityContext securityContext, User user) {
    SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    withoutPersonsAuthenticationMechanism(user);
    if (Boolean.TRUE.equals(user.getIsBot()) && user.getAuthenticationMechanism() != null) {
      try {
        authorizer.authorize(
            securityContext,
            new OperationContext(entityType, MetadataOperation.VIEW_ALL),
            getResourceContextById(user.getId()));
      } catch (AuthorizationException e) {
        user.getAuthenticationMechanism().setConfig(null);
      }
      secretsManager.decryptAuthenticationMechanism(
          user.getName(), user.getAuthenticationMechanism());
      if (authorizer.shouldMaskPasswords(securityContext)) {
        EntityMaskerFactory.getEntityMasker()
            .maskAuthenticationMechanism(user.getName(), user.getAuthenticationMechanism());
      }
    }

    // Remove mails for non-admin users
    PIIMasker.maskUser(authorizer, securityContext, user);
    ProfileWebhookSecrets.mask(user);
  }

  private CatalogSecurityContext createSecurityContext(String userName, String email) {
    CatalogPrincipal catalogPrincipal = new CatalogPrincipal(userName, email);
    return new CatalogSecurityContext(
        catalogPrincipal, "https", SecurityContext.BASIC_AUTH, new HashSet<>());
  }

  @Override
  protected List<ReferenceListField<User>> viewFilteredReferenceFields() {
    return List.of(
        new ReferenceListField<>("owns", User::getOwns, User::setOwns),
        new ReferenceListField<>("follows", User::getFollows, User::setFollows));
  }
}
