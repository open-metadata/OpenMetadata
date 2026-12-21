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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.listOrEmptyMutable;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.csv.CsvUtil.addEntityReferences;
import static org.openmetadata.csv.CsvUtil.addField;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.schema.utils.EntityInterfaceUtil.quoteName;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.ROLE;
import static org.openmetadata.service.Entity.TEAM;
import static org.openmetadata.service.Entity.TEST_CASE_RESOLUTION_STATUS;
import static org.openmetadata.service.Entity.USER;
import static org.openmetadata.service.Entity.getEntityTimeSeriesRepository;
import static org.openmetadata.service.util.EntityUtil.objectMatch;

import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.TokenType;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.type.csv.CsvErrorType;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.CollectionDAO.UserDAO;
import org.openmetadata.service.resources.feeds.FeedUtil;
import org.openmetadata.service.resources.teams.UserResource;
import org.openmetadata.service.search.DefaultInheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldQuery;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldResult;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.security.AuthServeletHandlerRegistry;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.auth.BotTokenCache;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.auth.UserActivityTracker;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.session.SessionService;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.UserUtil;

@Slf4j
public class UserRepository extends EntityRepository<User> {
  private static final int MAX_TASK_CLEANUP_RETRIES = 3;
  private static final long INITIAL_TASK_CLEANUP_RETRY_DELAY_MILLIS = 100L;
  private static final long MAX_TASK_CLEANUP_RETRY_DELAY_MILLIS = 1000L;
  private static final IntervalFunction TASK_CLEANUP_RETRY_INTERVAL_FUNCTION =
      attempt -> {
        long retryDelayMillis =
            INITIAL_TASK_CLEANUP_RETRY_DELAY_MILLIS << Math.max(0, (int) attempt - 1);
        return Math.min(retryDelayMillis, MAX_TASK_CLEANUP_RETRY_DELAY_MILLIS);
      };
  private static final RetryConfig TASK_CLEANUP_RETRY_CONFIG =
      RetryConfig.custom()
          .maxAttempts(MAX_TASK_CLEANUP_RETRIES)
          .intervalFunction(TASK_CLEANUP_RETRY_INTERVAL_FUNCTION)
          .retryOnException(UserRepository::isTransientDeadlock)
          .build();
  static final String ROLES_FIELD = "roles";
  static final String TEAMS_FIELD = "teams";
  public static final String AUTH_MECHANISM_FIELD = "authenticationMechanism";
  public static final String ALLOW_IMPERSONATION_FIELD = "allowImpersonation";
  private static final String DEFAULT_PERSONA_FIELD = "defaultPersona";
  private static final String FIELD_EXTERNAL_ID = "externalId";
  private static final String FIELD_SCIM_USER_NAME = "scimUserName";
  // lastLoginTime and lastActivityTime are loaded so a PATCH or a soft delete writes them back
  // instead of clearing them; a PUT keeps them in UserUpdater.
  static final String USER_PATCH_FIELDS =
      "profile,roles,teams,authenticationMechanism,isEmailVerified,personas,defaultPersona,domains,personaPreferences,lastLoginTime,lastActivityTime";
  static final String USER_UPDATE_FIELDS =
      "profile,roles,teams,authenticationMechanism,isEmailVerified,personas,defaultPersona,domains,personaPreferences,lastLoginTime,lastActivityTime";
  private static final String OWNS_ENTITY_TYPE_PARAM = "ownsEntityType";
  private static final String DIRECT_OWNS_ONLY_PARAM = "directOwnsOnly";
  private volatile EntityReference organization;
  private InheritedFieldEntitySearch inheritedFieldEntitySearch;
  private final UserPreferencesRepository userPreferencesRepository =
      new UserPreferencesRepository();

  public UserRepository() {
    super(
        UserResource.COLLECTION_PATH,
        USER,
        User.class,
        Entity.getCollectionDAO().userDAO(),
        USER_PATCH_FIELDS,
        USER_UPDATE_FIELDS);
    this.quoteFqn = true;
    supportsSearch = true;

    // Register bulk field fetchers for User-specific fields
    this.fieldFetchers.put("teams", this::fetchAndSetTeams);
    this.fieldFetchers.put("roles", this::fetchAndSetRoles);
    this.fieldFetchers.put("owns", this::fetchAndSetOwns);
    this.fieldFetchers.put("follows", this::fetchAndSetFollows);
    this.fieldFetchers.put("personas", this::fetchAndSetPersonas);
    this.fieldFetchers.put("defaultPersona", this::fetchAndSetDefaultPersona);
    this.fieldFetchers.put("inheritedPersonas", this::fetchAndSetInheritedPersonas);
    this.fieldFetchers.put("domains", this::fetchAndSetDomains);

    if (searchRepository != null) {
      inheritedFieldEntitySearch = new DefaultInheritedFieldEntitySearch(searchRepository);
    }
  }

  private EntityReference getOrganization() {
    if (organization == null) {
      organization = Entity.getEntityReferenceByName(TEAM, Entity.ORGANIZATION_NAME, Include.ALL);
    }
    return organization;
  }

  // with the introduction of fqnHash we added case sensitivity to all the entities
  // however usernames , emails cannot be case-sensitive
  @Override
  public void setFullyQualifiedName(User user) {
    user.setFullyQualifiedName(quoteName(user.getName().toLowerCase()));
  }

  public final Fields getFieldsWithUserAuth(String fields) {
    Set<String> tempFields = getAllowedFieldsCopy();
    if (fields != null && fields.equals("*")) {
      tempFields.add(AUTH_MECHANISM_FIELD);
      return new Fields(tempFields);
    }
    return new Fields(tempFields, fields);
  }

  @Override
  public User getByName(UriInfo uriInfo, String name, Fields fields) {
    return super.getByName(uriInfo, EntityInterfaceUtil.quoteName(name), fields);
  }

  private List<EntityReference> getDomains(UUID teamId) {
    // Team does not have domain. 'domains' is the field for user as team can belong to multiple
    // domains
    return findFrom(teamId, USER, Relationship.HAS, Entity.DOMAIN);
  }

  @Override
  protected void storeDomains(User entity, List<EntityReference> exclude) {
    for (EntityReference domainRef : listOrEmpty(entity.getDomains())) {
      // Add relationship domain --- has ---> entity
      LOG.info(
          "Adding domain {} for user {}:{}",
          domainRef.getFullyQualifiedName(),
          entityType,
          entity.getId());
      addRelationship(
          domainRef.getId(), entity.getId(), Entity.DOMAIN, entityType, Relationship.HAS);
    }
  }

  public User getByEmail(UriInfo uriInfo, String email, Fields fields) {
    String userString = daoCollection.userDAO().findUserByEmail(email);
    if (userString == null) {
      throw EntityNotFoundException.byMessage(CatalogExceptionMessage.entityNotFound(USER, email));
    }
    User user = JsonUtils.readValue(userString, User.class);
    setFieldsInternal(user, fields);
    setInheritedFields(user, fields);
    // Clone the entity
    User entityClone = JsonUtils.deepCopy(user, User.class);
    clearFieldsInternal(entityClone, fields);
    return withHref(uriInfo, entityClone);
  }

  public User getUserByNameAndEmail(UriInfo uriInfo, String name, String email, Fields fields) {
    String userString = daoCollection.userDAO().findUserByNameAndEmail(name, email);
    if (userString == null) {
      throw EntityNotFoundException.byMessage(CatalogExceptionMessage.entityNotFound(USER, email));
    }
    User user = JsonUtils.readValue(userString, User.class);
    setFieldsInternal(user, fields);
    setInheritedFields(user, fields);
    // Clone the entity
    User entityClone = JsonUtils.deepCopy(user, User.class);
    clearFieldsInternal(entityClone, fields);
    return withHref(uriInfo, entityClone);
  }

  /** Ensures that the default roles are added for POST, PUT and PATCH operations. */
  @Override
  public void prepare(User user, boolean update) {
    validateTeams(user);
    if (!update) {
      validateGroupTeams(user.getTeams());
    }
    validateRoles(user.getRoles());
  }

  @Override
  public void restorePatchAttributes(User original, User updated) {
    // Patch can't make changes to following fields. Ignore the changes
    super.restorePatchAttributes(original, updated);
    updated
        .withInheritedRoles(original.getInheritedRoles())
        .withInheritedPersonas(original.getInheritedPersonas())
        .withAuthenticationMechanism(original.getAuthenticationMechanism());
  }

  private List<EntityReference> getInheritedRoles(User user) {
    if (Boolean.TRUE.equals(user.getIsBot())) {
      return Collections.emptyList(); // No inherited roles for bots
    }
    return SubjectContext.getRolesForTeams(getTeams(user));
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("roles", "teams", "inheritedRoles", "inheritedPersonas", "defaultPersona");
  }

  @Override
  public void storeEntity(User user, boolean update) {
    SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    if (secretsManager != null && Boolean.TRUE.equals(user.getIsBot())) {
      secretsManager.encryptAuthenticationMechanism(
          user.getName(), user.getAuthenticationMechanism());
    }

    store(user, update);
  }

  @Override
  public void storeEntities(List<User> entities) {
    List<String> fqns = new ArrayList<>(entities.size());
    List<String> jsons = new ArrayList<>(entities.size());

    for (User user : entities) {
      SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
      if (secretsManager != null && Boolean.TRUE.equals(user.getIsBot())) {
        secretsManager.encryptAuthenticationMechanism(
            user.getName(), user.getAuthenticationMechanism());
      }

      fqns.add(user.getFullyQualifiedName());
      jsons.add(serializeForStorage(user));
    }

    dao.insertMany(dao.getTableName(), dao.getNameHashColumn(), fqns, jsons);
  }

  public void updateUserLastLoginTime(User orginalUser, long lastLoginTime) {
    User updatedUser = JsonUtils.deepCopy(orginalUser, User.class);
    JsonPatch patch =
        JsonUtils.getJsonPatch(orginalUser, updatedUser.withLastLoginTime(lastLoginTime));
    UserRepository userRepository = (UserRepository) Entity.getEntityRepository(USER);
    userRepository.patch(null, orginalUser.getId(), orginalUser.getUpdatedBy(), patch);

    // Update lastActivityTime immediately on login for metrics visibility
    // This ensures user metrics show activity right after login
    if (!orginalUser.getIsBot()) {
      // Track in the batch system for ongoing updates
      UserActivityTracker.getInstance().trackActivity(orginalUser.getName());
      // Also update immediately in DB for instant visibility
      updateUserLastActivityTime(orginalUser.getName(), lastLoginTime);
    }
  }

