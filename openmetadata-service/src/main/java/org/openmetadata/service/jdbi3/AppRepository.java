package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.getEntityReferenceById;
import static org.openmetadata.service.util.UserUtil.getUser;

import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.AppConfigurationSecrets;
import org.openmetadata.service.apps.ApplicationHandler;
import org.openmetadata.service.exception.AppException;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.resources.apps.AppResource;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.TimezoneUtil;

@Slf4j
public class AppRepository extends EntityRepository<App> {
  public static final String APP_BOT_ROLE = "ApplicationBotRole";
  public static final String APP_BOT_IMPERSONATION_ROLE = "ApplicationBotImpersonationRole";

  public static final String UPDATE_FIELDS = "appConfiguration,appSchedule";

  // The alerts the app's own code created. The app->alert CONTAINS relationship is the only
  // record: the list is filled from it on every read, never stored, and cannot be patched
  // (ADR:2026-10-26-an-apps-alerts-come-from-its-code).
  private static final String EVENT_SUBSCRIPTIONS = "eventSubscriptions";
  static final String PATCH_READS_SECRET =
      "A patch cannot copy, move or test a secret of the app configuration.";
  private static final Set<Class<?>> LENIENT_EXTENSIONS = Set.of(McpToolCallUsage.class);

  public AppRepository() {
    super(
        AppResource.COLLECTION_PATH,
        Entity.APPLICATION,
        App.class,
        Entity.getCollectionDAO().applicationDAO(),
        UPDATE_FIELDS,
        UPDATE_FIELDS);
    supportsSearch = false;
    quoteFqn = true;
    fieldFetchers.put("bot", this::fetchAndSetBotUser);
    fieldFetchers.put(EVENT_SUBSCRIPTIONS, this::fetchAndSetEventSubscriptions);
  }

  @Override
  public void setFields(App entity, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    entity.setPipelines(
        fields.contains("pipelines") ? getIngestionPipelines(entity) : entity.getPipelines());
    entity.withBot(getBotUser(entity));
    entity.withEventSubscriptions(getEventSubscriptions(entity));
  }

  private List<EntityReference> getEventSubscriptions(App app) {
    return findTo(app.getId(), entityType, Relationship.CONTAINS, Entity.EVENT_SUBSCRIPTION);
  }

  // A list reads every app's alerts in one query, as a single read does in setFields.
  private void fetchAndSetEventSubscriptions(final List<App> apps, final EntityUtil.Fields fields) {
    setFieldFromMap(
        true,
        apps,
        batchFetchFromIdsManyToOne(apps, Relationship.CONTAINS, Entity.EVENT_SUBSCRIPTION),
        (app, subscriptions) -> app.setEventSubscriptions(listOrEmpty(subscriptions)));
  }

  @Override
  protected List<EntityReference> getIngestionPipelines(App service) {
    return findIngestionPipelines(service.getId());
  }

  private List<EntityReference> findIngestionPipelines(UUID appId) {
    return findTo(appId, entityType, Relationship.HAS, Entity.INGESTION_PIPELINE);
  }

  public AppMarketPlaceRepository getMarketPlace() {
    return (AppMarketPlaceRepository) Entity.getEntityRepository(Entity.APP_MARKET_PLACE_DEF);
  }

  @Override
  public void clearFields(App entity, EntityUtil.Fields fields) {
    /* Nothing to do */
  }

  /** A change event records the app with the secrets of its configuration masked. */
  @Override
  protected App forChangeEvent(App entity) {
    return AppConfigurationSecrets.asPerson(JsonUtils.deepCopy(entity, App.class));
  }

  /** A patch that sends the mask back for a secret of the configuration keeps the stored one. */
  @Override
  protected App restorePatchSecrets(App original, App updated) {
    AppConfigurationSecrets.restoreMasked(updated, original);
    return updated;
  }

