package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.util.EntityUtil.Fields.EMPTY_FIELDS;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.schema.entity.applications.configuration.internal.AppAnalyticsConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.BackfillConfiguration;
import org.openmetadata.schema.entity.applications.configuration.internal.CostAnalysisConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.DataInsightsAppConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.ModuleConfiguration;
import org.openmetadata.schema.entity.applications.configuration.internal.ServiceFilter;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.ApplicationHandler;
import org.openmetadata.service.apps.scheduler.AppTriggerRetry;
import org.openmetadata.service.exception.AppException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline.RunIngestionPipelineImpl;
import org.openmetadata.service.jdbi3.AppRepository;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

@Slf4j
public class RunAppImpl {
  private static final String DATA_INSIGHTS_APPLICATION = "DataInsightsApplication";

  /**
   * Starts the app's run for the service. Returns empty when the workflow should wait for the run,
   * else the node's outcome: success for an app this node does not run, failure for a run that would
   * not start.
   */
  public Optional<Boolean> start(
      PipelineServiceClientInterface pipelineServiceClient,
      String appName,
      boolean waitForCompletion,
      MessageParser.EntityLink entityLink) {
    ServiceEntityInterface service = Entity.getEntity(entityLink, "owners", Include.NON_DELETED);
    return findApp(appName)
        .filter(this::validateAppShouldRun)
        .map(app -> start(pipelineServiceClient, app, service, waitForCompletion))
        .orElse(Optional.of(true));
  }

  /**
   * One status check of the run {@link #start} began at {@code startedAt}: empty while it goes on,
   * else whether it succeeded, a failure once the timeout has passed. An external app's pipeline is
   * deployed back to its own configuration when its run ends. A failed status read fails the check.
   */
  public Optional<Boolean> check(String appName, long startedAt, long timeoutMillis) {
    App app = findApp(appName).orElseThrow();
    boolean internal = app.getAppType().equals(AppType.Internal);
    Optional<Boolean> outcome =
        RunWait.orFailedAfter(
            internal
                ? appRunOutcome(app, startedAt)
                : RunIngestionPipelineImpl.outcome(
                    app.getPipelines().get(0).getId(), startedAt, timeoutMillis),
            startedAt + timeoutMillis);
    if (!internal) {
      outcome.ifPresent(ignored -> deployIngestionPipeline(app));
    }
    return outcome;
  }

  private Optional<Boolean> start(
      PipelineServiceClientInterface pipelineServiceClient,
      App app,
      ServiceEntityInterface service,
      boolean waitForCompletion) {
    Map<String, Object> config = getConfig(app, service);
    LOG.info(
        "[GovernanceWorkflows] '{}' running for '{}'", app.getDisplayName(), service.getName());
    boolean internal = app.getAppType().equals(AppType.Internal);
    boolean started =
        internal ? runApp(app, config) : runApp(pipelineServiceClient, withConfig(app, config));
    if (!internal && !waitForCompletion) {
      deployIngestionPipeline(app);
    }
    return started && waitForCompletion ? Optional.empty() : Optional.of(started);
  }

  private static Optional<App> findApp(String appName) {
    AppRepository appRepository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
    try {
      return Optional.of(
          appRepository.getByName(
              null, appName, new EntityUtil.Fields(Set.of("bot", "pipelines"))));
    } catch (EntityNotFoundException ex) {
      LOG.warn("App: '{}' is not Installed. Skipping", appName);
      return Optional.empty();
    }
  }

  private static App withConfig(App app, Map<String, Object> config) {
    App updatedApp = JsonUtils.deepCopy(app, App.class);
    updatedApp.setAppConfiguration(config);
    return updatedApp;
  }

  private boolean validateAppShouldRun(App app) {
    return DATA_INSIGHTS_APPLICATION.equals(app.getName());
  }

