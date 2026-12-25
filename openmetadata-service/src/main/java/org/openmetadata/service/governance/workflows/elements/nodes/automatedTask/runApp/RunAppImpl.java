package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.util.EntityUtil.Fields.EMPTY_FIELDS;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension.ExtensionType;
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
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.ApplicationHandler;
import org.openmetadata.service.apps.scheduler.AppAlreadyRunningException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline.RunIngestionPipelineImpl;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.NodeRun;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunPort.Start;
import org.openmetadata.service.jdbi3.AppRepository;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

/**
 * Starts an app's run for one service and reads how it went. Each call is one request: waiting is
 * the node's, see {@code RunAppDelegate}.
 */
@Slf4j
public class RunAppImpl {
  private static final String DATA_INSIGHTS_APPLICATION = "DataInsightsApplication";

  private final AppRepository apps;
  private final BiConsumer<App, Map<String, Object>> trigger;
  private final RunIngestionPipelineImpl pipelines;

  public RunAppImpl(PipelineServiceClientInterface pipelineServiceClient) {
    this(
        (AppRepository) Entity.getEntityRepository(Entity.APPLICATION),
        (app, config) ->
            ApplicationHandler.getInstance()
                .triggerApplicationOnDemand(
                    app,
                    Entity.getCollectionDAO(),
                    Entity.getSearchRepository(),
                    config,
                    WorkflowEventConsumer.GOVERNANCE_BOT),
        new RunIngestionPipelineImpl(pipelineServiceClient));
  }

  RunAppImpl(
      AppRepository apps,
      BiConsumer<App, Map<String, Object>> trigger,
      RunIngestionPipelineImpl pipelines) {
    this.apps = apps;
    this.trigger = trigger;
    this.pipelines = pipelines;
  }

  /** The installed app named {@code appName}, if it is one this node runs. */
  public Optional<App> findRunnableApp(String appName) {
    Optional<App> app = Optional.empty();
    try {
      app =
          Optional.of(
                  apps.getByName(null, appName, new EntityUtil.Fields(Set.of("bot", "pipelines"))))
              .filter(found -> DATA_INSIGHTS_APPLICATION.equals(found.getName()));
    } catch (EntityNotFoundException ex) {
      LOG.warn("App: '{}' is not Installed. Skipping", appName);
    }
    return app;
  }

  public static boolean isInternal(App app) {
    return app.getAppType().equals(AppType.Internal);
  }

  /**
   * Starts the app's run for {@code service}, recorded in {@code run}. An app still running for
   * someone else is not started yet, so a later pass asks again.
   */
  public Start start(App app, ServiceEntityInterface service, NodeRun run) {
    Map<String, Object> config = getConfig(app, service);
    LOG.info(
        "[GovernanceWorkflows] '{}' running for '{}'", app.getDisplayName(), service.getName());
    return isInternal(app) ? startInternal(app, config) : startExternal(app, config, run);
  }

  /**
   * How the run this node started went: empty while it goes on. An internal app runs once at a
   * time, so its run is the first one recorded since the node started it, never a later run another
   * node started after it ended. A run is over once it has an execution time.
   */
  public Optional<Boolean> outcome(App app, NodeRun nodeRun, long startedAt, long timeoutMillis) {
    return isInternal(app)
        ? apps
            .listAppExtensionInWindowByName(
                app, startedAt, Long.MAX_VALUE, 1, 0, AppRunRecord.class, ExtensionType.STATUS)
            .stream()
            .findFirst()
            .filter(run -> !nullOrEmpty(run.getExecutionTime()))
            .map(
                run ->
                    run.getStatus() == AppRunRecord.Status.SUCCESS
                        || run.getStatus() == AppRunRecord.Status.COMPLETED)
        : pipelines.outcome(nodeRun.ingestionRun().orElseThrow(), startedAt, timeoutMillis);
  }

  /** Deploys an external app's pipeline back to the app's own configuration. */
  public void restorePipeline(App app) {
    pipelines.deploy(pipelineWith(app, app.getAppConfiguration()));
  }

  private Start startInternal(App app, Map<String, Object> config) {
    Start start = Start.STARTED;
    try {
      trigger.accept(app, config);
    } catch (AppAlreadyRunningException stillRunning) {
      LOG.info("[GovernanceWorkflows] '{}' is already running, trying again later", app.getName());
      start = Start.NOT_YET;
    }
    return start;
  }

  private Start startExternal(App app, Map<String, Object> config, NodeRun run) {
    run.ingestionRun(pipelines.deployAndRun(pipelineWith(app, config), run.idempotencyKey()));
    return Start.STARTED;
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

  private static IngestionPipeline pipelineWith(App app, Object appConfig) {
    IngestionPipelineRepository repository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);

    EntityReference pipelineRef = app.getPipelines().getFirst();

    IngestionPipeline ingestionPipeline = repository.get(null, pipelineRef.getId(), EMPTY_FIELDS);
    ingestionPipeline.setOpenMetadataServerConnection(
        new OpenMetadataConnectionBuilder(repository.getOpenMetadataApplicationConfig()).build());

    Map<String, Object> ingestionPipelineConfig =
        JsonUtils.readOrConvertValue(ingestionPipeline.getSourceConfig().getConfig(), Map.class);
    ingestionPipelineConfig.put("appConfig", appConfig);
    ingestionPipeline.getSourceConfig().setConfig(ingestionPipelineConfig);
    return ingestionPipeline;
  }
}
