package org.openmetadata.service.apps.bundles.autoPilot;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import jakarta.ws.rs.BadRequestException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.internal.AutoPilotAppConfig;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.AbstractNativeApplication;
import org.openmetadata.service.apps.AppTrigger;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.UnhandledServerException;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.BotRepository;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

@Slf4j
public class AutoPilotApp extends AbstractNativeApplication {
  private static final String WORKFLOW_NAME = "AutoPilotWorkflow";
  protected AutoPilotAppConfig config;

  public AutoPilotApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
    super(collectionDAO, searchRepository);
  }

  @Override
  public void install(String installedBy) {
    createWorkflow(installedBy);
    configure();
  }

  @Override
  public void uninstall() {
    super.uninstall();
    deleteWorkflow();
  }

  @Override
  public void init(App app) {
    super.init(app);
    this.config =
        JsonUtils.convertValue(this.getApp().getAppConfiguration(), AutoPilotAppConfig.class);
  }

  @Override
  public void configure() {
    if (this.config.getActive()) {
      resumeWorkflow();
    } else {
      suspendWorkflow();
    }
  }

  @Override
  public void triggerOnDemand(Map<String, Object> config) {
    prepareTrigger(config).run();
  }

  @Override
  public Set<String> getRuntimeTriggerParameters() {
    return Set.of("entityLink");
  }

  @Override
  public AppTrigger prepareTrigger(Map<String, Object> overrides) {
    AutoPilotAppConfig runtimeConfig =
        JsonUtils.readOrConvertValue(
            getRuntimeConfig(getApp(), overrides), AutoPilotAppConfig.class);
    if (runtimeConfig.getActive() == null) {
      throw new BadRequestException("AutoPilot active must be a boolean");
    }
    if (!runtimeConfig.getActive()) {
      return new AppTrigger(
          List.of(),
          () ->
              LOG.info(
                  "{} is not active. Won't be triggered for {}",
                  WORKFLOW_NAME,
                  runtimeConfig.getEntityLink()));
    }
    EntityLink entityLink = getServiceLink(runtimeConfig);
    ServiceEntityInterface service = Entity.getEntity(entityLink, "", Include.NON_DELETED);
    AuthRequest request =
        new AuthRequest(
            new OperationContext(entityLink.getEntityType(), MetadataOperation.TRIGGER),
            new ResourceContext<>(entityLink.getEntityType(), service.getId(), null));
    return new AppTrigger(List.of(request), () -> triggerWorkflow(entityLink));
  }

  private EntityLink getServiceLink(AutoPilotAppConfig runtimeConfig) {
    if (nullOrEmpty(runtimeConfig.getEntityLink())) {
      throw new BadRequestException("AutoPilot requires a service entity link");
    }
    EntityLink entityLink = EntityLink.parse(runtimeConfig.getEntityLink());
    if (!Entity.getServiceEntityTypes().contains(entityLink.getEntityType())) {
      throw new BadRequestException("AutoPilot requires a service entity link");
    }
    return entityLink;
  }

  private void triggerWorkflow(EntityLink entityLink) {
    Map<String, Object> variables = new HashMap<>();
    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE),
        entityLink.getLinkString());
    WorkflowHandler.getInstance()
        .triggerByKey(getTriggerWorkflowId(WORKFLOW_NAME), UUID.randomUUID().toString(), variables);
  }

  public static Map<String, Object> getRuntimeConfig(App app, Map<String, Object> overrides) {
    Map<String, Object> appConfig = JsonUtils.getMap(app.getAppConfiguration());
    if (overrides != null) {
      appConfig.putAll(overrides);
    }
    return appConfig;
  }

  private String readResource(String resourceFile) {
    try (InputStream in = getClass().getResourceAsStream(resourceFile)) {
      assert in != null;
      return new String(in.readAllBytes());
    } catch (Exception e) {
      throw new UnhandledServerException("Failed to load AutoPilot Workflow.");
    }
  }

  private boolean resourceExists(String resourceFile) {
    return getClass().getResource(resourceFile) != null;
  }

  private String getAppBot() {
    return getApp().getBot().getName();
  }

  private WorkflowDefinition loadWorkflow() {
    BotRepository botRepository = (BotRepository) Entity.getEntityRepository(Entity.BOT);
    Bot appBot = botRepository.findByName(getAppBot(), Include.NON_DELETED);
    EntityReference adminReference = botRepository.getBotUser(appBot);
    if (adminReference == null) {
      throw EntityNotFoundException.byName(getAppBot());
    }

    String resourceFile = "/applications/AutoPilotApplication/collate/AutoPilotWorkflow.json";
    resourceFile =
        resourceExists(resourceFile)
            ? resourceFile
            : resourceFile.replace("collate", "openmetadata");

    return JsonUtils.readOrConvertValue(readResource(resourceFile), WorkflowDefinition.class)
        .withOwners(List.of(adminReference))
        .withUpdatedAt(System.currentTimeMillis())
        .withUpdatedBy(adminReference.getName());
  }

  private void createWorkflow(String createdBy) {
    WorkflowDefinitionRepository repository =
        (WorkflowDefinitionRepository) Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION);
    repository.createOrUpdate(null, loadWorkflow(), createdBy);
  }

  private void deleteWorkflow() {
    WorkflowDefinitionRepository repository =
        (WorkflowDefinitionRepository) Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION);
    repository.deleteByName(getAppBot(), WORKFLOW_NAME, true, true);
  }

  // Through the definition, so its suspended flag and the engine change together and a redeploy
  // keeps the workflow as the app left it.
  private void suspendWorkflow() {
    definitions().suspendWorkflow(workflowDefinition());
  }

  private void resumeWorkflow() {
    definitions().resumeWorkflow(workflowDefinition());
  }

  private static WorkflowDefinitionRepository definitions() {
    return (WorkflowDefinitionRepository) Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION);
  }

  private static WorkflowDefinition workflowDefinition() {
    return definitions()
        .getByName(null, WORKFLOW_NAME, definitions().getFields("*"), Include.NON_DELETED, true);
  }
}