  @Override
  public void prepare(App entity, boolean update) {
    if (entity.getAppSchedule() != null && entity.getAppSchedule().getTimezone() != null) {
      entity
          .getAppSchedule()
          .setTimezone(TimezoneUtil.normalize(entity.getAppSchedule().getTimezone()));
    }
    // Encrypt sensitive fields in appConfiguration before saving
    if (entity.getAppConfiguration() != null && entity.getClassName() != null) {
      try {
        org.openmetadata.service.apps.ApplicationHandler handler =
            org.openmetadata.service.apps.ApplicationHandler.getInstance();
        if (handler != null) {
          App encryptedApp =
              handler.appWithEncryptedAppConfiguration(
                  entity, Entity.getCollectionDAO(), Entity.getSearchRepository());
          entity.setAppConfiguration(encryptedApp.getAppConfiguration());
        }
      } catch (Exception e) {
        LOG.debug(
            "Could not encrypt app configuration for {}: {}", entity.getName(), e.getMessage());
      }
    }
  }

  public EntityReference createNewAppBot(App application) {
    return createNewAppBot(application, false);
  }

  public EntityReference createNewAppBot(App application, boolean allowImpersonation) {
    String botName = String.format("%sBot", application.getName());
    BotRepository botRepository = (BotRepository) Entity.getEntityRepository(Entity.BOT);
    UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    User botUser;
    Bot bot;
    try {
      botUser = userRepository.getByName(null, botName, userRepository.getFields("id"));
      if (!Boolean.TRUE.equals(botUser.getIsBot())) {
        throw BadRequestException.of(
            String.format(
                "User '%s' already exists and is not a bot, so it cannot be the bot of application"
                    + " '%s'. Rename or delete that user first.",
                botUser.getName(), application.getName()));
      }
    } catch (EntityNotFoundException ex) {
      // Get Bot Role - use impersonation role if allowImpersonation is true
      String roleName = allowImpersonation ? APP_BOT_IMPERSONATION_ROLE : APP_BOT_ROLE;
      EntityReference roleRef =
          Entity.getEntityReferenceByName(Entity.ROLE, roleName, Include.NON_DELETED);
      // Create Bot User
      AuthenticationMechanism authMechanism =
          new AuthenticationMechanism()
              .withAuthType(AuthenticationMechanism.AuthType.JWT)
              .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));
      CreateUser createUser =
          new CreateUser()
              .withName(botName)
              .withDisplayName(application.getDisplayName())
              .withEmail(String.format("%s@openmetadata.org", botName))
              .withIsAdmin(false)
              .withIsBot(true)
              .withAuthenticationMechanism(authMechanism)
              .withRoles(List.of(roleRef.getId()));
      User user = getUser("admin", createUser);

      // Set User Ownership to the application creator
      user.setOwners(application.getOwners());
      user.setAllowImpersonation(allowImpersonation);

      // Set Auth Mechanism in Bot
      JWTAuthMechanism jwtAuthMechanism = (JWTAuthMechanism) authMechanism.getConfig();
      authMechanism.setConfig(
          JWTTokenGenerator.getInstance()
              .generateJWTToken(user, jwtAuthMechanism.getJWTTokenExpiry()));
      user.setAuthenticationMechanism(authMechanism);

