package org.openmetadata.service.apps;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.apps.scheduler.AppScheduler.APPS_JOB_GROUP;
import static org.openmetadata.service.apps.scheduler.AppScheduler.APP_INFO_KEY;
import static org.openmetadata.service.apps.scheduler.AppScheduler.APP_NAME;

import io.dropwizard.configuration.ConfigurationException;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.configuration.apps.AppPrivateConfig;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.bundles.rdf.RdfIndexRunRecovery;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.AppRepository;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.EventSubscriptionRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.SchedulerException;
import org.quartz.impl.matchers.GroupMatcher;

@Slf4j
public class ApplicationHandler {

  private static final String CACHE_WARMUP_APPLICATION = "CacheWarmupApplication";

  /** Recovers its own runs: its distributed job can outlive the server that started it. */
  private static final String SEARCH_INDEXING_APPLICATION = "SearchIndexingApplication";

  @Getter private static ApplicationHandler instance;
  private final OpenMetadataApplicationConfig config;
  private final AppRepository appRepository;
  private final EventSubscriptionRepository eventSubscriptionRepository;
  private final ConfigurationReader configReader = new ConfigurationReader();

  private ApplicationHandler(OpenMetadataApplicationConfig config) {
    this.config = config;
    this.appRepository = new AppRepository();
    this.eventSubscriptionRepository = new EventSubscriptionRepository();
  }

  public static void initialize(OpenMetadataApplicationConfig config) {
    if (instance != null) {
      return;
    }
    instance = new ApplicationHandler(config);
    instance.cleanupStaleJobs();
  }

  /**
   * Load the apps' OM configuration and private parameters
   */
  public void setAppRuntimeProperties(App app) {
    app.setOpenMetadataServerConnection(
        new OpenMetadataConnectionBuilder(config, app.getBot().getName()).build());
    app.setEnabled(isEnabled(app.getName()));
    try {
      AppPrivateConfig appPrivateConfig = configReader.readConfigFromResource(app.getName());

      if (appPrivateConfig.getParameters() != null
          && appPrivateConfig.getParameters().getAdditionalProperties() != null) {
        app.setPrivateConfiguration(appPrivateConfig.getParameters().getAdditionalProperties());
      }
    } catch (IOException e) {
      LOG.debug("Config file for app {} not found: ", app.getName(), e);
    } catch (ConfigurationException e) {
      LOG.error("Error reading config file for app {}", app.getName(), e);
    }
  }

  public Boolean isEnabled(String appName) {
    Boolean configuredEnabled = readConfiguredEnabled(appName);
    if (Boolean.FALSE.equals(configuredEnabled)) {
      return false;
    }
    if (CACHE_WARMUP_APPLICATION.equals(appName)) {
      return isCacheWarmupAvailable();
    }
    return configuredEnabled;
  }

  private Boolean readConfiguredEnabled(String appName) {
    try {
      AppPrivateConfig appPrivateConfig = configReader.readConfigFromResource(appName);
      return appPrivateConfig.getEnabled();
    } catch (IOException e) {
      LOG.debug("Config file for app {} not found: ", appName, e);
      return true;
    } catch (ConfigurationException e) {
      LOG.error("Error reading config file for app {}", appName, e);
      return true;
    }
  }

  private boolean isCacheWarmupAvailable() {
    CacheConfig cacheConfig = CacheBundle.getCacheConfig();
    return cacheConfig != null
        && cacheConfig.provider != CacheConfig.Provider.none
        && CacheBundle.getCachedEntityDao() != null
        && CacheBundle.getCacheProvider().available();
  }