  @Transaction
  public void updateUserLastActivityTime(String userName, long lastActivityTime) {
    // Direct SQL update to minimize DB load - single query
    // Updates only the lastActivityTime field in the JSON using JSON_SET
    // This method is used for immediate updates (e.g., in tests)
    // For production use, UserActivityTracker should be used for batch updates
    String fqn = quoteName(userName.toLowerCase());

    LOG.debug(
        "Updating lastActivityTime for user: {} (fqn: {}) to: {}", userName, fqn, lastActivityTime);

    // Use the custom DAO method for optimized update
    // Note: @BindFQN will automatically hash the fqn, so we don't pre-hash it
    daoCollection.userDAO().updateLastActivityTime(fqn, lastActivityTime);
  }

  @Transaction
  public void updateUsersLastActivityTimeBatch(Map<String, Long> userActivityMap) {
    if (userActivityMap.isEmpty()) {
      return;
    }

    // Bulk update all users' activity times in a single query
    // This is much more efficient than individual updates
    UserDAO userDAO = daoCollection.userDAO();

    // Build the CASE statement and collect nameHashes
    StringBuilder caseBuilder = new StringBuilder();
    List<String> nameHashes = new ArrayList<>();

    for (Map.Entry<String, Long> entry : userActivityMap.entrySet()) {
      // User FQNs are stored with quoteName applied, so we must match that format
      String fqn = quoteName(entry.getKey().toLowerCase());
      String fqnHash = FullyQualifiedName.buildHash(fqn);

      nameHashes.add(fqnHash);
      caseBuilder
          .append("WHEN '")
          .append(fqnHash)
          .append("' THEN ")
          .append(entry.getValue())
          .append(" ");
    }

    if (!nameHashes.isEmpty()) {
      String caseStatements = caseBuilder.toString();
      userDAO.updateLastActivityTimeBulk(caseStatements, nameHashes);
    }
  }