      // Create User
      botUser = userRepository.createInternal(user);
    }

    try {
      bot = botRepository.findByName(botName, Include.NON_DELETED);
    } catch (EntityNotFoundException ex) {
      Bot appBot =
          new Bot()
              .withId(UUID.randomUUID())
              .withName(botName)
              .withDisplayName(application.getDisplayName())
              .withUpdatedBy("admin")
              .withUpdatedAt(System.currentTimeMillis())
              .withBotUser(botUser.getEntityReference())
              .withProvider(ProviderType.USER)
              .withFullyQualifiedName(botName);

      // Create Bot with above user
      bot = botRepository.createInternal(appBot);
    }

    if (bot != null) {
      return bot.getEntityReference();
    }
    LOG.error("System Failed in Creating a Bot for the Application.");
    return null;
  }

  public List<EntityReference> listAllAppsReference() {
    return daoCollection.applicationDAO().listAppsRef();
  }

  // openMetadataServerConnection and privateConfiguration are runtime-only fields
  // (re-injected on demand by ApplicationHandler.setAppRuntimeProperties). They carry
  // secrets (app bot JWT, external tokens) and must never be persisted or serialized.
  public static final List<String> RUNTIME_SECRET_FIELDS =
      List.of("openMetadataServerConnection", "privateConfiguration");

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    List<String> strippedFields = new ArrayList<>(RUNTIME_SECRET_FIELDS);
    strippedFields.add("bot");
    strippedFields.add(EVENT_SUBSCRIPTIONS);
    return strippedFields;
  }

  @Override
  protected List<String> getFieldsHiddenFromHistory() {
    final List<String> hiddenFields = new ArrayList<>(RUNTIME_SECRET_FIELDS);
    hiddenFields.add(EVENT_SUBSCRIPTIONS);
    return hiddenFields;
  }

  @Override
  protected void validatePatch(App original, App updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    if (JsonUtils.extractPatchedFields(patch).contains(EVENT_SUBSCRIPTIONS)) {
      throw new BadRequestException(
          "An app's eventSubscriptions are the alerts its own code created and cannot be patched");
    }
    if (AppConfigurationSecrets.readsSecret(original, patch)) {
      throw new BadRequestException(PATCH_READS_SECRET);
    }
    // Checked here, once restorePatchSecrets has put back the secrets the patch sent masked.
    if (!Objects.equals(original.getAppConfiguration(), updated.getAppConfiguration())) {
      ApplicationHandler.getInstance()
          .validateConfigurationForSave(
              updated, Entity.getCollectionDAO(), Entity.getSearchRepository());
    }
  }

  @Override
  public void storeEntity(App entity, boolean update) {
    store(entity, update);
  }

  @Override
  public void storeEntities(List<App> entities) {
    storeMany(entities);
  }

  public EntityReference getBotUser(App application) {
    return application.getBot() != null
        ? application.getBot()
        : getToEntityRef(application.getId(), Relationship.CONTAINS, Entity.BOT, false);
  }

  public void fetchAndSetBotUser(List<App> apps, EntityUtil.Fields fields) {
    if (apps == null || apps.isEmpty()) {
      return;
    }
    setFieldFromMap(true, apps, batchFetchBots(apps), App::setBot);
  }

  private Map<UUID, EntityReference> batchFetchBots(List<App> apps) {
    var botsMap = new HashMap<UUID, EntityReference>();
    if (apps == null || apps.isEmpty()) {
      return botsMap;
    }

    // Single batch query to get all bots relationships
    var records =
        daoCollection
            .relationshipDAO()
            .findToBatch(entityListToStrings(apps), Relationship.CONTAINS.ordinal(), Entity.BOT);

    // Group bots by ID
    records.forEach(
        record -> {
          var appId = UUID.fromString(record.getFromId());
          var botRef = getEntityReferenceById(Entity.BOT, UUID.fromString(record.getToId()), ALL);
          botsMap.put(appId, botRef);
        });

    return botsMap;
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<App> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(App::getId).toList();
    deleteFromMany(ids, Entity.APPLICATION, Relationship.CONTAINS, Entity.BOT);
  }

  @Override
  public void storeRelationships(App entity) {
    if (entity.getBot() != null) {
      addRelationship(
          entity.getId(),
          entity.getBot().getId(),
          Entity.APPLICATION,
          Entity.BOT,
          Relationship.CONTAINS);
    }
  }

  public final List<App> listAll() {
    List<String> jsons = dao.listAfterWithOffset(Integer.MAX_VALUE, 0);
    List<App> entities = new ArrayList<>();
    for (String json : jsons) {
      App entity = JsonUtils.readValue(json, App.class);
      entities.add(entity);
    }
    return entities;
  }

  public ResultList<AppRunRecord> listAppRuns(App app, int limitParam, int offset) {
    return listAppExtensionById(
        app, limitParam, offset, AppRunRecord.class, AppExtension.ExtensionType.STATUS, null);
  }

  public ResultList<AppRunRecord> listAppRuns(App app, int limitParam, int offset, UUID service) {
    return listAppExtensionById(
        app, limitParam, offset, AppRunRecord.class, AppExtension.ExtensionType.STATUS, service);
  }

  public AppRunRecord getLatestAppRuns(App app) {
    return getLatestExtensionById(app, AppRunRecord.class, AppExtension.ExtensionType.STATUS, null);
  }

  public AppRunRecord getLatestAppRuns(App app, UUID service) {
    return getLatestExtensionById(
        app, AppRunRecord.class, AppExtension.ExtensionType.STATUS, service);
  }

  public Optional<AppRunRecord> getLatestAppRunsOptional(App app) {
    return getLatestExtensionByIdOptional(
        app, AppRunRecord.class, AppExtension.ExtensionType.STATUS, null);
  }

  public Optional<AppRunRecord> getLatestAppRunsOptional(App app, UUID service) {
    return getLatestExtensionByIdOptional(
        app, AppRunRecord.class, AppExtension.ExtensionType.STATUS, service);
  }

  public AppRunRecord getLatestAppRunsAfterStartTime(App app, long startTime) {
    return getLatestExtensionAfterStartTimeById(
        app, startTime, AppRunRecord.class, AppExtension.ExtensionType.STATUS);
  }

  public <T> ResultList<T> listAppExtensionByName(
      App app,
      int limitParam,
      int offset,
      Class<T> clazz,
      AppExtension.ExtensionType extensionType) {
    int total =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionCountByName(app.getName(), extensionType.toString());
    List<T> entities = new ArrayList<>();
    if (limitParam > 0) {
      List<String> jsons =
          daoCollection
              .appExtensionTimeSeriesDao()
              .listAppExtensionByName(app.getName(), limitParam, offset, extensionType.toString());
      for (String json : jsons) {
        T entity = JsonUtils.readValue(json, clazz);
        entities.add(entity);
      }

      return new ResultList<>(entities, offset, total);
    } else {
      // limit == 0 , return total count of entity.
      return new ResultList<>(entities, null, total);
    }
  }

  public <T> ResultList<T> listAppExtensionById(
      App app,
      int limitParam,
      int offset,
      Class<T> clazz,
      AppExtension.ExtensionType extensionType) {
    return listAppExtensionById(app, limitParam, offset, clazz, extensionType, null);
  }

  public <T> ResultList<T> listAppExtensionById(
      App app,
      int limitParam,
      int offset,
      Class<T> clazz,
      AppExtension.ExtensionType extensionType,
      UUID service) {
    int total =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionCount(app.getId().toString(), extensionType.toString(), service);
    List<T> entities = new ArrayList<>();
    if (limitParam > 0) {
      // forward scrolling, if after == null then first page is being asked
      List<String> jsons =
          daoCollection
              .appExtensionTimeSeriesDao()
              .listAppExtension(
                  app.getId().toString(), limitParam, offset, extensionType.toString(), service);
      for (String json : jsons) {
        T entity = JsonUtils.readValue(json, clazz);
        entities.add(entity);
      }
      return new ResultList<>(entities, offset, total);
    } else {
      // limit == 0 , return total count of entity.
      return new ResultList<>(entities, null, total);
    }
  }

  public <T> ResultList<T> listAppExtensionAfterTimeByName(
      App app,
      long startTime,
      int limitParam,
      int offset,
      Class<T> clazz,
      AppExtension.ExtensionType extensionType) {
    int total =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionCountAfterTimeByName(
                app.getName(), startTime, extensionType.toString());
    List<T> entities = new ArrayList<>();
    if (limitParam > 0) {
      List<String> jsons =
          daoCollection
              .appExtensionTimeSeriesDao()
              .listAppExtensionAfterTimeByName(
                  app.getName(), limitParam, offset, startTime, extensionType.toString());
      for (String json : jsons) {
        T entity = JsonUtils.readValue(json, clazz);
        entities.add(entity);
      }

      return new ResultList<>(entities, offset, total);
    } else {
      return new ResultList<>(entities, null, total);
    }
  }

  /**
   * Page through extensions inside a half-open {@code [startTime, endTime)} window. Unlike
   * {@link #listAppExtensionAfterTimeByName}, the SQL filter excludes rows at or after
   * {@code endTime} so OFFSET pagination stays correct even when new rows are inserted
   * concurrently. Useful for any counter that aggregates across multiple pages.
   *
   * <p><b>Known limitation:</b> the {@code apps_extension_time_series} table has no surrogate
   * primary key, so the ORDER BY tie-breaker is limited to {@code timestamp}. Two writes that
   * land in the same millisecond can be ordered non-deterministically across separate page
   * queries, causing one row near a page boundary to be skipped or counted twice. At
   * {@link org.openmetadata.service.resources.mcp.McpUsageResource}'s page size (1000) the risk
   * is bounded and acceptable for a growth-metric dashboard. Adding a deterministic
   * tie-breaker would require a schema migration to introduce a surrogate id column.
   */
  public <T> List<T> listAppExtensionInWindowByName(
      App app,
      long startTime,
      long endTime,
      int limitParam,
      int offset,
      Class<T> clazz,
      AppExtension.ExtensionType extensionType) {
    if (limitParam <= 0) {
      return new ArrayList<>();
    }
    List<String> jsons =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionInWindowByName(
                app.getName(), limitParam, offset, startTime, endTime, extensionType.toString());
    List<T> entities = new ArrayList<>(jsons.size());
    for (String json : jsons) {
      entities.add(readWindowedExtension(json, clazz));
    }
    return entities;
  }

  /**
   * MCP usage rows are read leniently: a later release may add fields to them while servers of this
   * release still read the rows, during a rolling upgrade or after a rollback, here and in Collate's
   * billing and telemetry readers. Other extensions keep the strict read.
   * ADR:2026-11-12-mcp-registration-policy-and-admin-revocation
   */
  static <T> T readWindowedExtension(final String json, final Class<T> clazz) {
    return LENIENT_EXTENSIONS.contains(clazz)
        ? JsonUtils.readValueLenient(json, clazz)
        : JsonUtils.readValue(json, clazz);
  }

  public <T> ResultList<T> listAppExtensionAfterTimeById(
      App app,
      long startTime,
      int limitParam,
      int offset,
      Class<T> clazz,
      AppExtension.ExtensionType extensionType) {
    int total =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionCountAfterTime(
                app.getId().toString(), startTime, extensionType.toString());
    List<T> entities = new ArrayList<>();
    if (limitParam > 0) {
      // forward scrolling, if after == null then first page is being asked
      List<String> jsons =
          daoCollection
              .appExtensionTimeSeriesDao()
              .listAppExtensionAfterTime(
                  app.getId().toString(), limitParam, offset, startTime, extensionType.toString());
      for (String json : jsons) {
        T entity = JsonUtils.readValue(json, clazz);
        entities.add(entity);
      }
      return new ResultList<>(entities, offset, total);
    } else {
      // limit == 0 , return total count of entity.
      return new ResultList<>(entities, null, total);
    }
  }

  public <T> T getLatestExtensionByName(
      App app, Class<T> clazz, AppExtension.ExtensionType extensionType) {
    List<String> result =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionByName(app.getName(), 1, 0, extensionType.toString());
    if (nullOrEmpty(result)) {
      throw AppException.byExtension(extensionType);
    }
    return JsonUtils.readValue(result.get(0), clazz);
  }

  public <T> T getLatestExtensionById(
      App app, Class<T> clazz, AppExtension.ExtensionType extensionType, UUID service) {
    return getLatestExtensionByIdOptional(app, clazz, extensionType, service)
        .orElseThrow(() -> AppException.byExtension(extensionType));
  }

  public <T> Optional<T> getLatestExtensionByIdOptional(
      App app, Class<T> clazz, AppExtension.ExtensionType extensionType, UUID service) {
    List<String> result =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtension(app.getId().toString(), 1, 0, extensionType.toString(), service);
    if (nullOrEmpty(result)) {
      return Optional.empty();
    }
    return Optional.of(JsonUtils.readValue(result.get(0), clazz));
  }

  public <T> T getLatestExtensionAfterStartTimeByName(
      App app, long startTime, Class<T> clazz, AppExtension.ExtensionType extensionType) {
    List<String> result =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionAfterTimeByName(
                app.getName(), 1, 0, startTime, extensionType.toString());
    if (nullOrEmpty(result)) {
      throw AppException.byExtension(extensionType);
    }
    return JsonUtils.readValue(result.get(0), clazz);
  }

  public <T> T getLatestExtensionAfterStartTimeById(
      App app, long startTime, Class<T> clazz, AppExtension.ExtensionType extensionType) {
    List<String> result =
        daoCollection
            .appExtensionTimeSeriesDao()
            .listAppExtensionAfterTime(
                app.getId().toString(), 1, 0, startTime, extensionType.toString());
    if (nullOrEmpty(result)) {
      throw AppException.byExtension(extensionType);
    }
    return JsonUtils.readValue(result.get(0), clazz);
  }

  /**
   * Hard-deletes the app's pipelines before {@code super} removes its bot, so a pipeline delete that
   * fails leaves the app its bot, which opening and uninstalling the app need. Refused in the
   * pipeline's {@code preDelete}, as Collate's hybrid-runner check does, it leaves the app row, its
   * bot and its pipeline untouched; failing later, it leaves the app without that pipeline. A
   * non-recursive delete is rejected while the app still contains its bot, so it must not take the
   * pipelines first; it leaves them to {@link #entitySpecificCleanup}.
   */
  @Override
  protected void deleteChildren(UUID id, boolean recursive, boolean hardDelete, String updatedBy) {
    if (hardDelete && recursive) {
      deleteIngestionPipelines(id);
    }
    super.deleteChildren(id, recursive, hardDelete, updatedBy);
  }

  /**
   * Reached exclusively from {@code cleanup()}, which the delete path runs on the hard-delete
   * branch only — so an app's run history survives a (reversible) soft delete and comes back with
   * the app on restore. LIMITS extensions are deliberately left in place: they are meant to carry
   * over between installations of the same app.
   */
  @Override
  protected void entitySpecificCleanup(App app) {
    deleteIngestionPipelines(app.getId());
    daoCollection
        .appExtensionTimeSeriesDao()
        .delete(app.getId().toString(), AppExtension.ExtensionType.STATUS.toString());
  }

  private void deleteIngestionPipelines(UUID appId) {
    findIngestionPipelines(appId)
        .forEach(
            pipeline ->
                Entity.deleteEntity(
                    Entity.ADMIN_USER_NAME, pipeline.getType(), pipeline.getId(), true, true));
  }

  @Override
  public EntityRepository<App>.EntityUpdater getUpdater(
      App original, App updated, Operation operation, ChangeSource changeSource) {
    return new AppUpdater(original, updated, operation);
  }

  public App addEventSubscription(App app, EventSubscription eventSubscription) {
    addRelationship(
        app.getId(),
        eventSubscription.getId(),
        Entity.APPLICATION,
        Entity.EVENT_SUBSCRIPTION,
        Relationship.CONTAINS);
    List<EntityReference> subscriptions = new ArrayList<>(listOrEmpty(app.getEventSubscriptions()));
    subscriptions.removeIf(sub -> sub.getId().equals(eventSubscription.getId()));
    subscriptions.add(eventSubscription.getEntityReference());
    return JsonUtils.deepCopy(app, App.class).withEventSubscriptions(subscriptions);
  }

  public App deleteEventSubscription(App app, UUID eventSubscriptionId) {
    deleteRelationship(
        app.getId(),
        Entity.APPLICATION,
        eventSubscriptionId,
        Entity.EVENT_SUBSCRIPTION,
        Relationship.CONTAINS);
    List<EntityReference> subscriptions = new ArrayList<>(listOrEmpty(app.getEventSubscriptions()));
    subscriptions.removeIf(sub -> sub.getId().equals(eventSubscriptionId));
    return JsonUtils.deepCopy(app, App.class).withEventSubscriptions(subscriptions);
  }

  public void updateAppStatus(UUID appID, AppRunRecord record) {
    daoCollection
        .appExtensionTimeSeriesDao()
        .update(
            appID.toString(),
            JsonUtils.pojoToJson(record),
            record.getTimestamp(),
            AppExtension.ExtensionType.STATUS.toString());
  }

  public void addAppStatus(AppRunRecord record) {
    daoCollection
        .appExtensionTimeSeriesDao()
        .insert(JsonUtils.pojoToJson(record), AppExtension.ExtensionType.STATUS.toString());
  }

  public class AppUpdater extends EntityUpdater {
    public AppUpdater(App original, App updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate(
          "appConfiguration",
          () ->
              recordChange(
                  "appConfiguration",
                  original.getAppConfiguration(),
                  updated.getAppConfiguration()));
      compareAndUpdate(
          "appSchedule",
          () -> recordChange("appSchedule", original.getAppSchedule(), updated.getAppSchedule()));
      compareAndUpdate("bot", () -> recordChange("bot", original.getBot(), updated.getBot()));
    }
  }
}