  public void cleanupStaleJobs() {
    try {
      LOG.info("Cleaning up stale application jobs from previous server runs");
      final long startedAt = System.currentTimeMillis();
      final CollectionDAO.AppExtensionTimeSeries runs =
          Entity.getCollectionDAO().appExtensionTimeSeriesDao();
      final List<String> running = runs.listAppNamesWithRunningStatus();
      // Search and RDF indexing runs can still be executing on another server; their own
      // recovery reads the run's lock to tell a live run from one whose server stopped.
      final List<String> appNames =
          running.stream()
              .filter(appName -> !SEARCH_INDEXING_APPLICATION.equals(appName))
              .filter(appName -> !RdfIndexRunRecovery.APP_NAME.equals(appName))
              .toList();
      if (!appNames.isEmpty()) {
        runs.markRunningEntriesInterrupted(
            appNames, AppRunInterruption.stillRunningAtStartup(), startedAt, startedAt);
      }
      if (running.contains(RdfIndexRunRecovery.APP_NAME)) {
        RdfIndexRunRecovery.forServer().recover(startedAt);
      }
      LOG.info("Stale application jobs cleanup completed successfully");
    } catch (Exception e) {
      LOG.error("Failed to cleanup stale application jobs", e);
    }
  }

  public void triggerApplicationOnDemand(
      App app,
      CollectionDAO daoCollection,
      SearchRepository searchRepository,
      Map<String, Object> configPayload) {
    triggerApplicationOnDemand(app, daoCollection, searchRepository, configPayload, null);
  }

  /**
   * @param triggeredBy principal that requested this run, recorded on the run record.
   */
  public void triggerApplicationOnDemand(
      App app,
      CollectionDAO daoCollection,
      SearchRepository searchRepository,
      Map<String, Object> configPayload,
      String triggeredBy) {
    initializeApplicationForTrigger(app, daoCollection, searchRepository, triggeredBy)
        .triggerOnDemand(configPayload);
  }