  /**
   * Used during CSV import to clear relationships before re-establishing them.
   * Only clears relationships that ARE in the CSV and will be re-added by storeRelationships().
   * Relationships NOT in CSV (e.g., personas) are preserved to avoid data loss.
   */
  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<User> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(User::getId).toList();
    deleteFromMany(ids, Entity.USER, Relationship.HAS, Entity.ROLE);
    deleteToMany(ids, Entity.USER, Relationship.HAS, Entity.TEAM);
  }

  @Override
  public void storeRelationships(User user) {
    assignRoles(user, user.getRoles());
    assignTeams(user, user.getTeams());
    assignDefaultPersona(user, user.getDefaultPersona());
    assignPersonas(user, user.getPersonas());
    user.setInheritedRoles(getInheritedRoles(user));
    user.setInheritedPersonas(getInheritedPersonas(user));
  }

  @Override
  public void setInheritedFields(User user, Fields fields) {
    // If user does not have domain, then inherit it from parent Team
    // TODO have default team when a user belongs to multiple teams
    if (fields.contains(FIELD_DOMAINS)) {
      Set<EntityReference> combinedParent = new TreeSet<>(EntityUtil.compareEntityReferenceById);
      List<EntityReference> teams =
          !fields.contains(TEAMS_FIELD) ? getTeams(user) : user.getTeams();
      if (!nullOrEmpty(teams)) {
        for (EntityReference team : teams) {
          Team parent = Entity.getEntity(TEAM, team.getId(), "domains", ALL);
          combinedParent.addAll(parent.getDomains());
        }
      }
      user.setDomains(
          EntityUtil.mergedInheritedEntityRefs(
              user.getDomains(), combinedParent.stream().toList()));
    }
  }

  /**
   * The update response is returned without a re-read, so resolve the persona fields it carries
   * the way the next read will: after a team change, or with the {@code inherited} mark that
   * prepare() drops. This runs once the update, session consolidation included, is done, so the
   * updater never sees these values. Neither field is stored in the entity JSON.
   */
  @Override
  protected void postUpdate(User original, User updated) {
    resolveResponsePersonas(updated);
    super.postUpdate(original, updated);
  }

  /** An update that sends back the team default changes nothing, but its response needs the mark. */
  @Override
  protected void postUnchangedUpdate(User updated) {
    resolveResponsePersonas(updated);
  }

  private void resolveResponsePersonas(User updated) {
    boolean carriesPersonas =
        updated.getDefaultPersona() != null || updated.getInheritedPersonas() != null;
    if (carriesPersonas) {
      List<EntityReference> inheritedPersonas = getInheritedPersonas(updated);
      updated.setInheritedPersonas(inheritedPersonas);
      updated.setDefaultPersona(getDefaultPersona(updated, inheritedPersonas));
    }
  }

  @Override
  public EntityRepository<User>.EntityUpdater getUpdater(
      User original, User updated, Operation operation, ChangeSource changeSource) {
    return new UserUpdater(original, updated, operation);
  }

  @Override
  public void setFields(User user, Fields fields, RelationIncludes relationIncludes) {
    user.setTeams(fields.contains(TEAMS_FIELD) ? getTeams(user) : user.getTeams());
    user.setOwns(fields.contains("owns") ? getOwns(user) : user.getOwns());
    user.setFollows(fields.contains("follows") ? getFollows(user) : user.getFollows());
    user.setRoles(fields.contains(ROLES_FIELD) ? getRoles(user) : user.getRoles());
    user.setPersonas(fields.contains("personas") ? getPersonas(user) : user.getPersonas());
    List<EntityReference> inheritedPersonas =
        fields.contains("personas") ? getInheritedPersonas(user) : null;
    user.setDefaultPersona(
        fields.contains("defaultPersona")
            ? getDefaultPersona(user, inheritedPersonas)
            : user.getDefaultPersona());
    user.withInheritedRoles(
        fields.contains(ROLES_FIELD) ? getInheritedRoles(user) : user.getInheritedRoles());
    user.setInheritedPersonas(
        fields.contains("personas") ? inheritedPersonas : user.getInheritedPersonas());
    user.setDomains(fields.contains("domains") ? getDomains(user.getId()) : user.getDomains());
  }

  @Override
  public void clearFields(User user, Fields fields) {
    user.setProfile(fields.contains("profile") ? user.getProfile() : null);
    user.setTeams(fields.contains(TEAMS_FIELD) ? user.getTeams() : null);
    user.setOwns(fields.contains("owns") ? user.getOwns() : null);
    user.setFollows(fields.contains("follows") ? user.getFollows() : null);
    user.setRoles(fields.contains(ROLES_FIELD) ? user.getRoles() : null);
    user.setAuthenticationMechanism(
        fields.contains(AUTH_MECHANISM_FIELD) ? user.getAuthenticationMechanism() : null);
    user.withInheritedRoles(fields.contains(ROLES_FIELD) ? user.getInheritedRoles() : null);
    user.setLastActivityTime(
        fields.contains("lastActivityTime") ? user.getLastActivityTime() : null);
    user.setLastLoginTime(fields.contains("lastLoginTime") ? user.getLastLoginTime() : null);
    user.setPersonas(fields.contains("personas") ? user.getPersonas() : null);
    user.setDefaultPersona(fields.contains("defaultPersona") ? user.getDefaultPersona() : null);
    user.setInheritedPersonas(fields.contains("personas") ? user.getInheritedPersonas() : null);
    user.setDomains(fields.contains("domains") ? user.getDomains() : null);
  }

  @Override
  public String exportToCsv(String importingTeam, String user, boolean recursive)
      throws IOException {
    Team team = daoCollection.teamDAO().findEntityByName(importingTeam);
    return new UserCsv(team, user).exportCsv();
  }

  @Override
  public String exportToCsv(
      String importingTeam, String user, boolean recursive, CsvExportProgressCallback callback)
      throws IOException {
    return exportToCsv(importingTeam, user, recursive);
  }

  @Override
  public CsvImportResult importFromCsv(
      String importingTeam, String csv, boolean dryRun, String user, boolean recursive)
      throws IOException {
    Team team = daoCollection.teamDAO().findEntityByName(importingTeam);
    UserCsv userCsv = new UserCsv(team, user);
    return userCsv.importCsv(csv, dryRun);
  }

  @Override
  public CsvImportResult importFromCsv(
      String importingTeam,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      CsvImportProgressCallback callback)
      throws IOException {
    Team team = daoCollection.teamDAO().findEntityByName(importingTeam);
    UserCsv userCsv = new UserCsv(team, user);
    return userCsv.importCsv(csv, dryRun);
  }

  @Override
  public boolean supportsBulkImportVersioning() {
    // User bulk imports don't version a parent entity - they import users TO a team
    // The 'name' parameter in importFromCsv is the team name, not a user entity name
    return false;
  }

  /**
   * Members of a team hold the team's defaultRoles as inherited roles and are governed by its
   * policies, so joining a team that is not open to everyone grants privileges the same way naming
   * a role does, and leaving one sheds them, deny rules included, the way dropping a role does.
   * Only the teams that change are looked up. Every user belongs to the organization, which is
   * never left. A null {@code currentUser} is a user being created.
   */
  public boolean changesClosedTeamMembership(User currentUser, List<UUID> requestedTeamIds) {
    Set<UUID> currentTeamIds =
        currentUser == null ? Set.of() : teamIds(listOrEmpty(currentUser.getTeams()));
    Set<UUID> requested = new HashSet<>(listOrEmpty(requestedTeamIds));
    Stream<UUID> joined = requested.stream().filter(teamId -> !currentTeamIds.contains(teamId));
    Stream<UUID> left =
        currentTeamIds.stream()
            .filter(teamId -> !requested.contains(teamId) && !isOrganization(teamId));
    return Stream.concat(joined, left).anyMatch(this::isClosedTeam);
  }

  private boolean isClosedTeam(UUID teamId) {
    return !daoCollection.teamDAO().findEntityById(teamId, Include.NON_DELETED).getIsJoinable();
  }

  private boolean isOrganization(UUID teamId) {
    return teamId.equals(getOrganization().getId());
  }

  private static Set<UUID> teamIds(List<EntityReference> teams) {
    return teams.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  public void validateTeams(User user) {
    List<EntityReference> teams = user.getTeams();
    if (teams != null) {
      for (EntityReference entityReference : teams) {
        EntityReference ref =
            Entity.getEntityReferenceById(Entity.TEAM, entityReference.getId(), ALL);
        EntityUtil.copy(ref, entityReference);
      }
      teams.sort(EntityUtil.compareEntityReference);
    } else {
      user.setTeams(new ArrayList<>(List.of(getOrganization()))); // Organization is a default team
    }
  }

  private void validateGroupTeams(List<EntityReference> teamReferences) {
    for (EntityReference teamReference : listOrEmpty(teamReferences)) {
      if (!teamReference.getId().equals(getOrganization().getId())) {
        Team team = Entity.getEntity(TEAM, teamReference.getId(), "teamType", ALL);
        if (!TeamType.GROUP.equals(team.getTeamType())) {
          throw new IllegalArgumentException(
              CatalogExceptionMessage.invalidTeamDirectUserAssignment(team.getTeamType()));
        }
      }
    }
  }

  protected void entitySpecificCleanup(User entityInterface) {
    FeedUtil.cleanUpTaskForAssignees(entityInterface.getId(), USER);
  }

  /* Validate if the user is already part of the given team */
  public void validateTeamAddition(UUID userId, UUID teamId) {
    User user = find(userId, NON_DELETED);
    List<EntityReference> teams = getTeams(user);
    Optional<EntityReference> team =
        teams.stream().filter(t -> t.getId().equals(teamId)).findFirst();
    if (team.isPresent()) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.userAlreadyPartOfTeam(
              user.getName(), team.get().getDisplayName()));
    }
  }

  public boolean checkEmailAlreadyExists(String emailId) {
    return daoCollection.userDAO().checkEmailExists(emailId) > 0;
  }

  public boolean checkUserNameExists(String username) {
    return daoCollection.userDAO().checkUserNameExists(username) > 0;
  }

  public void initializeUsers(OpenMetadataApplicationConfig config) {
    AuthProvider authProvider = SecurityConfigurationManager.getCurrentAuthConfig().getProvider();
    // Create Admins
    Set<String> adminUsers =
        new HashSet<>(config.getAuthorizerConfiguration().getAdminPrincipals());
    String domain = SecurityUtil.getDomain(config);
    UserUtil.addUsers(authProvider, adminUsers, domain, true);

    // Create Test Users
    Set<String> testUsers = new HashSet<>(config.getAuthorizerConfiguration().getTestPrincipals());
    UserUtil.addUsers(authProvider, testUsers, domain, null);
  }

  private List<EntityReference> getOwns(User user) {
    // Compile entities owned by the user
    List<EntityRelationshipRecord> ownedEntities =
        daoCollection.relationshipDAO().findTo(user.getId(), USER, Relationship.OWNS.ordinal());

    // Compile entities owned by the team the user belongs to
    List<EntityReference> teams = user.getTeams() == null ? getTeams(user) : user.getTeams();
    for (EntityReference team : teams) {
      ownedEntities.addAll(
          daoCollection
              .relationshipDAO()
              .findTo(team.getId(), Entity.TEAM, Relationship.OWNS.ordinal()));
    }
    // Populate details in entity reference
    return EntityUtil.getEntityReferences(ownedEntities);
  }

  private List<EntityReference> getFollows(User user) {
    return findTo(user.getId(), USER, Relationship.FOLLOWS, null);
  }

  private List<EntityReference> getTeamChildren(UUID teamId) {
    if (teamId.equals(
        getOrganization().getId())) { // For organization all the parentless teams are children
      List<String> children = daoCollection.teamDAO().listTeamsUnderOrganization(teamId);
      return EntityUtil.populateEntityReferencesById(EntityUtil.strToIds(children), Entity.TEAM);
    }
    return findTo(teamId, TEAM, Relationship.PARENT_OF, TEAM);
  }

  public List<EntityReference> getGroupTeams(
      UriInfo uriInfo, SecurityContext context, String email) {
    // Cleanup
    User user =
        getLoggedInUserByNameAndEmail(
            uriInfo, context.getUserPrincipal().getName(), email, Fields.EMPTY_FIELDS);
    List<EntityReference> teams = getTeams(user);
    return getGroupTeams(teams);
  }

  public User getLoggedInUserByNameAndEmail(
      UriInfo uriInfo, String username, String email, Fields fields) {
    try {
      return getUserByNameAndEmail(uriInfo, username, email, fields);
    } catch (EntityNotFoundException e) {
      boolean existByName = checkUserNameExists(username);
      boolean existByEmail = checkEmailAlreadyExists(email);
      if (existByName && !existByEmail) {
        User userByName = getByName(uriInfo, username, Fields.EMPTY_FIELDS);
        LOG.error(
            "User with given name exists but is not associated with the provided email. "
                + "Matching User Found By Name [username:email] : [{}:{}], Provided User: [{}:{}]",
            userByName.getName().toLowerCase(),
            userByName.getEmail().toLowerCase(),
            username,
            email);
        throw BadRequestException.of("Account already exists. Please contact administrator.");
      } else if (!existByName && existByEmail) {
        User userByEmail = getByEmail(uriInfo, email, Fields.EMPTY_FIELDS);
        LOG.error(
            "User with given email exists but is not associated with provider username. "
                + "Matching User Found By Email [username:email] : [{}:{}], Provided User: [{}:{}]",
            userByEmail.getName().toLowerCase(),
            userByEmail.getEmail().toLowerCase(),
            username,
            email);
        throw BadRequestException.of("Account already exists. Please contact administrator.");
      } else {
        LOG.error("User with provider name : {} and email : {} not found", username, email);
        throw EntityNotFoundException.byMessage("Cannot find user with provided name and email");
      }
    }
  }

  private List<EntityReference> getGroupTeams(List<EntityReference> teams) {
    Set<EntityReference> result = new HashSet<>();
    for (EntityReference t : teams) {
      Team team = Entity.getEntity(Entity.TEAM, t.getId(), "teamType", Include.ALL);
      if (TeamType.GROUP.equals(team.getTeamType())) {
        result.add(t);
      } else {
        List<EntityReference> children = getTeamChildren(team.getId());
        result.addAll(getGroupTeams(children));
      }
    }
    return new ArrayList<>(result);
  }

  /* Get all the roles that user has been assigned and inherited from the team to User entity */
  private List<EntityReference> getRoles(User user) {
    return findTo(user.getId(), USER, Relationship.HAS, Entity.ROLE);
  }

  /* Get all the teams that user belongs to User entity */
  public List<EntityReference> getTeams(User user) {
    List<EntityReference> teams = findFrom(user.getId(), USER, Relationship.HAS, Entity.TEAM);
    // Filter deleted teams
    teams =
        listOrEmpty(teams).stream().filter(team -> !team.getDeleted()).collect(Collectors.toList());
    // If there are no teams that a user belongs to then return organization as the default team
    if (listOrEmpty(teams).isEmpty()) {
      return new ArrayList<>(List.of(getOrganization()));
    }
    return teams;
  }

  public List<EntityReference> getPersonas(User user) {
    return findFrom(user.getId(), USER, Relationship.APPLIED_TO, Entity.PERSONA);
  }

  /**
   * The user's own default persona, else the fallback their teams and the organization give them.
   * ADR:2026-12-17-a-users-default-persona-falls-back-to-their-team-persona
   */
  public EntityReference getDefaultPersona(User user) {
    return getDefaultPersona(user, null);
  }

  /** {@code inheritedPersonas}: the user's team personas when already loaded, else null. */
  private EntityReference getDefaultPersona(User user, List<EntityReference> inheritedPersonas) {
    EntityReference userDefaultPersona =
        getFromEntityRef(user.getId(), USER, Relationship.DEFAULTS_TO, Entity.PERSONA, false);
    return userDefaultPersona != null
        ? userDefaultPersona
        : fallbackDefaultPersona(
            inheritedPersonas != null ? inheritedPersonas : getInheritedPersonas(user),
            this::systemDefaultPersonaReference);
  }

  /**
   * One distinct persona across the user's teams is their default, marked inherited. None, or
   * several that disagree, leave the organization default.
   */
  private static EntityReference fallbackDefaultPersona(
      List<EntityReference> inheritedPersonas, Supplier<EntityReference> systemDefaultPersona) {
    return inheritedPersonas.size() == 1
        ? inheritedReference(inheritedPersonas.get(0))
        : systemDefaultPersona.get();
  }

  private static EntityReference inheritedReference(EntityReference reference) {
    EntityReference copy = JsonUtils.deepCopy(reference, EntityReference.class);
    copy.setInherited(true);
    return copy;
  }

  private EntityReference systemDefaultPersonaReference() {
    PersonaRepository personaRepository =
        (PersonaRepository) Entity.getEntityRepository(Entity.PERSONA);
    Persona systemDefault = personaRepository.getSystemDefaultPersona();
    return systemDefault != null ? systemDefault.getEntityReference() : null;
  }

  private List<EntityReference> getInheritedPersonas(User user) {
    if (Boolean.TRUE.equals(user.getIsBot())) {
      return Collections.emptyList();
    }
    List<EntityReference> teams = user.getTeams() != null ? user.getTeams() : getTeams(user);
    List<String> teamIds = teams.stream().map(t -> t.getId().toString()).toList();
    if (teamIds.isEmpty()) {
      return Collections.emptyList();
    }
    // Single batch query: find all Team→Persona HAS relationships for this user's teams.
    // Only GROUP teams can have defaultPersona (enforced on create/update), so no type check
    // needed.
    List<CollectionDAO.EntityRelationshipObject> personaRecords =
        daoCollection
            .relationshipDAO()
            .findToBatch(teamIds, Relationship.HAS.ordinal(), TEAM, Entity.PERSONA);
    Set<UUID> seen = new HashSet<>();
    List<EntityReference> inherited = new ArrayList<>();
    for (CollectionDAO.EntityRelationshipObject record : personaRecords) {
      UUID personaId = UUID.fromString(record.getToId());
      if (seen.add(personaId)) {
        EntityReference ref = Entity.getEntityReferenceById(Entity.PERSONA, personaId, Include.ALL);
        if (!Boolean.TRUE.equals(ref.getDeleted())) {
          inherited.add(ref);
        }
      }
    }
    return inherited;
  }

  /**
   * Drops the persona as the own default of the users it was just taken off from the persona's
   * side, unless a team still gives it to them.
   * ADR:2026-12-21-unassigning-a-persona-drops-it-as-the-users-default
   */
  public void dropUnassignedDefaultPersona(
      final UUID personaId, final List<EntityReference> unassignedUsers) {
    for (final EntityReference user : unassignedUsers) {
      if (holdsOwnDefault(user.getId(), personaId) && !teamGivesPersona(user.getId(), personaId)) {
        deleteRelationship(personaId, Entity.PERSONA, user.getId(), USER, Relationship.DEFAULTS_TO);
        invalidateCacheForEntity(USER, user.getId(), user.getFullyQualifiedName());
      }
    }
  }

  private boolean holdsOwnDefault(final UUID userId, final UUID personaId) {
    final EntityReference ownDefault =
        getFromEntityRef(userId, USER, Relationship.DEFAULTS_TO, Entity.PERSONA, false);
    return ownDefault != null && ownDefault.getId().equals(personaId);
  }

  private boolean teamGivesPersona(final UUID userId, final UUID personaId) {
    return getInheritedPersonas(new User().withId(userId)).stream()
        .anyMatch(persona -> persona.getId().equals(personaId));
  }

  private void assignRoles(User user, List<EntityReference> roles) {
    roles = listOrEmpty(roles);
    for (EntityReference role : roles) {
      addRelationship(user.getId(), role.getId(), USER, Entity.ROLE, Relationship.HAS);
    }
  }

  /**
   * Internal-only mutation of the bot impersonation grant. {@code allowImpersonation} is read-only
   * on the user APIs (see {@link UserUpdater}); bots receive or lose the grant through {@code
   * BotResource}, which delegates here.
   */
  public void updateBotImpersonation(
      UUID botUserId, boolean allowImpersonation, EntityReference impersonationRole) {
    User user = find(botUserId, Include.NON_DELETED, false);
    user.setAllowImpersonation(allowImpersonation);
    dao.update(user.getId(), user.getFullyQualifiedName(), JsonUtils.pojoToJson(user));
    invalidateCacheForEntity(USER, user.getId(), user.getFullyQualifiedName());
    updateImpersonationRole(user, allowImpersonation, impersonationRole);
    SubjectCache.invalidateUser(user.getName());
  }

  /**
   * Fields an authentication flow must load before it mutates a user and PUTs it back. {@code
   * createOrUpdate} compares the whole entity against the stored one, so any field {@link
   * #clearFields} nulls and the caller did not ask for is recorded as a deletion and erased --
   * that is the user's teams, profile, authentication mechanism, personas and domains.
   */
  public Fields getAuthUpdateFields() {
    Set<String> fields = new HashSet<>(putFields.getFieldList());
    return new Fields(fields);
  }

  private void updateImpersonationRole(
      User user, boolean allowImpersonation, EntityReference impersonationRole) {
    if (allowImpersonation) {
      addRelationship(user.getId(), impersonationRole.getId(), USER, Entity.ROLE, Relationship.HAS);
    } else {
      deleteRelationship(
          user.getId(), USER, impersonationRole.getId(), Entity.ROLE, Relationship.HAS);
    }
  }

  private void assignTeams(User user, List<EntityReference> teams) {
    teams = listOrEmpty(teams);
    for (EntityReference team : teams) {
      if (team.getId().equals(getOrganization().getId())) {
        continue; // Default relationship user to organization team is not stored
      }
      addRelationship(team.getId(), user.getId(), Entity.TEAM, USER, Relationship.HAS);
    }
    if (teams.size() > 1) {
      // Remove organization team from the response
      teams =
          teams.stream()
              .filter(t -> !t.getId().equals(getOrganization().getId()))
              .collect(Collectors.toList());
      user.setTeams(teams);
    }
  }

  private void assignPersonas(User user, List<EntityReference> personas) {
    for (EntityReference persona : listOrEmpty(personas)) {
      addRelationship(persona.getId(), user.getId(), Entity.PERSONA, USER, Relationship.APPLIED_TO);
    }
  }

  private void assignDefaultPersona(User user, EntityReference persona) {
    if (persona != null) {
      addRelationship(
          persona.getId(), user.getId(), Entity.PERSONA, USER, Relationship.DEFAULTS_TO);
    }
  }

  public ResultList<EntityReference> getUserAssets(UUID userId, int limit, int offset) {
    User user = get(null, userId, getFields("id,teams"));

    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search is unavailable for user assets. Returning empty list.");
      return new ResultList<>(new ArrayList<>(), null, null, 0);
    }

    List<EntityReference> teams = user.getTeams();
    List<String> teamIds =
        teams != null
            ? teams.stream().map(EntityReference::getId).map(UUID::toString).toList()
            : new ArrayList<>();

    InheritedFieldQuery query =
        InheritedFieldQuery.forUser(userId.toString(), teamIds, offset, limit);

    InheritedFieldResult result =
        inheritedFieldEntitySearch.getEntitiesForField(
            query,
            () -> {
              LOG.warn("Search fallback for user {} assets. Returning empty list.", userId);
              return new InheritedFieldResult(new ArrayList<>(), 0);
            });

    return new ResultList<>(result.entities(), null, null, result.total());
  }

  public ResultList<EntityReference> getUserAssetsByName(String userName, int limit, int offset) {
    User user = getByName(null, userName, getFields("id"));
    return getUserAssets(user.getId(), limit, offset);
  }

  // Bulk fetch methods for User-specific fields
  private void fetchAndSetTeams(List<User> users, Fields fields) {
    if (!fields.contains(TEAMS_FIELD) || users == null || users.isEmpty()) {
      return;
    }

    List<String> userIds = users.stream().map(User::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> teamRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(userIds, Relationship.HAS.ordinal(), Entity.TEAM, USER);

    Map<UUID, List<EntityReference>> userToTeams = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : teamRecords) {
      UUID userId = UUID.fromString(record.getToId());
      EntityReference teamRef =
          Entity.getEntityReferenceById(
              Entity.TEAM, UUID.fromString(record.getFromId()), Include.ALL);
      userToTeams.computeIfAbsent(userId, k -> new ArrayList<>()).add(teamRef);
    }

    for (User user : users) {
      List<EntityReference> teamRefs = userToTeams.get(user.getId());
      if (teamRefs != null && !teamRefs.isEmpty()) {
        // Filter out deleted teams
        teamRefs =
            teamRefs.stream().filter(team -> !team.getDeleted()).collect(Collectors.toList());
        // If there are teams and more than 1, filter out organization
        if (teamRefs.size() > 1) {
          teamRefs =
              teamRefs.stream()
                  .filter(t -> !t.getId().equals(getOrganization().getId()))
                  .collect(Collectors.toList());
        }
        user.setTeams(teamRefs);
      } else {
        // If no teams, set organization as default
        user.setTeams(new ArrayList<>(List.of(getOrganization())));
      }
    }
  }

  private void fetchAndSetRoles(List<User> users, Fields fields) {
    if (!fields.contains(ROLES_FIELD) || users == null || users.isEmpty()) {
      return;
    }

    List<String> userIds = users.stream().map(User::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> roleRecords =
        daoCollection
            .relationshipDAO()
            .findToBatch(userIds, Relationship.HAS.ordinal(), USER, Entity.ROLE);

    Map<UUID, List<EntityReference>> userToRoles = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : roleRecords) {
      UUID userId = UUID.fromString(record.getFromId());
      EntityReference roleRef =
          Entity.getEntityReferenceById(
              Entity.ROLE, UUID.fromString(record.getToId()), Include.ALL);
      userToRoles.computeIfAbsent(userId, k -> new ArrayList<>()).add(roleRef);
    }

    for (User user : users) {
      List<EntityReference> roleRefs = userToRoles.get(user.getId());
      user.setRoles(roleRefs != null ? roleRefs : new ArrayList<>());
      // Also set inherited roles
      user.withInheritedRoles(getInheritedRoles(user));
    }
  }

  private void fetchAndSetOwns(List<User> users, Fields fields) {
    fetchAndSetOwns(users, fields, null);
  }

  private void fetchAndSetOwns(List<User> users, Fields fields, ListFilter filter) {
    if (!fields.contains("owns") || users == null || users.isEmpty()) {
      return;
    }

    List<String> userIds = users.stream().map(User::getId).map(UUID::toString).distinct().toList();
    String ownsEntityType = filter == null ? null : filter.getQueryParam(OWNS_ENTITY_TYPE_PARAM);
    boolean directOwnsOnly =
        filter != null && Boolean.parseBoolean(filter.getQueryParam(DIRECT_OWNS_ONLY_PARAM));

    // Get entities owned by users
    List<CollectionDAO.EntityRelationshipObject> ownsRecords =
        nullOrEmpty(ownsEntityType)
            ? daoCollection
                .relationshipDAO()
                .findToBatchAllTypes(userIds, Relationship.OWNS.ordinal(), Include.ALL)
            : daoCollection
                .relationshipDAO()
                .findToBatch(userIds, Relationship.OWNS.ordinal(), ownsEntityType, Include.ALL);

    // Also get entities owned by teams that users belong to
    // First get all teams for all users
    Map<UUID, List<EntityReference>> userTeams = new HashMap<>();
    if (!directOwnsOnly) {
      if (!fields.contains(TEAMS_FIELD)) {
        // If teams weren't already fetched, we need to get them
        List<CollectionDAO.EntityRelationshipObject> teamRecords =
            daoCollection
                .relationshipDAO()
                .findFromBatch(userIds, Relationship.HAS.ordinal(), Entity.TEAM, USER);
        for (CollectionDAO.EntityRelationshipObject record : teamRecords) {
          UUID userId = UUID.fromString(record.getToId());
          EntityReference teamRef =
              Entity.getEntityReferenceById(
                  Entity.TEAM, UUID.fromString(record.getFromId()), Include.ALL);
          userTeams.computeIfAbsent(userId, k -> new ArrayList<>()).add(teamRef);
        }
      } else {
        // Use already fetched teams
        for (User user : users) {
          if (user.getTeams() != null) {
            userTeams.put(user.getId(), user.getTeams());
          }
        }
      }
    }

    // Get entities owned by teams
    Set<String> allTeamIds =
        directOwnsOnly
            ? Collections.emptySet()
            : userTeams.values().stream()
                .flatMap(List::stream)
                .map(EntityReference::getId)
                .map(UUID::toString)
                .collect(Collectors.toSet());

    List<CollectionDAO.EntityRelationshipObject> teamOwnsRecords = new ArrayList<>();
    if (!allTeamIds.isEmpty()) {
      teamOwnsRecords =
          nullOrEmpty(ownsEntityType)
              ? daoCollection
                  .relationshipDAO()
                  .findToBatchAllTypes(
                      new ArrayList<>(allTeamIds), Relationship.OWNS.ordinal(), Include.ALL)
              : daoCollection
                  .relationshipDAO()
                  .findToBatch(
                      new ArrayList<>(allTeamIds),
                      Relationship.OWNS.ordinal(),
                      ownsEntityType,
                      Include.ALL);
    }

    // Map user to owned entities
    Map<UUID, List<EntityReference>> userToOwns = new HashMap<>();

    // Add directly owned entities
    for (CollectionDAO.EntityRelationshipObject record : ownsRecords) {
      UUID userId = UUID.fromString(record.getFromId());
      try {
        EntityReference ownedRef =
            Entity.getEntityReferenceById(
                record.getToEntity(), UUID.fromString(record.getToId()), Include.ALL);
        userToOwns.computeIfAbsent(userId, k -> new ArrayList<>()).add(ownedRef);
      } catch (Exception e) {
        LOG.warn("Failed to get entity reference for owned entity: {}", record.getToId(), e);
      }
    }

    // Add team-owned entities
    Map<UUID, List<EntityReference>> teamToOwns = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : teamOwnsRecords) {
      UUID teamId = UUID.fromString(record.getFromId());
      try {
        EntityReference ownedRef =
            Entity.getEntityReferenceById(
                record.getToEntity(), UUID.fromString(record.getToId()), Include.ALL);
        teamToOwns.computeIfAbsent(teamId, k -> new ArrayList<>()).add(ownedRef);
      } catch (Exception e) {
        LOG.warn("Failed to get entity reference for team-owned entity: {}", record.getToId(), e);
      }
    }

    // Combine user and team owned entities
    for (User user : users) {
      List<EntityReference> ownedEntities =
          userToOwns.getOrDefault(user.getId(), new ArrayList<>());
      List<EntityReference> teams = userTeams.get(user.getId());
      if (teams != null) {
        for (EntityReference team : teams) {
          List<EntityReference> teamOwned = teamToOwns.get(team.getId());
          if (teamOwned != null) {
            ownedEntities.addAll(teamOwned);
          }
        }
      }
      user.setOwns(ownedEntities);
    }
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<User> users, ListFilter filter) {
    if (fields.contains("owns")
        && filter != null
        && (!nullOrEmpty(filter.getQueryParam(OWNS_ENTITY_TYPE_PARAM))
            || Boolean.parseBoolean(filter.getQueryParam(DIRECT_OWNS_ONLY_PARAM)))) {
      fetchAndSetFieldsExcept(users, fields, Set.of("owns"));
      fetchAndSetOwns(users, fields, filter);
      setInheritedFields(users, fields);
      for (User user : users) {
        clearFieldsInternal(user, fields);
      }
      return;
    }
    super.setFieldsInBulk(fields, users);
  }

  private void fetchAndSetFollows(List<User> users, Fields fields) {
    if (!fields.contains("follows") || users == null || users.isEmpty()) {
      return;
    }

    List<String> userIds = users.stream().map(User::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> followsRecords =
        daoCollection
            .relationshipDAO()
            .findToBatchAllTypes(userIds, Relationship.FOLLOWS.ordinal(), Include.ALL);

    Map<UUID, List<EntityReference>> userToFollows = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : followsRecords) {
      UUID userId = UUID.fromString(record.getFromId());
      try {
        EntityReference followedRef =
            Entity.getEntityReferenceById(
                record.getToEntity(), UUID.fromString(record.getToId()), Include.ALL);
        userToFollows.computeIfAbsent(userId, k -> new ArrayList<>()).add(followedRef);
      } catch (Exception e) {
        LOG.warn("Failed to get entity reference for followed entity: {}", record.getToId(), e);
      }
    }

    for (User user : users) {
      List<EntityReference> followsRefs = userToFollows.get(user.getId());
      user.setFollows(followsRefs != null ? followsRefs : new ArrayList<>());
    }
  }

  private void fetchAndSetPersonas(List<User> users, Fields fields) {
    if (!fields.contains("personas") || users == null || users.isEmpty()) {
      return;
    }

    List<String> userIds = users.stream().map(User::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> personaRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(userIds, Relationship.APPLIED_TO.ordinal(), Entity.PERSONA, USER);

    Map<UUID, List<EntityReference>> userToPersonas = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : personaRecords) {
      UUID userId = UUID.fromString(record.getToId());
      EntityReference personaRef =
          Entity.getEntityReferenceById(
              Entity.PERSONA, UUID.fromString(record.getFromId()), Include.ALL);
      userToPersonas.computeIfAbsent(userId, k -> new ArrayList<>()).add(personaRef);
    }

    for (User user : users) {
      List<EntityReference> personaRefs = userToPersonas.get(user.getId());
      user.setPersonas(personaRefs != null ? personaRefs : new ArrayList<>());
    }
  }

  private void fetchAndSetDefaultPersona(List<User> users, Fields fields) {
    if (fields.contains("defaultPersona") && !nullOrEmpty(users)) {
      boolean setsInherited = fields.contains("personas");
      Map<UUID, EntityReference> ownDefaults = batchOwnDefaultPersonas(users);
      List<User> needingTeamPersonas =
          setsInherited
              ? users
              : users.stream().filter(user -> !ownDefaults.containsKey(user.getId())).toList();
      Map<UUID, List<EntityReference>> inheritedByUser =
          batchInheritedPersonas(needingTeamPersonas);
      EntityReference systemDefault =
          ownDefaults.size() < users.size() ? systemDefaultPersonaReference() : null;
      for (User user : users) {
        List<EntityReference> inherited =
            inheritedByUser.getOrDefault(user.getId(), Collections.emptyList());
        if (setsInherited) {
          user.setInheritedPersonas(inherited);
        }
        user.setDefaultPersona(
            ownDefaults.containsKey(user.getId())
                ? ownDefaults.get(user.getId())
                : fallbackDefaultPersona(inherited, () -> systemDefault));
      }
    }
  }

  /** Each user's own stored default persona, keyed by user id. */
  private Map<UUID, EntityReference> batchOwnDefaultPersonas(List<User> users) {
    List<String> userIds = users.stream().map(User::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> defaultPersonaRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(userIds, Relationship.DEFAULTS_TO.ordinal(), Entity.PERSONA, USER);

    Map<UUID, EntityReference> userToDefaultPersona = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : defaultPersonaRecords) {
      UUID userId = UUID.fromString(record.getToId());
      EntityReference personaRef =
          Entity.getEntityReferenceById(
              Entity.PERSONA, UUID.fromString(record.getFromId()), Include.ALL);
      userToDefaultPersona.put(userId, personaRef);
    }
    return userToDefaultPersona;
  }

  private void fetchAndSetInheritedPersonas(List<User> users, Fields fields) {
    // With defaultPersona asked too, fetchAndSetDefaultPersona sets them from its own lookup.
    if (fields.contains("personas") && !fields.contains("defaultPersona") && !nullOrEmpty(users)) {
      Map<UUID, List<EntityReference>> inheritedByUser = batchInheritedPersonas(users);
      users.forEach(
          user ->
              user.setInheritedPersonas(
                  inheritedByUser.getOrDefault(user.getId(), Collections.emptyList())));
    }
  }

  /** Each user's distinct, non-deleted team personas, keyed by user id; bots get none. */
  private Map<UUID, List<EntityReference>> batchInheritedPersonas(List<User> users) {
    // Collect all team IDs across all users.
    // Use pre-loaded teams when available, batch-fetch only for users that need it.
    Map<UUID, List<UUID>> userToTeamIds = new HashMap<>();
    Set<String> allTeamIds = new HashSet<>();

    List<String> usersNeedingTeamFetch = new ArrayList<>();
    for (User user : users) {
      if (Boolean.TRUE.equals(user.getIsBot())) continue;
      if (user.getTeams() != null) {
        List<UUID> teamIds =
            listOrEmpty(user.getTeams()).stream().map(EntityReference::getId).toList();
        userToTeamIds.put(user.getId(), teamIds);
        teamIds.forEach(id -> allTeamIds.add(id.toString()));
      } else {
        usersNeedingTeamFetch.add(user.getId().toString());
      }
    }

    if (!usersNeedingTeamFetch.isEmpty()) {
      List<CollectionDAO.EntityRelationshipObject> teamRecords =
          daoCollection
              .relationshipDAO()
              .findFromBatch(usersNeedingTeamFetch, Relationship.HAS.ordinal(), Entity.TEAM, USER);

      // A soft-deleted team keeps its membership rows, so drop it as getTeams does.
      Map<UUID, EntityReference> teamsById =
          batchResolveRefs(
              Entity.TEAM, teamRecords.stream().map(r -> UUID.fromString(r.getFromId())).toList());
      for (CollectionDAO.EntityRelationshipObject record : teamRecords) {
        UUID userId = UUID.fromString(record.getToId());
        UUID teamId = UUID.fromString(record.getFromId());
        if (!Boolean.TRUE.equals(teamsById.get(teamId).getDeleted())) {
          userToTeamIds.computeIfAbsent(userId, k -> new ArrayList<>()).add(teamId);
          allTeamIds.add(teamId.toString());
        }
      }
    }

    Map<UUID, EntityReference> teamToPersona =
        allTeamIds.isEmpty() ? Collections.emptyMap() : batchTeamPersonas(allTeamIds);

    // Distribute inherited personas to each user (bots were never mapped to teams)
    Map<UUID, List<EntityReference>> inheritedByUser = new HashMap<>();
    userToTeamIds.forEach(
        (userId, teamIds) -> {
          Set<UUID> seen = new HashSet<>();
          List<EntityReference> inherited = new ArrayList<>();
          for (UUID teamId : teamIds) {
            EntityReference persona = teamToPersona.get(teamId);
            if (persona != null && seen.add(persona.getId())) {
              inherited.add(persona);
            }
          }
          inheritedByUser.put(userId, inherited);
        });
    return inheritedByUser;
  }

  /** One batch query for every Team→Persona HAS relationship, non-deleted personas only. */
  private Map<UUID, EntityReference> batchTeamPersonas(Set<String> allTeamIds) {
    List<CollectionDAO.EntityRelationshipObject> personaRecords =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                new ArrayList<>(allTeamIds), Relationship.HAS.ordinal(), TEAM, Entity.PERSONA);

    Map<UUID, EntityReference> teamToPersona = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : personaRecords) {
      UUID teamId = UUID.fromString(record.getFromId());
      EntityReference personaRef =
          Entity.getEntityReferenceById(
              Entity.PERSONA, UUID.fromString(record.getToId()), Include.ALL);
      if (!Boolean.TRUE.equals(personaRef.getDeleted())) {
        teamToPersona.put(teamId, personaRef);
      }
    }
    return teamToPersona;
  }

  private void fetchAndSetDomains(List<User> users, Fields fields) {
    if (!fields.contains("domains") || users == null || users.isEmpty()) {
      return;
    }

    List<String> userIds = users.stream().map(User::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> domainRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(userIds, Relationship.HAS.ordinal(), Entity.DOMAIN, USER);

    Map<UUID, List<EntityReference>> userToDomains = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : domainRecords) {
      UUID userId = UUID.fromString(record.getToId());
      EntityReference domainRef =
          Entity.getEntityReferenceById(
              Entity.DOMAIN, UUID.fromString(record.getFromId()), Include.ALL);
      userToDomains.computeIfAbsent(userId, k -> new ArrayList<>()).add(domainRef);
    }

    for (User user : users) {
      List<EntityReference> domainRefs = userToDomains.get(user.getId());
      user.setDomains(domainRefs != null ? domainRefs : new ArrayList<>());
    }
  }

  public static class UserCsv extends EntityCsv<User> {
    public static final CsvDocumentation DOCUMENTATION = getCsvDocumentation(USER, false);
    public static final List<CsvHeader> HEADERS = DOCUMENTATION.getHeaders();
    public final Team team;

    UserCsv(Team importingTeam, String updatedBy) {
      super(USER, HEADERS, updatedBy);
      this.team = importingTeam;
    }

    @Override
    protected void createEntity(CSVPrinter printer, List<CSVRecord> csvRecords) throws IOException {
      CSVRecord csvRecord = getNextRecord(printer, csvRecords);
      // Field 1, 2, 3, 4, 5, 6 - name, displayName, description, email, timezone, isAdmin
      User user =
          UserUtil.getUser(
                  importedBy,
                  new CreateUser()
                      .withName(csvRecord.get(0))
                      .withDisplayName(csvRecord.get(1))
                      .withDescription(csvRecord.get(2))
                      .withEmail(csvRecord.get(3))
                      .withTimezone(csvRecord.get(4))
                      .withIsAdmin(getBoolean(printer, csvRecord, 5)))
              .withTeams(getTeams(printer, csvRecord, csvRecord.get(0)))
              .withRoles(getEntityReferences(printer, csvRecord, 7, ROLE));
      rejectPrivilegedFieldsFromNonAdmin(printer, csvRecord, user);
      rejectClosedTeamChangeFromNonAdmin(printer, csvRecord, user);
      if (processRecord) {
        createUserEntity(printer, csvRecord, user);
      }
    }

    /**
     * The import endpoints authorize {@code EDIT_ALL} on users, not administrator, so anyone who
     * can manage a team could otherwise hand themselves {@code isAdmin} or any role straight from
     * the spreadsheet - the escalation the PATCH and PUT paths already reject.
     *
     * <p>Keyed off {@code importedBy} rather than a {@code SecurityContext} because the async
     * import ({@code PUT /v1/users/importAsync}) runs the rows on a background thread where no
     * request context exists.
     */
    private void rejectPrivilegedFieldsFromNonAdmin(
        CSVPrinter printer, CSVRecord csvRecord, User user) throws IOException {
      if (!processRecord || SubjectContext.getSubjectContext(importedBy).isAdmin()) {
        return;
      }
      if (Boolean.TRUE.equals(user.getIsAdmin()) || isStoredAdmin(user)) {
        importFailure(printer, privilegedFieldRequiresAdmin(5, "isAdmin"), csvRecord);
        processRecord = false;
        return;
      }
      if (Boolean.TRUE.equals(user.getIsBot()) || isStoredBot(user)) {
        importFailure(printer, privilegedFieldRequiresAdmin(6, "isBot"), csvRecord);
        processRecord = false;
        return;
      }
      if (!nullOrEmpty(user.getRoles())) {
        importFailure(printer, privilegedFieldRequiresAdmin(7, ROLES_FIELD), csvRecord);
        processRecord = false;
      }
    }

    private static boolean isStoredAdmin(User user) {
      User stored = ((UserRepository) Entity.getEntityRepository(USER)).findMatchForImport(user);
      return stored != null && Boolean.TRUE.equals(stored.getIsAdmin());
    }

    private static boolean isStoredBot(User user) {
      User stored = ((UserRepository) Entity.getEntityRepository(USER)).findMatchForImport(user);
      return stored != null && Boolean.TRUE.equals(stored.getIsBot());
    }

    public static String privilegedFieldRequiresAdmin(int field, String fieldName) {
      String error = String.format("Only an admin can set %s during user import", fieldName);
      return String.format(
          "#%s: Field %d error - %s", CsvErrorType.INVALID_FIELD, field + 1, error);
    }

    /**
     * A row writes the user's whole team list, so it is judged on the teams it leaves the user in,
     * with the same check the REST paths use. Runs before the write, so a dry run reports the row
     * as well.
     */
    private void rejectClosedTeamChangeFromNonAdmin(
        CSVPrinter printer, CSVRecord csvRecord, User user) throws IOException {
      if (processRecord
          && !SubjectContext.getSubjectContext(importedBy).isAdmin()
          && changesClosedTeamMembership(user)) {
        importFailure(printer, closedTeamRequiresAdmin(6), csvRecord);
        processRecord = false;
      }
    }

    private static boolean changesClosedTeamMembership(User user) {
      UserRepository repository = (UserRepository) Entity.getEntityRepository(USER);
      User stored = repository.findMatchForImport(user);
      User current =
          stored == null
              ? null
              : repository.get(null, stored.getId(), repository.getFields(TEAMS_FIELD), ALL, false);
      List<UUID> requestedTeamIds =
          listOrEmpty(user.getTeams()).stream().map(EntityReference::getId).toList();
      return repository.changesClosedTeamMembership(current, requestedTeamIds);
    }

    private static String closedTeamRequiresAdmin(int field) {
      String error =
          "Only an admin can add a user to, or remove a user from, a team that is not open to"
              + " everyone";
      return String.format(
          "#%s: Field %d error - %s", CsvErrorType.INVALID_FIELD, field + 1, error);
    }

    @Override
    protected void addRecord(CsvFile csvFile, User entity) {
      // Headers - name,displayName,description,email,timezone,isAdmin,team,roles
      List<String> recordList = new ArrayList<>();
      addField(recordList, entity.getName());
      addField(recordList, entity.getDisplayName());
      addField(recordList, entity.getDescription());
      addField(recordList, entity.getEmail());
      addField(recordList, entity.getTimezone());
      addField(recordList, entity.getIsAdmin());
      addField(recordList, entity.getTeams().getFirst().getFullyQualifiedName());
      addEntityReferences(recordList, entity.getRoles());
      addRecord(csvFile, recordList);
    }

    private List<User> listUsers(
        TeamRepository teamRepository,
        UserRepository userRepository,
        String parentTeam,
        List<User> users,
        Fields fields) {
      // Export the users by listing users for the entire team hierarchy
      ListFilter filter = new ListFilter(Include.NON_DELETED).addQueryParam("team", parentTeam);

      // Add users for the given team
      List<User> userList = userRepository.listAll(fields, filter);
      if (!nullOrEmpty(userList)) {
        users.addAll(userList);
      }

      filter = new ListFilter(Include.NON_DELETED).addQueryParam("parentTeam", parentTeam);
      List<Team> teamList = teamRepository.listAll(Fields.EMPTY_FIELDS, filter);
      for (Team teamEntry : teamList) {
        listUsers(teamRepository, userRepository, teamEntry.getName(), users, fields);
      }
      return users;
    }

    public String exportCsv() throws IOException {
      UserRepository userRepository = (UserRepository) Entity.getEntityRepository(USER);
      TeamRepository teamRepository = (TeamRepository) Entity.getEntityRepository(TEAM);
      final Fields fields = userRepository.getFields("roles,teams");
      return exportCsv(
          listUsers(teamRepository, userRepository, team.getName(), new ArrayList<>(), fields));
    }

    private List<EntityReference> getTeams(CSVPrinter printer, CSVRecord csvRecord, String user)
        throws IOException {
      List<EntityReference> teams = getEntityReferences(printer, csvRecord, 6, Entity.TEAM);

      // Validate team being created is under the hierarchy of the team for which CSV is being
      // imported to
      for (EntityReference teamRef : listOrEmpty(teams)) {
        if (teamRef.getName().equals(team.getName())) {
          continue; // Team is same as the team to which CSV is being imported, then it is in the
          // same hierarchy
        }
        // Else the parent should already exist
        if (!SubjectContext.isInTeam(team.getName(), teamRef)) {
          importFailure(
              printer, invalidTeam(6, team.getName(), user, teamRef.getName()), csvRecord);
          processRecord = false;
        }
      }
      return teams;
    }

    public static String invalidTeam(int field, String team, String user, String userTeam) {
      String error =
          String.format("Team %s of user %s is not under %s team hierarchy", userTeam, user, team);
      return String.format(
          "#%s: Field %d error - %s", CsvErrorType.INVALID_FIELD, field + 1, error);
    }
  }

  private void updateIncidentAssignee(User user) {
    TestCaseResolutionStatusRepository testCaseResolutionStatusRepository =
        (TestCaseResolutionStatusRepository)
            getEntityTimeSeriesRepository(TEST_CASE_RESOLUTION_STATUS);
    testCaseResolutionStatusRepository.cleanUpAssignees(user.getFullyQualifiedName());
  }

  /**
   * Every delete path runs this, including the bulk soft delete of a deleted bot's user that skips
   * {@link #postDelete}, so the user's MCP grants end here. They are keyed by user name, so a later
   * account with the same name would otherwise take them over.
   */
  @Override
  protected void preDelete(User entity, String deletedBy) {
    super.preDelete(entity, deletedBy);
    daoCollection.oauthRefreshTokenDAO().revokeAllGrantsOfUser(entity.getName());
  }

  @Override
  protected void postDelete(User entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    // If the User is bot it's token needs to be invalidated
    if (Boolean.TRUE.equals(entity.getIsBot())) {
      BotTokenCache.invalidateToken(entity.getName());
    }
    revokeLiveSessions(entity);
    // Lightweight app-managed table, no FK - clean up explicitly rather than via cascade.
    userPreferencesRepository.delete(entity.getId());
    if (hardDelete) {
      // A soft delete can be restored, so the user's tasks must survive it. A permanent delete
      // removes only the suggestions they created; their other tasks stay.
      // ADR:2026-10-22-deleting-a-user-removes-only-their-suggestions-on-hard-delete
      deleteSuggestionTasksForUser(entity);
    }

    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.USER_CLEANUP,
            entity.getFullyQualifiedName(),
            () -> {
              try {
                updateIncidentAssignee(entity);
              } catch (Exception ex) {
                LOG.error("Error updating test case incident assignee: ", ex);
              }
            });
  }

  /**
   * Ends the sign-ins made with a user's previous password: refresh tokens, live sessions and MCP
   * grants. Personal access tokens and bot tokens are credentials of their own and stay
   * (ADR:2026-11-03-a-password-change-ends-the-users-sign-ins).
   */
  public void endSignIns(User user) {
    endSignIns(user, AuthServeletHandlerRegistry.getSessionService());
  }

  /** For callers outside the server, such as the ops CLI, which build their own session service. */
  public void endSignIns(User user, SessionService sessionService) {
    Entity.getTokenRepository()
        .deleteTokenByUserAndType(user.getId(), TokenType.REFRESH_TOKEN.toString());
    daoCollection.oauthRefreshTokenDAO().revokeAllGrantsOfUser(user.getName());
    revokeLiveSessions(user, sessionService);
  }

  /**
   * Soft delete is the normal off-boarding action in the UI, so it has to cut live access too — the
   * user's existing session-bound tokens keep working until natural expiry (7 days by default)
   * otherwise. Revocation notifies the WebSocket/cross-pod listeners, so peer pods drop the user's
   * sockets as well.
   */
  private void revokeLiveSessions(User entity) {
    revokeLiveSessions(entity, AuthServeletHandlerRegistry.getSessionService());
  }

  private void revokeLiveSessions(User entity, SessionService sessionService) {
    if (sessionService == null || entity.getId() == null) {
      return;
    }
    try {
      int revoked = sessionService.revokeSessionsForUser(entity.getId().toString());
      if (revoked > 0) {
        LOG.info("Revoked {} session(s) for user {}", revoked, entity.getName());
      }
    } catch (Exception e) {
      LOG.error("Failed to revoke sessions for user {}", entity.getName(), e);
    }
  }

  private void deleteSuggestionTasksForUser(User entity) {
    Retry retry = Retry.of("user-task-cleanup", TASK_CLEANUP_RETRY_CONFIG);
    retry
        .getEventPublisher()
        .onRetry(
            event ->
                LOG.warn(
                    "Retrying suggestion task cleanup for user {} after transient deadlock in {} "
                        + "ms (attempt {}/{})",
                    entity.getFullyQualifiedName(),
                    event.getWaitInterval().toMillis(),
                    event.getNumberOfRetryAttempts() + 1,
                    MAX_TASK_CLEANUP_RETRIES));
    String creatorId = entity.getId().toString();
    String type = TaskEntityType.Suggestion.value();
    // Capture the (id, fqn) pairs *before* the bulk DELETE so we know which L1 Guava cache
    // entries to drop. The DELETE is a direct SQL update that bypasses EntityRepository.delete
    // and its cache-invalidate hook — without explicit eviction the next GET on a
    // previously-read task returns the stale cached row even though the DB row is gone.
    // FQN is required because tasks expose both GET /v1/tasks/{id} (CACHE_WITH_ID-keyed) and
    // GET /v1/tasks/name/{taskId} (CACHE_WITH_NAME-keyed); dropping only by id would leave a
    // by-name reader pinned to a stale entry.
    List<EntityDAO.EntityIdFqnPair> tasksToInvalidate =
        daoCollection.taskDAO().listIdAndFqnByCreatorAndType(creatorId, type);
    retry.executeRunnable(() -> daoCollection.taskDAO().deleteByCreatorAndType(creatorId, type));
    if (!tasksToInvalidate.isEmpty()) {
      invalidateTaskCacheForIds(tasksToInvalidate);
    }
  }

  private void invalidateTaskCacheForIds(List<EntityDAO.EntityIdFqnPair> tasks) {
    // Task is in UNCACHED_ENTITY_TYPES, so invalidateCacheForEntity clears only the local L1
    // Guava cache and skips the pub/sub fan-out (deliberate perf optimization for the
    // cascade-heavy bot/domain/data-product paths). In a multi-pod deployment, peer instances
    // that previously read one of these tasks still hold it in their L1 cache and would serve
    // the stale "deleted" row after this bulk SQL DELETE. Publish each (id, fqn) explicitly so
    // peers drop both their by-id and by-name L1 entries.
    var pubsub = CacheBundle.getCacheInvalidationPubSub();
    for (EntityDAO.EntityIdFqnPair task : tasks) {
      if (task.id == null) {
        continue;
      }
      EntityRepository.invalidateCacheForEntity(Entity.TASK, task.id, task.fqn);
      if (pubsub != null) {
        pubsub.publish(Entity.TASK, task.id, task.fqn, "bot-task-cleanup");
      }
    }
  }

  static long getTaskCleanupRetryDelayMillis(int attempt) {
    return TASK_CLEANUP_RETRY_INTERVAL_FUNCTION.apply(attempt);
  }

  private static boolean isTransientDeadlock(Throwable throwable) {
    for (Throwable current = throwable; current != null; current = current.getCause()) {
      if (current instanceof SQLException sqlException) {
        int errorCode = sqlException.getErrorCode();
        String sqlState = sqlException.getSQLState();
        if (errorCode == 1213
            || errorCode == 1205
            || "40001".equals(sqlState)
            || "40P01".equals(sqlState)) {
          return true;
        }
      }
      String message = current.getMessage();
      if (message != null && message.contains("Deadlock found when trying to get lock")) {
        return true;
      }
    }
    return false;
  }

  /** Handles entity updated from PUT and POST operation. */
  public class UserUpdater extends EntityUpdater {
    /**
     * The team default this request read, kept because a session-consolidated update later swaps
     * {@code original} for an older version. The loaded original carries the server's inherited
     * mark; a request body never reaches here with it.
     */
    private final UUID requestTeamDefaultId;

    /** Set once this update drops an unassigned own default; see dropUnassignedDefaultPersona. */
    private boolean droppedUnassignedDefault;

    /**
     * True on a session-consolidation pass that is not this request's own diff: the replay of the
     * pre-session version, or the final comparison from it. Such a pass repeats earlier changes of
     * the session, so it neither unassigns a default nor lets a dropped default into the comparison.
     */
    private boolean comparingSession;

    public UserUpdater(User original, User updated, Operation operation) {
      super(original, updated, operation);
      EntityReference readDefault = original.getDefaultPersona();
      requestTeamDefaultId =
          readDefault != null && Boolean.TRUE.equals(readDefault.getInherited())
              ? readDefault.getId()
              : null;
    }

    /**
     * Filter domain references to remove deleted domains, then populate valid ones.
     * This prevents EntityNotFoundException when domains are deleted between updates.
     */
    private List<EntityReference> filterValidDomains(List<EntityReference> domains) {
      if (domains == null || domains.isEmpty()) {
        return domains;
      }

      // First filter out deleted domains, then populate valid references
      List<EntityReference> validDomains =
          domains.stream()
              .filter(
                  domain -> {
                    try {
                      Entity.getEntityReference(domain, ALL);
                      return true;
                    } catch (EntityNotFoundException e) {
                      LOG.warn(
                          "Removing deleted domain {} from user update",
                          domain.getFullyQualifiedName());
                      return false;
                    }
                  })
              .collect(Collectors.toList());

      return EntityUtil.populateEntityReferences(validDomains);
    }

    /**
     * Filter team references to remove deleted teams, then populate valid ones.
     * This prevents EntityNotFoundException when teams are deleted between updates.
     */
    private List<EntityReference> filterValidTeams(List<EntityReference> teams) {
      if (teams == null || teams.isEmpty()) {
        return teams;
      }

      // First filter out deleted teams, then populate valid references
      List<EntityReference> validTeams =
          teams.stream()
              .filter(
                  team -> {
                    try {
                      Entity.getEntityReference(team, ALL);
                      return true;
                    } catch (EntityNotFoundException e) {
                      LOG.warn(
                          "Removing deleted team {} from user update",
                          team.getFullyQualifiedName());
                      return false;
                    }
                  })
              .collect(Collectors.toList());

      return EntityUtil.populateEntityReferences(validTeams);
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      comparingSession = consolidatingChanges || isDiffFromSessionStart();
      // LowerCase Email
      updated.setEmail(original.getEmail().toLowerCase());
      // The server records these on login and on each request, and a PUT body never carries them,
      // so a PUT keeps the stored values instead of clearing them
      // (ADR:2026-10-30-user-writes-keep-login-and-activity-times).
      if (operation.isPut()) {
        keepServerRecordedTimes();
      }
      compareAndUpdate(
          "lastLoginTime",
          () ->
              recordChange(
                  "lastLoginTime",
                  original.getLastLoginTime(),
                  updated.getLastLoginTime(),
                  false,
                  objectMatch,
                  false));

      compareAndUpdate("roles", () -> updateRoles(original, updated));
      compareAndUpdate("teams", () -> updateTeams(original, updated));
      compareAndUpdate("personas", () -> updatePersonas(original, updated));
      compareAndUpdate("defaultPersona", () -> updateDefaultPersona(original, updated));
      compareAndUpdate(
          "profile",
          () -> recordChange("profile", original.getProfile(), updated.getProfile(), true));
      compareAndUpdate(
          "timezone",
          () -> recordChange("timezone", original.getTimezone(), updated.getTimezone()));
      compareAndUpdate(
          "isBot", () -> recordChange("isBot", original.getIsBot(), updated.getIsBot()));
      compareAndUpdate(
          "isAdmin", () -> recordChange("isAdmin", original.getIsAdmin(), updated.getIsAdmin()));
      compareAndUpdate(
          "isEmailVerified",
          () ->
              recordChange(
                  "isEmailVerified", original.getIsEmailVerified(), updated.getIsEmailVerified()));
      compareAndUpdate(ALLOW_IMPERSONATION_FIELD, this::updateAllowImpersonation);
      updateScimIdentity();
      compareAndUpdate("personaPreferences", () -> updatePersonaPreferences(original, updated));
      compareAndUpdate(
          "authenticationMechanism", () -> updateAuthenticationMechanism(original, updated));
      compareAndUpdateAny(() -> SubjectCache.invalidateUser(updated.getName()), "roles", "teams");
      compareAndUpdateAny(
          () -> SubjectCache.invalidateUserContext(updated.getName()),
          "personas",
          "defaultPersona");
    }

    /**
     * SCIM links a user to the identity provider through externalId and scimUserName, so a change
     * to either is recorded like any other field. A PUT built from CreateUser may not carry them,
     * so a PUT without one keeps the stored value instead of unlinking the user; clear it with a
     * PATCH.
     */
    private void updateScimIdentity() {
      if (operation.isPut()) {
        if (updated.getExternalId() == null) {
          updated.setExternalId(original.getExternalId());
        }
        if (updated.getScimUserName() == null) {
          updated.setScimUserName(original.getScimUserName());
        }
      }
      compareAndUpdate(
          FIELD_EXTERNAL_ID,
          () -> recordChange(FIELD_EXTERNAL_ID, original.getExternalId(), updated.getExternalId()));
      compareAndUpdate(
          FIELD_SCIM_USER_NAME,
          () ->
              recordChange(
                  FIELD_SCIM_USER_NAME, original.getScimUserName(), updated.getScimUserName()));
    }

    private void keepServerRecordedTimes() {
      if (updated.getLastLoginTime() == null) {
        updated.setLastLoginTime(original.getLastLoginTime());
      }
      if (updated.getLastActivityTime() == null) {
        updated.setLastActivityTime(original.getLastActivityTime());
      }
    }

    private void updateAllowImpersonation() {
      if (operation.isPut()) {
        // CreateUser does not carry allowImpersonation; PUT must not wipe the stored grant
        updated.setAllowImpersonation(original.getAllowImpersonation());
      } else if (!Objects.equals(
          original.getAllowImpersonation(), updated.getAllowImpersonation())) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.readOnlyAttribute(USER, ALLOW_IMPERSONATION_FIELD));
      }
    }

    private void updateRoles(User original, User updated) {
      // Remove roles from original and add roles from updated
      deleteFrom(original.getId(), USER, Relationship.HAS, Entity.ROLE);
      assignRoles(updated, updated.getRoles());

      List<EntityReference> origRoles = listOrEmptyMutable(original.getRoles());
      List<EntityReference> updatedRoles = listOrEmptyMutable(updated.getRoles());

      origRoles.sort(EntityUtil.compareEntityReference);
      updatedRoles.sort(EntityUtil.compareEntityReference);

      List<EntityReference> added = new ArrayList<>();
      List<EntityReference> deleted = new ArrayList<>();
      recordListChange(
          ROLES_FIELD, origRoles, updatedRoles, added, deleted, EntityUtil.entityReferenceMatch);
    }

    @Override
    protected void updateDomains() {
      if (operation.isPut() && !nullOrEmpty(original.getDomains()) && updatedByBot()) {
        // Revert change to non-empty domain if it is being updated by a bot
        // This is to prevent bots from overwriting the domain. Domain need to be
        // updated with a PATCH request
        updated.setDomains(original.getDomains());
        return;
      }

      List<EntityReference> origDomains =
          filterValidDomains(listOrEmptyMutable(original.getDomains()));
      // Skip domains inherited from teams,they are handled in setInheritedFields().
      List<EntityReference> updatedDomains =
          filterValidDomains(listOrEmptyMutable(updated.getDomains())).stream()
              .filter(domain -> domain.getInherited() == null || !domain.getInherited())
              .collect(Collectors.toList());
      updated.setDomains(updatedDomains);

      // Remove Domains for the user
      deleteTo(original.getId(), USER, Relationship.HAS, Entity.DOMAIN);

      for (EntityReference domain : updatedDomains) {
        addRelationship(domain.getId(), original.getId(), Entity.DOMAIN, USER, Relationship.HAS);
      }

      origDomains.sort(EntityUtil.compareEntityReference);
      updatedDomains.sort(EntityUtil.compareEntityReference);

      List<EntityReference> added = new ArrayList<>();
      List<EntityReference> deleted = new ArrayList<>();
      recordListChange(
          FIELD_DOMAINS,
          origDomains,
          updatedDomains,
          added,
          deleted,
          EntityUtil.entityReferenceMatch);
    }

    private void updateTeams(User original, User updated) {
      List<EntityReference> origTeams = filterValidTeams(listOrEmpty(original.getTeams()));
      List<EntityReference> updatedTeams = filterValidTeams(listOrEmpty(updated.getTeams()));
      validateGroupTeams(updatedTeams);

      // Remove teams from original and add teams from updated
      deleteTo(original.getId(), USER, Relationship.HAS, Entity.TEAM);
      assignTeams(updated, updated.getTeams());

      origTeams.sort(EntityUtil.compareEntityReference);
      updatedTeams.sort(EntityUtil.compareEntityReference);

      List<EntityReference> added = new ArrayList<>();
      List<EntityReference> deleted = new ArrayList<>();
      recordListChange(
          TEAMS_FIELD, origTeams, updatedTeams, added, deleted, EntityUtil.entityReferenceMatch);

      // The teams' user counts changed. Rebuild their documents from full reads: a team read with
      // only its id and user count would blank the owners and domains in its document. There is
      // no retry locator, because the rebuild files a retry for each document it fails to write.
      List<EntityReference> changedTeams = Stream.concat(added.stream(), deleted.stream()).toList();
      searchRepository.deferIfFlushScopeActive(
          () -> searchRepository.updateEntitiesByReference(changedTeams),
          "reindexChangedTeams",
          null,
          null,
          Entity.TEAM);
    }

    private void updatePersonas(User original, User updated) {
      deleteTo(original.getId(), USER, Relationship.APPLIED_TO, Entity.PERSONA);
      assignPersonas(updated, updated.getPersonas());

      List<EntityReference> origPersonas = listOrEmpty(original.getPersonas());
      List<EntityReference> updatedPersonas = listOrEmpty(updated.getPersonas());

      origPersonas.sort(EntityUtil.compareEntityReference);
      updatedPersonas.sort(EntityUtil.compareEntityReference);

      List<EntityReference> added = new ArrayList<>();
      List<EntityReference> deleted = new ArrayList<>();

      recordListChange(
          "personas",
          origPersonas,
          updatedPersonas,
          added,
          deleted,
          EntityUtil.entityReferenceMatch);
      dropUnassignedDefaultPersona(deleted);
    }

    /**
     * A persona taken off the user is also dropped as their own default, unless a team still gives
     * it, so they stop holding it and fall back to the team or organization persona. The PATCH
     * named only personas, so the derived defaultPersona change is let into the change record.
     * ADR:2026-12-21-unassigning-a-persona-drops-it-as-the-users-default
     */
    private void dropUnassignedDefaultPersona(final List<EntityReference> unassigned) {
      final EntityReference ownDefault =
          getFromEntityRef(original.getId(), USER, Relationship.DEFAULTS_TO, Entity.PERSONA, false);
      if (shouldDropUnassignedDefault(ownDefault, unassigned)) {
        deleteTo(original.getId(), USER, Relationship.DEFAULTS_TO, Entity.PERSONA);
        droppedUnassignedDefault = true;
        recordChange(DEFAULT_PERSONA_FIELD, ownDefault, null, true);
        updated.setDefaultPersona(
            fallbackDefaultPersona(
                getInheritedPersonas(updated), UserRepository.this::systemDefaultPersonaReference));
      }
    }

    /**
     * True when the user's own default was just unassigned and no team gives it. A request that
     * names a different default has chosen it; one that names none (a PUT body) has not.
     */
    private boolean shouldDropUnassignedDefault(
        final EntityReference ownDefault, final List<EntityReference> unassigned) {
      final EntityReference requested = updated.getDefaultPersona();
      return !comparingSession
          && ownDefault != null
          && (requested == null || requested.getId().equals(ownDefault.getId()))
          && containsPersona(unassigned, ownDefault)
          && !containsPersona(getInheritedPersonas(updated), ownDefault);
    }

    @Override
    protected boolean shouldCompare(final String fieldName) {
      return super.shouldCompare(fieldName)
          || (droppedUnassignedDefault
              && !comparingSession
              && DEFAULT_PERSONA_FIELD.equals(fieldName));
    }

    private static boolean containsPersona(
        final List<EntityReference> personas, final EntityReference persona) {
      return personas.stream().anyMatch(candidate -> candidate.getId().equals(persona.getId()));
    }

    private void updateDefaultPersona(User original, User updated) {
      // Get the actual default persona from the database (not the system default)
      // The relationship is: persona --DEFAULTS_TO--> user, so we need to find FROM user
      EntityReference originalDefaultPersona =
          getFromEntityRef(original.getId(), USER, Relationship.DEFAULTS_TO, Entity.PERSONA, false);

      EntityReference updatedDefaultPersona = updated.getDefaultPersona();

      // A user without their own default reads back the fallback (team or organization persona).
      // Sending that value back unchanged is not a choice, so it must not be stored as one.
      boolean isFallbackBeingApplied =
          updatedDefaultPersona != null
              && originalDefaultPersona == null
              && isFallbackDefaultPersona(updatedDefaultPersona);

      if (!isFallbackBeingApplied) {
        if (originalDefaultPersona != null) {
          // Delete the relationship: persona --DEFAULTS_TO--> user
          deleteTo(original.getId(), USER, Relationship.DEFAULTS_TO, Entity.PERSONA);
        }
        assignDefaultPersona(updated, updatedDefaultPersona);
        recordChange("defaultPersona", originalDefaultPersona, updatedDefaultPersona, true);
      }
    }

    /**
     * A request body loses the {@code inherited} mark in prepare(), so its value is compared by id
     * with the team default the request read and with the fallback of both sides' teams: a
     * session-consolidated update compares an older version, whose teams are not the ones the
     * value was resolved from. The older version itself, replayed when consolidation reverts to
     * it, never goes through prepare() and keeps the mark of the team default it was read with,
     * even when that team's persona has changed since.
     */
    private boolean isFallbackDefaultPersona(EntityReference persona) {
      return Boolean.TRUE.equals(persona.getInherited())
          || persona.getId().equals(requestTeamDefaultId)
          || Stream.of(original, updated)
              .map(
                  user ->
                      fallbackDefaultPersona(
                          getInheritedPersonas(user),
                          UserRepository.this::systemDefaultPersonaReference))
              .anyMatch(fallback -> fallback != null && fallback.getId().equals(persona.getId()));
    }

    private void updatePersonaPreferences(User original, User updated) {
      var updatedPreferences = updated.getPersonaPreferences();

      if (updatedPreferences != null && !updatedPreferences.isEmpty()) {
        var userPersonas = updated.getPersonas();
        var assignedPersonaIds =
            userPersonas != null
                ? userPersonas.stream().map(EntityReference::getId).collect(Collectors.toSet())
                : new HashSet<UUID>();

        // Also include inherited persona IDs from team memberships
        var inheritedPersonas = updated.getInheritedPersonas();
        if (inheritedPersonas != null) {
          assignedPersonaIds.addAll(
              inheritedPersonas.stream().map(EntityReference::getId).collect(Collectors.toSet()));
        }

        // Get system default persona ID to allow preferences for it
        PersonaRepository personaRepository =
            (PersonaRepository) Entity.getEntityRepository(Entity.PERSONA);
        Persona systemDefaultPersona = personaRepository.getSystemDefaultPersona();
        UUID systemDefaultPersonaId =
            systemDefaultPersona != null ? systemDefaultPersona.getId() : null;

        for (var pref : updatedPreferences) {
          // Allow preferences for assigned/inherited personas OR system default persona
          boolean isAssignedPersona = assignedPersonaIds.contains(pref.getPersonaId());
          boolean isSystemDefaultPersona =
              systemDefaultPersonaId != null && systemDefaultPersonaId.equals(pref.getPersonaId());

          if (!isAssignedPersona && !isSystemDefaultPersona) {
            LOG.warn("Persona with ID {} is not assigned to this user", pref.getPersonaId());
          }
          if (pref.getLandingPageSettings() != null) {
            UserUtil.validateUserPersonaPreferencesImage(pref.getLandingPageSettings());
          }
        }
      }

      recordChange(
          "personaPreferences",
          original.getPersonaPreferences(),
          updated.getPersonaPreferences(),
          true);
    }

    private void updateAuthenticationMechanism(User original, User updated) {
      AuthenticationMechanism origAuthMechanism = original.getAuthenticationMechanism();
      AuthenticationMechanism updatedAuthMechanism = updated.getAuthenticationMechanism();
      if (updatedAuthMechanism == null) {
        // CreateUser and CSV rows never carry a person's mechanism, so its absence means "keep it".
        // Dropping it would erase the stored password, and the admin seeding at startup would then
        // reset the admin account to its default password.
        updated.setAuthenticationMechanism(origAuthMechanism);
        return;
      }
      if (origAuthMechanism == null) {
        recordChange(
            AUTH_MECHANISM_FIELD, original.getAuthenticationMechanism(), "new-encrypted-value");
      } else if (origAuthMechanism != null
          && updatedAuthMechanism != null
          && !JsonUtils.areEquals(origAuthMechanism, updatedAuthMechanism)) {
        recordChange(AUTH_MECHANISM_FIELD, "old-encrypted-value", "new-encrypted-value");
      }
    }
  }
}