  private Map<String, Object> getConfig(App app, ServiceEntityInterface service) {
    Object config = JsonUtils.deepCopy(app.getAppConfiguration(), Object.class);

    switch (app.getName()) {
      case DATA_INSIGHTS_APPLICATION -> {
        DataInsightsAppConfig updatedAppConfig =
            (JsonUtils.convertValue(config, DataInsightsAppConfig.class));
        ModuleConfiguration updatedModuleConfig =
            updatedAppConfig
                .getModuleConfiguration()
                .withAppAnalytics(new AppAnalyticsConfig().withEnabled(false))
                .withCostAnalysis(new CostAnalysisConfig().withEnabled(false))
                .withDataAssets(
                    new DataAssetsConfig()
                        .withRetention(
                            updatedAppConfig
                                .getModuleConfiguration()
                                .getDataAssets()
                                .getRetention())
                        .withServiceFilter(
                            new ServiceFilter()
                                .withServiceName(service.getName())
                                .withServiceType(Entity.getEntityTypeFromObject(service))));

        config =
            updatedAppConfig
                .withBackfillConfiguration(new BackfillConfiguration().withEnabled(false))
                .withRecreateDataAssetsIndex(false)
                .withModuleConfiguration(updatedModuleConfig);
      }
    }
    return JsonUtils.getMap(config);
  }

  // Internal App Logic
  private boolean runApp(App app, Map<String, Object> config) {
    return AppTriggerRetry.trigger(
        app.getName(),
        () ->
            ApplicationHandler.getInstance()
                .triggerApplicationOnDemand(
                    app,
                    Entity.getCollectionDAO(),
                    Entity.getSearchRepository(),
                    config,
                    WorkflowEventConsumer.GOVERNANCE_BOT));
  }

  /** An app run is over once it has an execution time; no run recorded yet reads as going on. */
  static Optional<Boolean> appRunOutcome(App app, long startedAt) {
    AppRepository repository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
    AppRunRecord appRunRecord = null;
    try {
      appRunRecord = repository.getLatestAppRunsAfterStartTime(app, startedAt);
    } catch (AppException notRecordedYet) {
      LOG.debug("App '{}' has recorded no run yet", app.getName());
    }
    return appRunRecord == null || nullOrEmpty(appRunRecord.getExecutionTime())
        ? Optional.empty()
        : Optional.of(
            appRunRecord.getStatus() == AppRunRecord.Status.SUCCESS
                || appRunRecord.getStatus() == AppRunRecord.Status.COMPLETED);
  }

  private IngestionPipeline deployIngestionPipeline(App app) {
    IngestionPipelineRepository repository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);

    EntityReference pipelineRef = app.getPipelines().get(0);

    OpenMetadataApplicationConfig config = repository.getOpenMetadataApplicationConfig();

    IngestionPipeline ingestionPipeline = repository.get(null, pipelineRef.getId(), EMPTY_FIELDS);
    ingestionPipeline.setOpenMetadataServerConnection(
        new OpenMetadataConnectionBuilder(config).build());

    Map<String, Object> ingestionPipelineConfig =
        JsonUtils.readOrConvertValue(ingestionPipeline.getSourceConfig().getConfig(), Map.class);
    ingestionPipelineConfig.put("appConfig", app.getAppConfiguration());
    ingestionPipeline.getSourceConfig().setConfig(ingestionPipelineConfig);

    PipelineServiceClientResponse status =
        repository.deployIngestionPipeline(
            ingestionPipeline,
            Entity.getEntity(
                ingestionPipeline.getService(), "ingestionRunner", Include.NON_DELETED));
    if (status.getCode() == 200) {
      // Persist only the runner-derived flag; the deploy-time appConfig injected above
      // must not leak into the stored pipeline, so re-read the clean entity first.
      IngestionPipeline stored = repository.get(null, pipelineRef.getId(), EMPTY_FIELDS);
      stored.setEnableStreamableLogs(ingestionPipeline.getEnableStreamableLogs());
      repository.createOrUpdate(null, stored, stored.getUpdatedBy());
    }

    return ingestionPipeline;
  }

  // External App Logic
  private boolean runApp(PipelineServiceClientInterface pipelineServiceClient, App app) {
    IngestionPipeline ingestionPipeline = deployIngestionPipeline(app);
    pipelineServiceClient.runPipeline(
        ingestionPipeline,
        Entity.getEntity(ingestionPipeline.getService(), "ingestionRunner", Include.NON_DELETED));
    return true;
  }
}