  public AbstractNativeApplication initializeApplicationForTrigger(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository, String triggeredBy) {
    try {
      AbstractNativeApplication application = runAppInit(app, daoCollection, searchRepository);
      application.setTriggeredBy(triggeredBy);
      return application;
    } catch (ClassNotFoundException
        | NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      LOG.error("Failed to install application {}", app.getName(), e);
      throw AppException.byMessage(
          app.getName(), "triggerOnDemand", e.getMessage(), Response.Status.INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Ask the application to check the configuration that is about to be stored. The instance comes
   * from its constructor alone: {@code init} registers the app in the application context and the
   * install steps schedule it, and neither must happen for a configuration that may be refused. An
   * application that inherits the default check is not built, because that check accepts every
   * configuration.
   */
  public void validateConfigurationForSave(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository) {
    try {
      Optional<Class<? extends AbstractNativeApplication>> nativeClass =
          findNativeApplicationClass(app.getClassName())
              .filter(ApplicationHandler::declaresOwnSaveCheck);
      if (nativeClass.isPresent()) {
        nativeClass
            .get()
            .getDeclaredConstructor(CollectionDAO.class, SearchRepository.class)
            .newInstance(daoCollection, searchRepository)
            .validateConfigForSave(configurationAsMap(app));
      }
    } catch (NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      LOG.error("Failed to check the configuration of application {}", app.getName(), e);
      throw AppException.byMessage(
          app.getName(), "validateConfig", e.getMessage(), Response.Status.INTERNAL_SERVER_ERROR);
    }
  }

  private static Optional<Class<? extends AbstractNativeApplication>> findNativeApplicationClass(
      String className) {
    try {
      Class<?> clz = Class.forName(className);
      return AbstractNativeApplication.class.isAssignableFrom(clz)
          ? Optional.of(clz.asSubclass(AbstractNativeApplication.class))
          : Optional.empty();
    } catch (ClassNotFoundException e) {
      return Optional.empty();
    }
  }

  /** Keep apps using the default unscoped trigger behind the app grant even during initialization. */
  public static boolean preparesOwnTrigger(String className) {
    return className != null
        && findNativeApplicationClass(className)
            .filter(
                clz -> {
                  try {
                    return clz.getMethod("prepareTrigger", Map.class).getDeclaringClass()
                        != NativeApplication.class;
                  } catch (NoSuchMethodException failure) {
                    throw new IllegalStateException(failure);
                  }
                })
            .isPresent();
  }

  private static boolean declaresOwnSaveCheck(Class<? extends AbstractNativeApplication> clz) {
    try {
      return clz.getMethod("validateConfigForSave", Map.class).getDeclaringClass()
          != AbstractNativeApplication.class;
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Map<String, Object> configurationAsMap(App app) {
    Map<String, Object> configuration = JsonUtils.getMap(app.getAppConfiguration());
    return configuration == null ? new HashMap<>() : configuration;
  }

  public void installApplication(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository, String installedBy) {
    try {
      runAppInit(app, daoCollection, searchRepository).install(installedBy);
    } catch (ClassNotFoundException
        | NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      LOG.error("Failed to install application {}", app.getName(), e);
      throw AppException.byMessage(
          app.getName(), "install", e.getMessage(), Response.Status.INTERNAL_SERVER_ERROR);
    }
  }

  public void uninstallApplication(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository) {
    try {
      runAppInit(app, daoCollection, searchRepository, true).uninstall();
    } catch (ClassNotFoundException
        | NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      LOG.error("Failed to uninstall application {}", app.getName(), e);
      throw AppException.byMessage(
          app.getName(), "install", e.getMessage(), Response.Status.INTERNAL_SERVER_ERROR);
    }
  }

  public App appWithDecryptedAppConfiguration(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository) {
    try {
      final App runtimeApp = JsonUtils.deepCopy(app, App.class);
      Map<String, Object> decryptedAppConfig =
          runAppInit(runtimeApp, daoCollection, searchRepository, true)
              .decryptConfiguration(JsonUtils.getMap(runtimeApp.getAppConfiguration()));
      return app.withAppConfiguration(decryptedAppConfig).withEnabled(runtimeApp.getEnabled());
    } catch (ClassNotFoundException
        | NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      LOG.error("Failed to decrypt application configuration for {}", app.getName(), e);
      throw AppException.byMessage(
          app.getName(),
          "decryptAppConfiguration",
          e.getMessage(),
          Response.Status.INTERNAL_SERVER_ERROR);
    }
  }

  public App appWithEncryptedAppConfiguration(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository) {
    try {
      final App runtimeApp = JsonUtils.deepCopy(app, App.class);
      Map<String, Object> encryptedAppConfig =
          runAppInit(runtimeApp, daoCollection, searchRepository, true)
              .encryptConfiguration(JsonUtils.getMap(runtimeApp.getAppConfiguration()));
      return app.withAppConfiguration(encryptedAppConfig).withEnabled(runtimeApp.getEnabled());
    } catch (ClassNotFoundException
        | NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      LOG.error("Failed to encrypt application configuration for {}", app.getName(), e);
      throw AppException.byMessage(
          app.getName(),
          "encryptAppConfiguration",
          e.getMessage(),
          Response.Status.INTERNAL_SERVER_ERROR);
    }
  }

  public void configureApplication(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository) {
    try {
      runAppInit(app, daoCollection, searchRepository).configure();
    } catch (ClassNotFoundException
        | NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      LOG.error("Failed to configure application {}", app.getName(), e);
      throw AppException.byMessage(
          app.getName(), "configure", e.getMessage(), Response.Status.INTERNAL_SERVER_ERROR);
    }
  }

  public void performCleanup(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository, String deletedBy) {
    try {
      runAppInit(app, daoCollection, searchRepository, true).cleanup();
    } catch (ClassNotFoundException
        | NoSuchMethodException
        | InvocationTargetException
        | InstantiationException
        | IllegalAccessException e) {
      throw new RuntimeException(e);
    }
    deleteEventSubscriptions(app, deletedBy);
  }

  private void deleteEventSubscriptions(App app, String deletedBy) {
    listOrEmpty(app.getEventSubscriptions())
        .forEach(
            eventSubscriptionReference -> {
              try {
                EventSubscription eventSub =
                    eventSubscriptionRepository.find(
                        eventSubscriptionReference.getId(), Include.ALL);
                eventSubscriptionRepository.delete(deletedBy, eventSub.getId(), false, true);
              } catch (EntityNotFoundException e) {
                LOG.debug("Event subscription {} not found", eventSubscriptionReference.getId());
              }
            });
  }

  public AbstractNativeApplication runAppInit(
      App app, CollectionDAO daoCollection, SearchRepository searchRepository)
      throws ClassNotFoundException,
          NoSuchMethodException,
          InvocationTargetException,
          InstantiationException,
          IllegalAccessException {
    return runAppInit(app, daoCollection, searchRepository, false);
  }

  public AbstractNativeApplication runAppInit(
      App app,
      CollectionDAO daoCollection,
      SearchRepository searchRepository,
      boolean skipEnabledCheck)
      throws ClassNotFoundException,
          NoSuchMethodException,
          InvocationTargetException,
          InstantiationException,
          IllegalAccessException {
    // add private runtime properties
    setAppRuntimeProperties(app);
    Class<? extends AbstractNativeApplication> clz =
        Class.forName(app.getClassName()).asSubclass(AbstractNativeApplication.class);
    AbstractNativeApplication resource =
        clz.getDeclaredConstructor(CollectionDAO.class, SearchRepository.class)
            .newInstance(daoCollection, searchRepository);
    if (!skipEnabledCheck && Boolean.FALSE.equals(app.getEnabled())) {
      resource.raiseNotEnabledMessage(app);
    }

    resource.init(app);

    return resource;
  }

  public void migrateQuartzConfig(App application) throws SchedulerException {
    JobDetail jobDetails =
        AppScheduler.getInstance()
            .getScheduler()
            .getJobDetail(new JobKey(application.getName(), APPS_JOB_GROUP));
    if (jobDetails == null) {
      return;
    }
    JobDataMap jobDataMap = jobDetails.getJobDataMap();
    if (jobDataMap == null) {
      return;
    }
    String appInfo = jobDataMap.getString(APP_INFO_KEY);
    if (appInfo == null) {
      return;
    }
    LOG.info("migrating app quartz configuration for {}", application.getName());
    App updatedApp = JsonUtils.readOrConvertValue(appInfo, App.class);
    App currentApp = appRepository.getDao().findEntityById(application.getId());
    updatedApp.setOpenMetadataServerConnection(null);
    updatedApp.setPrivateConfiguration(null);
    updatedApp.setScheduleType(currentApp.getScheduleType());
    updatedApp.setAppSchedule(currentApp.getAppSchedule());
    updatedApp.setUpdatedBy(currentApp.getUpdatedBy());
    updatedApp.setFullyQualifiedName(currentApp.getFullyQualifiedName());
    EntityRepository<App>.EntityUpdater updater =
        appRepository.getUpdater(currentApp, updatedApp, EntityRepository.Operation.PATCH, null);
    updater.update();
    AppScheduler.getInstance().deleteScheduledApplication(updatedApp);
    LOG.info(
        "migrated app configuration for {}, will be rescheduled by install()",
        application.getName());
  }

  public void fixCorruptedInstallation(App application) throws SchedulerException {
    JobDetail jobDetails =
        AppScheduler.getInstance()
            .getScheduler()
            .getJobDetail(new JobKey(application.getName(), APPS_JOB_GROUP));
    if (jobDetails == null) {
      return;
    }
    JobDataMap jobDataMap = jobDetails.getJobDataMap();
    if (jobDataMap == null) {
      return;
    }
    String appName = jobDataMap.getString(APP_NAME);
    if (appName == null) {
      LOG.info(
          "corrupt entry for app {}, deleting corrupt job. Will be rescheduled by install()",
          application.getName());
      App app = appRepository.getDao().findEntityByName(application.getName());
      AppScheduler.getInstance().deleteScheduledApplication(app);
    }
  }

  public void removeOldJobs(App app) throws SchedulerException {
    Collection<JobKey> jobKeys =
        AppScheduler.getInstance()
            .getScheduler()
            .getJobKeys(GroupMatcher.groupContains(APPS_JOB_GROUP));
    jobKeys.forEach(
        jobKey -> {
          try {
            Class<?> clz =
                AppScheduler.getInstance().getScheduler().getJobDetail(jobKey).getJobClass();
            if (!jobKey.getName().equals(app.getName())
                && clz.getName().equals(app.getClassName())) {
              LOG.info("deleting old job {}", jobKey.getName());
              AppScheduler.getInstance().getScheduler().deleteJob(jobKey);
            }
          } catch (SchedulerException e) {
            LOG.error("Error deleting job {}", jobKey.getName(), e);
          }
        });
  }
}
