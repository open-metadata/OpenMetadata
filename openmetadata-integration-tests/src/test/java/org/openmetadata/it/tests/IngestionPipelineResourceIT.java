package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.BatchV1Api;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1Job;
import io.kubernetes.client.openapi.models.V1Secret;
import io.kubernetes.client.util.Config;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.joda.time.DateTime;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.services.ingestionPipelines.Progress;
import org.openmetadata.schema.entity.services.ingestionPipelines.ProgressProperty;
import org.openmetadata.schema.entity.services.ingestionPipelines.StepSummary;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.ApplicationPipeline;
import org.openmetadata.schema.metadataIngestion.DashboardServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceAutoClassificationPipeline;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceQueryUsagePipeline;
import org.openmetadata.schema.metadataIngestion.DbtPipeline;
import org.openmetadata.schema.metadataIngestion.FilterPattern;
import org.openmetadata.schema.metadataIngestion.LogLevels;
import org.openmetadata.schema.metadataIngestion.MessagingServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.OpenMetadataWorkflowConfig;
import org.openmetadata.schema.metadataIngestion.ServiceConnections;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.StorageServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.TestSuitePipeline;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtCloudConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtHttpConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtS3Config;
import org.openmetadata.schema.metadataIngestion.storage.StorageMetadataBucketDetails;
import org.openmetadata.schema.metadataIngestion.storage.StorageMetadataS3Config;
import org.openmetadata.schema.security.credentials.AWSCredentials;
import org.openmetadata.schema.security.ssl.ValidateSSLClientConfig;
import org.openmetadata.schema.security.ssl.VerifySSL;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.ClassificationLanguage;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.clients.pipeline.config.YAMLUtils;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v210.IngestionPipelineMigrationUtil;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineResource;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.util.EntityUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Integration tests for IngestionPipeline entity operations.
 *
 * <p>This test class requires K8s (K3s) pipeline scheduler for delete/deploy operations. Enable
 * K8s tests by setting ENABLE_K8S_TESTS=true environment variable or system property.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds ingestion pipeline-specific tests
 * for source configs and pipeline types.
 *
 * <p>Migrated from:
 * org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineResourceTest
 *
 * <p>Run with: mvn test -Dtest=IngestionPipelineResourceIT -DENABLE_K8S_TESTS=true
 */
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class IngestionPipelineResourceIT
    extends BaseEntityIT<IngestionPipeline, CreateIngestionPipeline> {

  private static final Logger LOG = LoggerFactory.getLogger(IngestionPipelineResourceIT.class);
  private static final TestNamespace CLASS_NAMESPACE =
      new TestNamespace("IngestionPipelineResourceIT");
  private static final Date START_DATE = new DateTime("2022-06-10T15:06:47+00:00").toDate();
  private static final String INGESTION_PIPELINES_PATH = "/v1/services/ingestionPipelines";
  private static final String K8S_PIPELINE_NAMESPACE = "openmetadata-pipelines";
  private static final String PUT_BACK_DESCRIPTION = "Edited through a PUT of the masked body";
  private static volatile DatabaseService sharedService;

  // IngestionPipeline only supports owners,followers fields - no tags, no domain
  {
    supportsEntityStatus = false;
    supportsTags = false;
    supportsDomains = false;
    supportsDataProducts = false;
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected String getResourcePath() {
    return IngestionPipelineResource.COLLECTION_PATH;
  }

  @BeforeAll
  void setupK8s() {
    // IngestionPipelineResourceIT requires K8s for delete/deploy operations
    TestSuiteBootstrap.setupK8s();
    sharedService = DatabaseServiceTestFactory.createPostgres(CLASS_NAMESPACE);
  }

  @AfterAll
  void deleteSharedService() {
    sharedService = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private DatabaseService resolveService(final TestNamespace ns) {
    final DatabaseService service = sharedService;
    return service != null && ns.belongsTo(IngestionPipelineResourceIT.class)
        ? service
        : DatabaseServiceTestFactory.createPostgres(ns);
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreateIngestionPipeline createMinimalRequest(final TestNamespace ns) {
    final DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true).withIncludeViews(true);

    final SourceConfig sourceConfig = new SourceConfig().withConfig(metadataPipeline);

    return new CreateIngestionPipeline()
        .withName(ns.prefix("ingestion"))
        .withDescription("Test ingestion pipeline created by integration test")
        .withPipelineType(PipelineType.METADATA)
        .withService(resolveService(ns).getEntityReference())
        .withSourceConfig(sourceConfig)
        .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
  }

  @Override
  protected CreateIngestionPipeline createRequest(final String name, final TestNamespace ns) {
    final DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true).withIncludeViews(true);

    final SourceConfig sourceConfig = new SourceConfig().withConfig(metadataPipeline);

    return new CreateIngestionPipeline()
        .withName(name)
        .withDescription("Test ingestion pipeline")
        .withPipelineType(PipelineType.METADATA)
        .withService(resolveService(ns).getEntityReference())
        .withSourceConfig(sourceConfig)
        .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
  }

  @Override
  protected IngestionPipeline createEntity(CreateIngestionPipeline createRequest) {
    return SdkClients.adminClient().ingestionPipelines().create(createRequest);
  }

  @Test
  void createRejectsUnknownPipelineTimezoneAndStoresIanaZone(TestNamespace ns) throws Exception {
    CreateIngestionPipeline request =
        createMinimalRequest(ns).withName(ns.prefix("pipelineTimezone"));
    request.getAirflowConfig().withPipelineTimezone("Mars/Olympus");

    HttpResponse<String> response =
        sendRawRequest(
            "POST", IngestionPipelineResource.COLLECTION_PATH, request, "application/json");

    assertEquals(400, response.statusCode());
    assertTrue(response.body().contains("Invalid timezone"));

    request.getAirflowConfig().withPipelineTimezone("Europe/Tallinn");
    IngestionPipeline pipeline = createEntity(request);
    assertEquals("Europe/Tallinn", pipeline.getAirflowConfig().getPipelineTimezone());
  }

  @Test
  void createRejectsSourceConfigWithoutTypeAndDoesNotPersist(TestNamespace ns) throws Exception {
    CreateIngestionPipeline request =
        createMinimalRequest(ns).withName(ns.prefix("missingTypeCreate"));

    HttpResponse<String> response =
        sendRawRequest(
            "POST",
            IngestionPipelineResource.COLLECTION_PATH,
            requestWithoutSourceConfigType(request),
            "application/json");

    assertEquals(400, response.statusCode());
    assertTrue(response.body().contains("sourceConfig.config.type is required"));
    OpenMetadataException notFound =
        assertThrows(
            OpenMetadataException.class,
            () ->
                getEntityByName(
                    request.getService().getFullyQualifiedName() + "." + request.getName()));
    assertEquals(404, notFound.getStatusCode());
  }

  @Test
  void updateRejectsSourceConfigWithoutTypeAndPreservesStoredConfig(TestNamespace ns)
      throws Exception {
    CreateIngestionPipeline request =
        createMinimalRequest(ns).withName(ns.prefix("missingTypeUpdate"));
    IngestionPipeline pipeline = createEntity(request);

    HttpResponse<String> response =
        sendRawRequest(
            "PUT",
            IngestionPipelineResource.COLLECTION_PATH,
            requestWithoutSourceConfigType(request),
            "application/json");

    assertEquals(400, response.statusCode());
    assertTrue(response.body().contains("sourceConfig.config.type is required"));
    assertStoredSourceConfigType(pipeline.getId(), "DatabaseMetadata");
  }

  @Test
  void patchRejectsRemovingSourceConfigTypeAndPreservesStoredConfig(TestNamespace ns)
      throws Exception {
    IngestionPipeline pipeline =
        createEntity(createMinimalRequest(ns).withName(ns.prefix("missingTypePatch")));
    List<Map<String, String>> patch =
        List.of(Map.of("op", "remove", "path", "/sourceConfig/config/type"));

    HttpResponse<String> response =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + pipeline.getId(),
            patch,
            "application/json-patch+json");

    assertEquals(400, response.statusCode());
    assertTrue(response.body().contains("sourceConfig.config.type is required"));
    assertStoredSourceConfigType(pipeline.getId(), "DatabaseMetadata");
  }

  @Test
  void createRejectsInvalidAutoClassificationSpacyModelAndDoesNotPersist(TestNamespace ns)
      throws Exception {
    CreateIngestionPipeline request =
        createAutoClassificationRequest(ns, ns.prefix("invalidSpacyCreate"), "../etc/passwd");

    HttpResponse<String> response =
        sendRawRequest(
            "POST", IngestionPipelineResource.COLLECTION_PATH, request, "application/json");

    assertEquals(400, response.statusCode());
    assertTrue(response.body().contains("sourceConfig.config.spacyModel"));
    OpenMetadataException notFound =
        assertThrows(
            OpenMetadataException.class,
            () ->
                getEntityByName(
                    request.getService().getFullyQualifiedName() + "." + request.getName()));
    assertEquals(404, notFound.getStatusCode());
  }

  @Test
  void autoClassificationRejectsSpacyModelForAnyLanguageAndAllowsClearingOnPatch(TestNamespace ns)
      throws Exception {
    CreateIngestionPipeline anyWithModel =
        createAutoClassificationRequest(
            ns, ns.prefix("anySpacyCreate"), ClassificationLanguage.ANY, "en_core_web_trf");

    HttpResponse<String> anyCreateResponse =
        sendRawRequest(
            "POST", IngestionPipelineResource.COLLECTION_PATH, anyWithModel, "application/json");

    assertEquals(400, anyCreateResponse.statusCode());
    assertTrue(anyCreateResponse.body().contains("sourceConfig.config.spacyModel"));
    assertTrue(anyCreateResponse.body().contains("classificationLanguage"));
    OpenMetadataException notFound =
        assertThrows(
            OpenMetadataException.class,
            () ->
                getEntityByName(
                    anyWithModel.getService().getFullyQualifiedName()
                        + "."
                        + anyWithModel.getName()));
    assertEquals(404, notFound.getStatusCode());

    CreateIngestionPipeline anyWithoutModel =
        createAutoClassificationRequest(
            ns, ns.prefix("anyWithoutSpacy"), ClassificationLanguage.ANY, null);
    IngestionPipeline anyCreated = createEntity(anyWithoutModel);
    assertEquals(
        "any", storedSourceConfigNode(anyCreated.getId()).get("classificationLanguage").asText());
    assertFalse(storedSourceConfigNode(anyCreated.getId()).has("spacyModel"));

    List<Map<String, Object>> addOnAnyPatch =
        List.of(
            Map.of(
                "op",
                "add",
                "path",
                "/sourceConfig/config/spacyModel",
                "value",
                "en_core_web_trf"));
    HttpResponse<String> addOnAnyResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + anyCreated.getId(),
            addOnAnyPatch,
            "application/json-patch+json");

    assertEquals(400, addOnAnyResponse.statusCode());
    assertTrue(addOnAnyResponse.body().contains("classificationLanguage"));
    assertFalse(storedSourceConfigNode(anyCreated.getId()).has("spacyModel"));

    CreateIngestionPipeline frRequest =
        createAutoClassificationRequest(
            ns, ns.prefix("frToAnySpacy"), ClassificationLanguage.FR, "en_core_web_trf");
    IngestionPipeline frCreated = createEntity(frRequest);
    CreateIngestionPipeline invalidPutRequest =
        createAutoClassificationRequest(
            frRequest.getService(),
            frRequest.getName(),
            ClassificationLanguage.ANY,
            "en_core_web_trf");

    HttpResponse<String> invalidPutResponse =
        sendRawRequest(
            "PUT",
            IngestionPipelineResource.COLLECTION_PATH,
            invalidPutRequest,
            "application/json");

    assertEquals(400, invalidPutResponse.statusCode());
    assertTrue(invalidPutResponse.body().contains("classificationLanguage"));
    assertEquals(
        "fr", storedSourceConfigNode(frCreated.getId()).get("classificationLanguage").asText());
    assertEquals(
        "en_core_web_trf", storedSourceConfigNode(frCreated.getId()).get("spacyModel").asText());

    List<Map<String, Object>> switchToAnyWithoutClear =
        List.of(
            Map.of(
                "op",
                "replace",
                "path",
                "/sourceConfig/config/classificationLanguage",
                "value",
                "any"));
    HttpResponse<String> patchWithoutClearResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + frCreated.getId(),
            switchToAnyWithoutClear,
            "application/json-patch+json");

    assertEquals(400, patchWithoutClearResponse.statusCode());
    assertTrue(patchWithoutClearResponse.body().contains("classificationLanguage"));
    assertEquals(
        "fr", storedSourceConfigNode(frCreated.getId()).get("classificationLanguage").asText());
    assertEquals(
        "en_core_web_trf", storedSourceConfigNode(frCreated.getId()).get("spacyModel").asText());

    List<Map<String, Object>> switchToAnyAndRemove =
        List.of(
            Map.of(
                "op",
                "replace",
                "path",
                "/sourceConfig/config/classificationLanguage",
                "value",
                "any"),
            Map.of("op", "remove", "path", "/sourceConfig/config/spacyModel"));
    HttpResponse<String> patchAndClearResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + frCreated.getId(),
            switchToAnyAndRemove,
            "application/json-patch+json");

    assertEquals(200, patchAndClearResponse.statusCode());
    JsonNode patchedConfig = sourceConfigNodeFromBody(patchAndClearResponse.body());
    assertEquals("any", patchedConfig.get("classificationLanguage").asText());
    assertFalse(patchedConfig.has("spacyModel"));
    assertEquals(
        "any", storedSourceConfigNode(frCreated.getId()).get("classificationLanguage").asText());
    assertFalse(storedSourceConfigNode(frCreated.getId()).has("spacyModel"));
  }

  @Test
  void updateAndPatchRejectInvalidAutoClassificationSpacyModelAndPreserveStoredConfig(
      TestNamespace ns) throws Exception {
    CreateIngestionPipeline request =
        createAutoClassificationRequest(ns, ns.prefix("invalidSpacyUpdate"), "en_core_web_trf");
    IngestionPipeline pipeline = createEntity(request);

    HttpResponse<String> putResponse =
        sendRawRequest(
            "PUT",
            IngestionPipelineResource.COLLECTION_PATH,
            requestWithSourceConfigSpacyModel(request, "blank:en"),
            "application/json");

    assertEquals(400, putResponse.statusCode());
    assertTrue(putResponse.body().contains("sourceConfig.config.spacyModel"));
    assertEquals(
        "en_core_web_trf", storedSourceConfigNode(pipeline.getId()).get("spacyModel").asText());

    List<Map<String, Object>> invalidPatch =
        List.of(
            Map.of(
                "op",
                "replace",
                "path",
                "/sourceConfig/config/spacyModel",
                "value",
                "en core trf"));
    HttpResponse<String> patchResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + pipeline.getId(),
            invalidPatch,
            "application/json-patch+json");

    assertEquals(400, patchResponse.statusCode());
    assertTrue(patchResponse.body().contains("sourceConfig.config.spacyModel"));
    assertEquals(
        "en_core_web_trf", storedSourceConfigNode(pipeline.getId()).get("spacyModel").asText());

    List<Map<String, Object>> emptyPatch =
        List.of(Map.of("op", "replace", "path", "/sourceConfig/config/spacyModel", "value", ""));
    HttpResponse<String> emptyPatchResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + pipeline.getId(),
            emptyPatch,
            "application/json-patch+json");

    assertEquals(400, emptyPatchResponse.statusCode());
    assertTrue(emptyPatchResponse.body().contains("sourceConfig.config.spacyModel"));
    assertEquals(
        "en_core_web_trf", storedSourceConfigNode(pipeline.getId()).get("spacyModel").asText());
  }

  @Test
  void autoClassificationSpacyModelSetClearAndReadbackNormalizesNullToOmission(TestNamespace ns)
      throws Exception {
    CreateIngestionPipeline request =
        createAutoClassificationRequest(ns, ns.prefix("validSpacyLifecycle"), "en_core_web_trf");
    IngestionPipeline created = createEntity(request);

    assertEquals(
        "en_core_web_trf", storedSourceConfigNode(created.getId()).get("spacyModel").asText());

    List<Map<String, Object>> replacePatch =
        List.of(
            Map.of(
                "op",
                "replace",
                "path",
                "/sourceConfig/config/spacyModel",
                "value",
                "fr_core_news_lg"));
    HttpResponse<String> replaceResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + created.getId(),
            replacePatch,
            "application/json-patch+json");

    assertEquals(200, replaceResponse.statusCode());
    assertEquals(
        "fr_core_news_lg",
        sourceConfigNodeFromBody(replaceResponse.body()).get("spacyModel").asText());
    assertEquals(
        "fr_core_news_lg", storedSourceConfigNode(created.getId()).get("spacyModel").asText());

    Map<String, Object> nullOp = new LinkedHashMap<>();
    nullOp.put("op", "replace");
    nullOp.put("path", "/sourceConfig/config/spacyModel");
    nullOp.put("value", null);
    HttpResponse<String> nullPatchResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + created.getId(),
            List.of(nullOp),
            "application/json-patch+json");

    assertEquals(200, nullPatchResponse.statusCode());
    assertFalse(sourceConfigNodeFromBody(nullPatchResponse.body()).has("spacyModel"));
    assertFalse(storedSourceConfigNode(created.getId()).has("spacyModel"));

    List<Map<String, Object>> addPatch =
        List.of(
            Map.of(
                "op",
                "add",
                "path",
                "/sourceConfig/config/spacyModel",
                "value",
                "en_core_web_trf"));
    HttpResponse<String> addResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + created.getId(),
            addPatch,
            "application/json-patch+json");

    assertEquals(200, addResponse.statusCode());
    assertEquals(
        "en_core_web_trf", storedSourceConfigNode(created.getId()).get("spacyModel").asText());

    List<Map<String, Object>> removePatch =
        List.of(Map.of("op", "remove", "path", "/sourceConfig/config/spacyModel"));
    HttpResponse<String> removeResponse =
        sendRawRequest(
            "PATCH",
            IngestionPipelineResource.COLLECTION_PATH + created.getId(),
            removePatch,
            "application/json-patch+json");

    assertEquals(200, removeResponse.statusCode());
    assertFalse(sourceConfigNodeFromBody(removeResponse.body()).has("spacyModel"));
    assertFalse(storedSourceConfigNode(created.getId()).has("spacyModel"));

    CreateIngestionPipeline nullCreateRequest =
        createAutoClassificationRequest(ns, ns.prefix("nullSpacyCreate"), null);
    HttpResponse<String> nullCreateResponse =
        sendRawRequest(
            "POST",
            IngestionPipelineResource.COLLECTION_PATH,
            requestWithSourceConfigSpacyModel(nullCreateRequest, null),
            "application/json");

    assertEquals(201, nullCreateResponse.statusCode());
    JsonNode createdBody = JsonUtils.readTree(nullCreateResponse.body());
    assertFalse(createdBody.path("sourceConfig").path("config").has("spacyModel"));
    UUID nullCreatedId = UUID.fromString(createdBody.get("id").asText());
    assertFalse(storedSourceConfigNode(nullCreatedId).has("spacyModel"));
  }

  @ParameterizedTest(name = "PATCH by name: {0}")
  @ValueSource(booleans = {false, true})
  void patchRedeployKeepsOriginalService(boolean byName, TestNamespace ns) throws Exception {
    final ServiceBindingScenario scenario = serviceBindingScenario(ns);
    final IngestionPipeline pipeline = scenario.pipeline();
    deployPipeline(scenario.client(), pipeline);
    assertEquals(
        pipeline.getService().getName(), deployedWorkflow(pipeline).getSource().getServiceName());

    final IngestionPipeline updated = patchServiceAndRedeploy(scenario, byName);

    final OpenMetadataWorkflowConfig deployed = deployedWorkflow(pipeline);
    assertEquals(LogLevels.DEBUG, deployed.getWorkflowConfig().getLoggerLevel());
    assertEquals(pipeline.getService().getName(), deployed.getSource().getServiceName());
    assertEquals(pipeline.getService().getId(), updated.getService().getId());
    assertEquals(
        pipeline.getService().getId(), getEntity(pipeline.getId().toString()).getService().getId());
  }

  private IngestionPipeline patchServiceAndRedeploy(
      ServiceBindingScenario scenario, boolean byName) {
    final IngestionPipeline pipeline = scenario.pipeline();
    final String target =
        byName ? "name/" + pipeline.getFullyQualifiedName() : pipeline.getId().toString();
    return scenario
        .client()
        .getHttpClient()
        .execute(
            HttpMethod.PATCH,
            IngestionPipelineResource.COLLECTION_PATH + target,
            serviceRebindingPatch(scenario.foreignService()),
            IngestionPipeline.class);
  }

  private ArrayNode serviceRebindingPatch(EntityReference foreignService) {
    final ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/service")
        .set("value", JsonUtils.getObjectMapper().valueToTree(foreignService));
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/loggerLevel")
        .put("value", LogLevels.DEBUG.value());
    return patch;
  }

  private ServiceBindingScenario serviceBindingScenario(TestNamespace ns) {
    final User owner = UserTestFactory.createUser(ns, "pipelineOwner");
    final OpenMetadataClient client =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});
    final DatabaseService originalService = ownedDatabaseService(ns, owner);
    final DatabaseService foreignService =
        ownedDatabaseService(ns, UserTestFactory.createUser(ns, "foreignOwner"));
    final CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.uniqueShortId())
            .withPipelineType(PipelineType.METADATA)
            .withService(originalService.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(new DatabaseServiceMetadataPipeline()))
            .withAirflowConfig(
                new AirflowConfig().withStartDate(START_DATE).withScheduleInterval("0 0 1 1 *"));
    final IngestionPipeline pipeline = client.ingestionPipelines().create(request);
    request.withName(ns.uniqueShortId()).withService(foreignService.getEntityReference());
    assertThrows(ForbiddenException.class, () -> client.ingestionPipelines().create(request));
    return new ServiceBindingScenario(client, pipeline, foreignService.getEntityReference());
  }

  private DatabaseService ownedDatabaseService(TestNamespace ns, User owner) {
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    service.setOwners(List.of(owner.getEntityReference()));
    return SdkClients.adminClient().databaseServices().update(service.getId().toString(), service);
  }

  private void deployPipeline(OpenMetadataClient client, IngestionPipeline pipeline) {
    final PipelineServiceClientResponse response =
        client
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                IngestionPipelineResource.COLLECTION_PATH + "deploy/" + pipeline.getId(),
                null,
                PipelineServiceClientResponse.class);
    assertEquals(200, response.getCode());
  }

  private OpenMetadataWorkflowConfig deployedWorkflow(IngestionPipeline pipeline) throws Exception {
    final V1Secret secret =
        new CoreV1Api(k8sApiClient())
            .readNamespacedSecret("om-secret-" + pipeline.getName(), K8S_PIPELINE_NAMESPACE)
            .execute();
    return YAMLUtils.readValue(
        new String(secret.getData().get("config"), StandardCharsets.UTF_8),
        OpenMetadataWorkflowConfig.class);
  }

  private static ApiClient k8sApiClient() throws IOException {
    final ApiClient apiClient =
        Config.fromConfig(new StringReader(TestSuiteBootstrap.getKubeConfigYaml()));
    apiClient.setReadTimeout(30000);
    return apiClient;
  }

  /**
   * A run's config reaches its pod from a Secret named after the run's Job and owned by it, so
   * the Job spec holds no config and the cluster deletes the Secret with the Job.
   * ADR:2026-12-02-kubernetes-pipeline-pods-read-their-config-from-a-secret
   */
  @Test
  void triggeredRunReadsItsConfigFromASecretTheJobOwns(TestNamespace ns) throws Exception {
    final IngestionPipeline pipeline =
        createEntity(createMinimalRequest(ns).withName(ns.uniqueShortId()));
    deployPipeline(SdkClients.adminClient(), pipeline);
    final PipelineServiceClientResponse triggered =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                IngestionPipelineResource.COLLECTION_PATH + "trigger/" + pipeline.getId(),
                null,
                PipelineServiceClientResponse.class);
    assertEquals(200, triggered.getCode());

    final ApiClient apiClient = k8sApiClient();
    final BatchV1Api batchApi = new BatchV1Api(apiClient);
    final CoreV1Api coreApi = new CoreV1Api(apiClient);
    final V1Job job =
        batchApi
            .listNamespacedJob(K8S_PIPELINE_NAMESPACE)
            .labelSelector("app.kubernetes.io/pipeline=" + pipeline.getName())
            .execute()
            .getItems()
            .getFirst();
    final String jobName = job.getMetadata().getName();
    assertEquals(
        Boolean.FALSE,
        job.getSpec().getSuspend(),
        "created suspended, resumed once its Secret exists");
    final V1EnvVar config =
        job.getSpec().getTemplate().getSpec().getContainers().getFirst().getEnv().stream()
            .filter(envVar -> "config".equals(envVar.getName()))
            .findFirst()
            .orElseThrow();
    assertNull(config.getValue());
    assertEquals(jobName, config.getValueFrom().getSecretKeyRef().getName());

    final V1Secret secret = coreApi.readNamespacedSecret(jobName, K8S_PIPELINE_NAMESPACE).execute();
    assertTrue(
        new String(secret.getData().get("config"), StandardCharsets.UTF_8)
            .contains("securityConfig"));
    assertEquals(
        job.getMetadata().getUid(), secret.getMetadata().getOwnerReferences().getFirst().getUid());

    batchApi
        .deleteNamespacedJob(jobName, K8S_PIPELINE_NAMESPACE)
        .propagationPolicy("Background")
        .execute();
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> isSecretGone(coreApi, jobName));
  }

  private static boolean isSecretGone(CoreV1Api coreApi, String name) {
    boolean gone = false;
    try {
      coreApi.readNamespacedSecret(name, K8S_PIPELINE_NAMESPACE).execute();
    } catch (ApiException e) {
      gone = e.getCode() == 404;
    }
    return gone;
  }

  private record ServiceBindingScenario(
      OpenMetadataClient client, IngestionPipeline pipeline, EntityReference foreignService) {}

  @Test
  void migrationRepairsLegacySourceConfigTypeBeforeDeployment(TestNamespace ns) {
    IngestionPipeline pipeline =
        createEntity(createMinimalRequest(ns).withName(ns.prefix("legacyMissingType")));
    Map<String, Object> legacyConfig =
        new LinkedHashMap<>(JsonUtils.getMap(pipeline.getSourceConfig().getConfig()));
    legacyConfig.remove("type");
    pipeline.getSourceConfig().setConfig(legacyConfig);
    Entity.getCollectionDAO().ingestionPipelineDAO().update(pipeline);
    EntityRepository.invalidateCacheForEntity(
        Entity.INGESTION_PIPELINE, pipeline.getId(), pipeline.getFullyQualifiedName());

    assertNull(
        JsonUtils.getMap(getEntity(pipeline.getId().toString()).getSourceConfig().getConfig())
            .get("type"));

    IngestionPipelineMigrationUtil.MigrationResult migrationResult =
        IngestionPipelineMigrationUtil.backfillSourceConfigTypes(Entity.getCollectionDAO());
    EntityRepository.invalidateCacheForEntity(
        Entity.INGESTION_PIPELINE, pipeline.getId(), pipeline.getFullyQualifiedName());

    assertTrue(migrationResult.repaired() >= 1);
    assertStoredSourceConfigType(pipeline.getId(), "DatabaseMetadata");

    PipelineServiceClientResponse response =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                IngestionPipelineResource.COLLECTION_PATH + "deploy/" + pipeline.getId(),
                null,
                PipelineServiceClientResponse.class);

    assertEquals(200, response.getCode());
    assertStoredSourceConfigType(pipeline.getId(), "DatabaseMetadata");
  }

  @Override
  protected IngestionPipeline getEntity(String id) {
    return SdkClients.adminClient().ingestionPipelines().get(id);
  }

  @Override
  protected IngestionPipeline getEntityByName(String fqn) {
    return SdkClients.adminClient().ingestionPipelines().getByName(fqn);
  }

  @Override
  protected IngestionPipeline patchEntity(String id, IngestionPipeline entity) {
    return SdkClients.adminClient().ingestionPipelines().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().ingestionPipelines().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().ingestionPipelines().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().ingestionPipelines().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "ingestionPipeline";
  }

  @Override
  protected void validateCreatedEntity(
      IngestionPipeline entity, CreateIngestionPipeline createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getService(), "IngestionPipeline must have a service");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain ingestion pipeline name");
  }

  @Override
  protected ListResponse<IngestionPipeline> listEntities(ListParams params) {
    return SdkClients.adminClient().ingestionPipelines().list(params);
  }

  @Override
  protected IngestionPipeline getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().ingestionPipelines().get(id, fields);
  }

  @Override
  protected IngestionPipeline getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().ingestionPipelines().getByName(fqn, fields);
  }

  @Override
  protected IngestionPipeline getEntityIncludeDeleted(String id) {
    // IngestionPipeline only supports owners,followers fields
    return SdkClients.adminClient().ingestionPipelines().get(id, "owners,followers", "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().ingestionPipelines().getVersionList(id);
  }

  @Test
  void delete_forceWithoutHardDelete_nonAdminReturnsForbidden(TestNamespace ns) {
    IngestionPipeline pipeline = createEntity(createMinimalRequest(ns));
    Map<String, String> params = Map.of("hardDelete", "false", "force", "true");

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.testUserClient()
                    .ingestionPipelines()
                    .delete(pipeline.getId().toString(), params));

    assertEquals(403, exception.getStatusCode());
    assertNotNull(getEntity(pipeline.getId().toString()));
  }

  @Override
  protected IngestionPipeline getVersion(UUID id, Double version) {
    return SdkClients.adminClient().ingestionPipelines().getVersion(id.toString(), version);
  }

  // ===================================================================
  // INGESTION PIPELINE-SPECIFIC TESTS
  // ===================================================================

  @Test
  void post_ingestionPipelineWithMetadataType_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true).withIncludeViews(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("ing_metadata"))
            .withDescription("Metadata ingestion pipeline")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertEquals(PipelineType.METADATA, pipeline.getPipelineType());
  }

  @Test
  void post_ingestionPipelineWithFilterPatterns_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline()
            .withMarkDeletedTables(true)
            .withIncludeViews(true)
            .withSchemaFilterPattern(
                new FilterPattern().withExcludes(List.of("information_schema.*", "test.*")))
            .withTableFilterPattern(
                new FilterPattern().withIncludes(List.of("sales.*", "users.*")));

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("ing_filters"))
            .withDescription("Ingestion with filter patterns")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertNotNull(pipeline.getSourceConfig());
  }

  @Test
  void put_ingestionPipelineDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("ing_update_desc"))
            .withDescription("Initial description")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertEquals("Initial description", pipeline.getDescription());

    // Update description
    pipeline.setDescription("Updated description");
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_ingestionPipelineNameUniquenessWithinService(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    String pipelineName = ns.prefix("unique_ing");
    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request1 =
        new CreateIngestionPipeline()
            .withName(pipelineName)
            .withDescription("First pipeline")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline1 = createEntity(request1);
    assertNotNull(pipeline1);

    // Attempt to create duplicate within same service
    CreateIngestionPipeline request2 =
        new CreateIngestionPipeline()
            .withName(pipelineName)
            .withDescription("Duplicate pipeline")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating duplicate ingestion pipeline in same service should fail");
  }

  @Test
  void test_listPipelinesFilteredByServiceType(TestNamespace ns) {
    DatabaseService dbService = DatabaseServiceTestFactory.createPostgres(ns);
    MessagingService messagingService = MessagingServiceTestFactory.createKafka(ns);

    DatabaseServiceMetadataPipeline dbMetadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);
    MessagingServiceMetadataPipeline messagingMetadataPipeline =
        new MessagingServiceMetadataPipeline()
            .withTopicFilterPattern(new FilterPattern().withExcludes(List.of("orders.*")));

    CreateIngestionPipeline dbRequest =
        new CreateIngestionPipeline()
            .withName(ns.prefix("db_pipeline"))
            .withPipelineType(PipelineType.METADATA)
            .withService(dbService.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(dbMetadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    CreateIngestionPipeline messagingRequest =
        new CreateIngestionPipeline()
            .withName(ns.prefix("messaging_pipeline"))
            .withPipelineType(PipelineType.METADATA)
            .withService(messagingService.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(messagingMetadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline dbPipeline = createEntity(dbRequest);
    IngestionPipeline messagingPipeline = createEntity(messagingRequest);

    ListParams params = new ListParams();
    Map<String, String> queryParams = new HashMap<>();
    queryParams.put("serviceType", "messagingService");
    params.setQueryParams(queryParams);

    ListResponse<IngestionPipeline> result = listEntities(params);
    assertTrue(
        result.getData().stream().anyMatch(p -> p.getId().equals(messagingPipeline.getId())));

    queryParams.put("serviceType", "databaseService");
    params.setQueryParams(queryParams);
    result = listEntities(params);
    assertTrue(result.getData().stream().anyMatch(p -> p.getId().equals(dbPipeline.getId())));
  }

  @Test
  void test_listPipelinesFilteredByPipelineType(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);
    DatabaseServiceQueryUsagePipeline usagePipeline =
        new DatabaseServiceQueryUsagePipeline().withQueryLogDuration(1);

    CreateIngestionPipeline metadataRequest =
        new CreateIngestionPipeline()
            .withName(ns.prefix("metadata_pipeline"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    CreateIngestionPipeline usageRequest =
        new CreateIngestionPipeline()
            .withName(ns.prefix("usage_pipeline"))
            .withPipelineType(PipelineType.USAGE)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(usagePipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline metadataPipelineEntity = createEntity(metadataRequest);
    IngestionPipeline usagePipelineEntity = createEntity(usageRequest);

    ListParams params =
        new ListParams()
            .withService(service.getFullyQualifiedName())
            .withPipelineType("metadata")
            .withLimit(100);

    ListResponse<IngestionPipeline> result = listEntities(params);
    assertTrue(
        result.getData().stream().anyMatch(p -> p.getId().equals(metadataPipelineEntity.getId())));
    assertTrue(
        result.getData().stream().noneMatch(p -> p.getId().equals(usagePipelineEntity.getId())));
  }

  @Test
  void test_listPipelinesFilteredByService(TestNamespace ns) {
    DatabaseService service1 = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseService service2 = DatabaseServiceTestFactory.createSnowflake(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request1 =
        new CreateIngestionPipeline()
            .withName(ns.prefix("pipeline1"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service1.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    CreateIngestionPipeline request2 =
        new CreateIngestionPipeline()
            .withName(ns.prefix("pipeline2"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service2.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline1 = createEntity(request1);
    IngestionPipeline pipeline2 = createEntity(request2);

    ListParams params = new ListParams();
    Map<String, String> queryParams = new HashMap<>();
    queryParams.put("service", service1.getFullyQualifiedName());
    params.setQueryParams(queryParams);

    ListResponse<IngestionPipeline> result = listEntities(params);
    assertEquals(1, result.getData().size());
    assertEquals(pipeline1.getId(), result.getData().get(0).getId());
  }

  @Test
  void test_listPipelinesWhoseServiceIsSoftDeleted(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    IngestionPipeline pipeline =
        createEntity(
            createRequest(ns.prefix("orphaned"), ns).withService(service.getEntityReference()));

    softDeleteServiceRecursively(service);
    restoreEntity(pipeline.getId().toString());

    ListParams params =
        new ListParams().withService(service.getFullyQualifiedName()).withLimit(100);
    ListResponse<IngestionPipeline> result = listEntities(params);

    IngestionPipeline listed =
        result.getData().stream()
            .filter(p -> p.getId().equals(pipeline.getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(service.getId(), listed.getService().getId());
    assertTrue(listed.getService().getDeleted());
  }

  @Test
  void test_restoreServiceWithDeployedPipeline(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    CreateIngestionPipeline request =
        createRequest(ns.prefix("restored"), ns).withService(service.getEntityReference());
    IngestionPipeline pipeline = createEntity(request);
    PipelineServiceClientResponse deployResponse =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                IngestionPipelineResource.COLLECTION_PATH + "deploy/" + pipeline.getId(),
                null,
                PipelineServiceClientResponse.class);
    assertEquals(200, deployResponse.getCode());

    softDeleteServiceRecursively(service);
    SdkClients.adminClient().databaseServices().restore(service.getId().toString());

    IngestionPipeline restored = getEntity(pipeline.getId().toString());
    assertFalse(restored.getDeleted());
    assertTrue(restored.getDeployed());
  }

  private void softDeleteServiceRecursively(DatabaseService service) {
    Map<String, String> params = new HashMap<>();
    params.put("recursive", "true");
    SdkClients.adminClient().databaseServices().delete(service.getId().toString(), params);
  }

  @Test
  void test_updatePipelineScheduleInterval(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("schedule_update"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(
                new AirflowConfig().withStartDate(START_DATE).withScheduleInterval("5 * * * *"));

    IngestionPipeline pipeline = createEntity(request);
    assertEquals("5 * * * *", pipeline.getAirflowConfig().getScheduleInterval());

    pipeline.setAirflowConfig(
        new AirflowConfig().withStartDate(START_DATE).withScheduleInterval("7 * * * *"));
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("7 * * * *", updated.getAirflowConfig().getScheduleInterval());
  }

  @Test
  void test_updatePipelineConcurrency(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("concurrency_update"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE).withConcurrency(50));

    IngestionPipeline pipeline = createEntity(request);
    assertEquals(50, pipeline.getAirflowConfig().getConcurrency());

    pipeline.setAirflowConfig(new AirflowConfig().withStartDate(START_DATE).withConcurrency(110));
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals(110, updated.getAirflowConfig().getConcurrency());
  }

  @Test
  void test_updatePipelineStartDate(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    Date initialStartDate = START_DATE;
    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("startdate_update"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(initialStartDate));

    IngestionPipeline pipeline = createEntity(request);
    assertEquals(initialStartDate, pipeline.getAirflowConfig().getStartDate());

    Date newStartDate = new DateTime("2021-11-13T20:20:39+00:00").toDate();
    pipeline.setAirflowConfig(new AirflowConfig().withStartDate(newStartDate));
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals(newStartDate, updated.getAirflowConfig().getStartDate());
  }

  @Test
  void test_updateDatabaseServiceMetadataSourceConfig(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline initialPipeline =
        new DatabaseServiceMetadataPipeline()
            .withMarkDeletedTables(true)
            .withIncludeViews(true)
            .withSchemaFilterPattern(new FilterPattern().withExcludes(List.of("test.*")));

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("source_update"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(initialPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getSourceConfig());

    DatabaseServiceMetadataPipeline updatedPipeline =
        new DatabaseServiceMetadataPipeline()
            .withMarkDeletedTables(false)
            .withIncludeViews(true)
            .withSchemaFilterPattern(
                new FilterPattern().withExcludes(List.of("information_schema.*")))
            .withTableFilterPattern(new FilterPattern().withIncludes(List.of("sales.*")));

    pipeline.setSourceConfig(new SourceConfig().withConfig(updatedPipeline));
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertNotNull(updated.getSourceConfig());
  }

  @Test
  void test_updateDashboardServiceSourceConfig(TestNamespace ns) {
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);

    DashboardServiceMetadataPipeline initialPipeline =
        new DashboardServiceMetadataPipeline()
            .withDashboardFilterPattern(new FilterPattern().withIncludes(List.of("dashboard.*")));

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("dashboard_source_update"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(initialPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getSourceConfig());

    DashboardServiceMetadataPipeline updatedPipeline =
        new DashboardServiceMetadataPipeline()
            .withDashboardFilterPattern(
                new FilterPattern().withIncludes(List.of("test1.*", "test2.*")));

    pipeline.setSourceConfig(new SourceConfig().withConfig(updatedPipeline));
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertNotNull(updated.getSourceConfig());
  }

  @Test
  void test_updateMessagingServiceSourceConfig(TestNamespace ns) {
    MessagingService service = MessagingServiceTestFactory.createKafka(ns);

    MessagingServiceMetadataPipeline initialPipeline =
        new MessagingServiceMetadataPipeline()
            .withTopicFilterPattern(new FilterPattern().withExcludes(List.of("orders.*")));

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("messaging_source_update"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(initialPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getSourceConfig());

    MessagingServiceMetadataPipeline updatedPipeline =
        new MessagingServiceMetadataPipeline()
            .withTopicFilterPattern(
                new FilterPattern().withIncludes(List.of("topic1.*", "topic2.*")));

    pipeline.setSourceConfig(new SourceConfig().withConfig(updatedPipeline));
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertNotNull(updated.getSourceConfig());
  }

  @Test
  void test_createUsagePipeline(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceQueryUsagePipeline usagePipeline =
        new DatabaseServiceQueryUsagePipeline()
            .withQueryLogDuration(1)
            .withStageFileLocation("/tmp/test.log");

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("usage_pipeline"))
            .withPipelineType(PipelineType.USAGE)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(usagePipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertEquals(PipelineType.USAGE, pipeline.getPipelineType());
    assertNotNull(pipeline.getSourceConfig());
  }

  @Test
  void test_updateLoggerLevel(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("logger_level_update"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withLoggerLevel(LogLevels.INFO)
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    assertEquals(LogLevels.INFO, pipeline.getLoggerLevel());

    pipeline.setLoggerLevel(LogLevels.ERROR);
    IngestionPipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals(LogLevels.ERROR, updated.getLoggerLevel());
  }

  @Test
  void test_pipelineStatusCreation(TestNamespace ns) throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("status_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    String runId = UUID.randomUUID().toString();
    PipelineStatus status =
        new PipelineStatus()
            .withPipelineState(PipelineStatusType.RUNNING)
            .withRunId(runId)
            .withTimestamp(System.currentTimeMillis());

    OpenMetadataClient client = SdkClients.adminClient();
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";
    client.getHttpClient().execute(HttpMethod.PUT, path, status, PipelineStatus.class);

    String statusPath =
        "/v1/services/ingestionPipelines/"
            + pipeline.getFullyQualifiedName()
            + "/pipelineStatus/"
            + runId;
    PipelineStatus retrieved =
        client.getHttpClient().execute(HttpMethod.GET, statusPath, null, PipelineStatus.class);

    assertNotNull(retrieved);
    assertEquals(PipelineStatusType.RUNNING, retrieved.getPipelineState());
    assertEquals(runId, retrieved.getRunId());
  }

  @Test
  void test_pipelineStatusUpdate(TestNamespace ns) throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("status_update_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    String runId = UUID.randomUUID().toString();
    PipelineStatus initialStatus =
        new PipelineStatus()
            .withPipelineState(PipelineStatusType.RUNNING)
            .withRunId(runId)
            .withTimestamp(System.currentTimeMillis());

    OpenMetadataClient client = SdkClients.adminClient();
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";
    client.getHttpClient().execute(HttpMethod.PUT, path, initialStatus, PipelineStatus.class);

    PipelineStatus updatedStatus =
        new PipelineStatus()
            .withPipelineState(PipelineStatusType.SUCCESS)
            .withRunId(runId)
            .withTimestamp(System.currentTimeMillis());

    client.getHttpClient().execute(HttpMethod.PUT, path, updatedStatus, PipelineStatus.class);

    String statusPath =
        "/v1/services/ingestionPipelines/"
            + pipeline.getFullyQualifiedName()
            + "/pipelineStatus/"
            + runId;
    PipelineStatus retrieved =
        client.getHttpClient().execute(HttpMethod.GET, statusPath, null, PipelineStatus.class);

    assertNotNull(retrieved);
    assertEquals(PipelineStatusType.SUCCESS, retrieved.getPipelineState());
  }

  @Test
  void test_statusReportsCannotSetWhoTriggeredTheRun(TestNamespace ns)
      throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("triggered_by_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(new DatabaseServiceMetadataPipeline()))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    String runId = UUID.randomUUID().toString();
    OpenMetadataClient client = SdkClients.adminClient();
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";

    // triggeredBy is recorded only from the trigger request; a status report claiming it on a new
    // run or on a later update of the same run must not be stored.
    for (PipelineStatusType state :
        List.of(PipelineStatusType.QUEUED, PipelineStatusType.SUCCESS)) {
      client
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              path,
              new PipelineStatus()
                  .withPipelineState(state)
                  .withRunId(runId)
                  .withTimestamp(System.currentTimeMillis())
                  .withTriggeredBy("mallory"),
              PipelineStatus.class);

      PipelineStatus stored =
          client
              .getHttpClient()
              .execute(HttpMethod.GET, path + "/" + runId, null, PipelineStatus.class);

      assertEquals(state, stored.getPipelineState());
      assertNull(stored.getTriggeredBy());
    }
  }

  @Test
  void test_listPipelineStatusReturnsLatestRunsWithoutTimestampFilters(TestNamespace ns)
      throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("status_list_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    OpenMetadataClient client = SdkClients.adminClient();
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";

    long baseTimestamp = System.currentTimeMillis() - (48L * 60 * 60 * 1000);
    List<String> runIdsInAscendingTimestamp = new ArrayList<>();

    for (int i = 0; i < 7; i++) {
      String runId = UUID.randomUUID().toString();
      runIdsInAscendingTimestamp.add(runId);
      PipelineStatus status =
          new PipelineStatus()
              .withPipelineState(PipelineStatusType.SUCCESS)
              .withRunId(runId)
              .withTimestamp(baseTimestamp + (i * 1000L));
      client.getHttpClient().execute(HttpMethod.PUT, path, status, PipelineStatus.class);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> response =
        client.getHttpClient().execute(HttpMethod.GET, path, null, Map.class);
    List<?> rawData = (List<?>) response.get("data");
    Map<String, Object> paging = (Map<String, Object>) response.get("paging");

    assertNotNull(rawData);
    assertNotNull(paging);
    assertNull(paging.get("before"));
    assertNull(paging.get("after"));
    assertEquals(5, rawData.size());

    List<String> expectedLatestRunIds = new ArrayList<>(runIdsInAscendingTimestamp.subList(2, 7));
    Collections.reverse(expectedLatestRunIds);

    List<String> actualRunIds = new ArrayList<>();
    List<Long> actualTimestamps = new ArrayList<>();
    long oneDayAgo = System.currentTimeMillis() - (24L * 60 * 60 * 1000);

    for (Object item : rawData) {
      PipelineStatus status = JsonUtils.convertValue(item, PipelineStatus.class);
      actualRunIds.add(status.getRunId());
      actualTimestamps.add(status.getTimestamp());
      assertTrue(status.getTimestamp() < oneDayAgo);
    }

    assertEquals(expectedLatestRunIds, actualRunIds);
    for (int i = 1; i < actualTimestamps.size(); i++) {
      assertTrue(actualTimestamps.get(i - 1) >= actualTimestamps.get(i));
    }
  }

  @Test
  void test_pipelineStatusesFieldReturnsRecentRunsNewestFirst(TestNamespace ns)
      throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("statuses_field_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    OpenMetadataClient client = SdkClients.adminClient();
    String statusPath =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";

    long baseTimestamp = System.currentTimeMillis() - (48L * 60 * 60 * 1000);
    List<String> runIdsInAscendingTimestamp = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      String runId = UUID.randomUUID().toString();
      runIdsInAscendingTimestamp.add(runId);
      PipelineStatus status =
          new PipelineStatus()
              .withPipelineState(PipelineStatusType.SUCCESS)
              .withRunId(runId)
              .withTimestamp(baseTimestamp + (i * 1000L));
      client.getHttpClient().execute(HttpMethod.PUT, statusPath, status, PipelineStatus.class);
    }

    String entityPath =
        "/v1/services/ingestionPipelines/" + pipeline.getId() + "?fields=pipelineStatuses";
    IngestionPipeline withStatuses =
        client.getHttpClient().execute(HttpMethod.GET, entityPath, null, IngestionPipeline.class);

    List<PipelineStatus> statuses = withStatuses.getPipelineStatuses();
    assertNotNull(statuses);
    assertEquals(5, statuses.size());

    List<String> expectedNewestFirst = new ArrayList<>(runIdsInAscendingTimestamp.subList(2, 7));
    Collections.reverse(expectedNewestFirst);
    List<String> actualRunIds = statuses.stream().map(PipelineStatus::getRunId).toList();
    assertEquals(expectedNewestFirst, actualRunIds);
  }

  /**
   * Needs more than one pipeline: the single-entity read above binds a one-element hash list, where
   * a query ordered only by entity hash still looks correct. Timestamps are interleaved across the
   * two pipelines so a globally-sorted query fails too.
   */
  @Test
  void test_listWithPipelineStatusesOrdersEachPipelineNewestFirst(TestNamespace ns)
      throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    OpenMetadataClient client = SdkClients.adminClient();
    long base = System.currentTimeMillis() - (48L * 60 * 60 * 1000);

    Map<String, List<String>> expectedNewestFirst = new LinkedHashMap<>();
    for (int p = 0; p < 2; p++) {
      CreateIngestionPipeline request =
          new CreateIngestionPipeline()
              .withName(ns.prefix("list_statuses_order_" + p))
              .withPipelineType(PipelineType.METADATA)
              .withService(service.getEntityReference())
              .withSourceConfig(
                  new SourceConfig()
                      .withConfig(
                          new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true)))
              .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
      IngestionPipeline pipeline = createEntity(request);
      String statusPath =
          "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";

      List<String> runIds = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        String runId = UUID.randomUUID().toString();
        runIds.add(runId);
        PipelineStatus status =
            new PipelineStatus()
                .withPipelineState(PipelineStatusType.SUCCESS)
                .withRunId(runId)
                .withTimestamp(base + (i * 2000L) + (p * 1000L));
        client.getHttpClient().execute(HttpMethod.PUT, statusPath, status, PipelineStatus.class);
      }
      Collections.reverse(runIds);
      expectedNewestFirst.put(pipeline.getFullyQualifiedName(), runIds);
    }

    ListResponse<IngestionPipeline> listed =
        listEntities(
            new ListParams()
                .setFields("pipelineStatuses")
                .setLimit(1000)
                .setService(service.getFullyQualifiedName()));

    for (Map.Entry<String, List<String>> expected : expectedNewestFirst.entrySet()) {
      IngestionPipeline pipeline =
          listed.getData().stream()
              .filter(candidate -> expected.getKey().equals(candidate.getFullyQualifiedName()))
              .findFirst()
              .orElseThrow(() -> new AssertionError("pipeline missing from list: " + expected));
      List<String> actual =
          pipeline.getPipelineStatuses().stream().map(PipelineStatus::getRunId).toList();
      assertEquals(
          expected.getValue(), actual, "runs must be newest-first for " + expected.getKey());
    }
  }

  @Test
  void test_pipelineStatusDeletion(TestNamespace ns) throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("status_delete_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    String runId = UUID.randomUUID().toString();
    PipelineStatus status =
        new PipelineStatus()
            .withPipelineState(PipelineStatusType.SUCCESS)
            .withRunId(runId)
            .withTimestamp(System.currentTimeMillis());

    OpenMetadataClient client = SdkClients.adminClient();
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";
    client.getHttpClient().execute(HttpMethod.PUT, path, status, PipelineStatus.class);

    String deletePath = "/v1/services/ingestionPipelines/" + pipeline.getId() + "/pipelineStatus";
    client.getHttpClient().execute(HttpMethod.DELETE, deletePath, null, Void.class);
  }

  @Test
  void test_pipelineStatusDeletionByRunId(TestNamespace ns) throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("status_delete_runid_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    String runId1 = UUID.randomUUID().toString();
    String runId2 = UUID.randomUUID().toString();

    OpenMetadataClient client = SdkClients.adminClient();
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";

    PipelineStatus status1 =
        new PipelineStatus()
            .withPipelineState(PipelineStatusType.RUNNING)
            .withRunId(runId1)
            .withTimestamp(System.currentTimeMillis());
    client.getHttpClient().execute(HttpMethod.PUT, path, status1, PipelineStatus.class);

    PipelineStatus status2 =
        new PipelineStatus()
            .withPipelineState(PipelineStatusType.SUCCESS)
            .withRunId(runId2)
            .withTimestamp(System.currentTimeMillis());
    client.getHttpClient().execute(HttpMethod.PUT, path, status2, PipelineStatus.class);

    String deletePath =
        "/v1/services/ingestionPipelines/" + pipeline.getId() + "/pipelineStatus/" + runId1;
    client.getHttpClient().execute(HttpMethod.DELETE, deletePath, null, Void.class);

    String statusPath =
        "/v1/services/ingestionPipelines/"
            + pipeline.getFullyQualifiedName()
            + "/pipelineStatus/"
            + runId2;
    PipelineStatus retrieved =
        client.getHttpClient().execute(HttpMethod.GET, statusPath, null, PipelineStatus.class);
    assertNotNull(retrieved);
    assertEquals(runId2, retrieved.getRunId());
  }

  @Test
  void test_pipelineProgressTracking(TestNamespace ns) throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("progress_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    String runId = UUID.randomUUID().toString();

    Progress progressData = new Progress();
    progressData.withAdditionalProperty(
        "databases",
        new ProgressProperty().withTotal(1).withProcessed(1).withEstimatedRemainingSeconds(0));
    progressData.withAdditionalProperty(
        "schemas",
        new ProgressProperty().withTotal(47).withProcessed(30).withEstimatedRemainingSeconds(120));
    progressData.withAdditionalProperty(
        "tables",
        new ProgressProperty()
            .withTotal(9621)
            .withProcessed(5000)
            .withEstimatedRemainingSeconds(600));

    List<StepSummary> steps = new ArrayList<>();
    StepSummary stepSummary =
        new StepSummary()
            .withName("TestSource")
            .withRecords(5000)
            .withUpdatedRecords(100)
            .withWarnings(5)
            .withErrors(2)
            .withFiltered(50)
            .withProgress(progressData);
    steps.add(stepSummary);

    PipelineStatus status =
        new PipelineStatus()
            .withRunId(runId)
            .withPipelineState(PipelineStatusType.RUNNING)
            .withStartDate(System.currentTimeMillis())
            .withTimestamp(System.currentTimeMillis())
            .withStatus(steps);

    OpenMetadataClient client = SdkClients.adminClient();
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";
    client.getHttpClient().execute(HttpMethod.PUT, path, status, PipelineStatus.class);

    String statusPath =
        "/v1/services/ingestionPipelines/"
            + pipeline.getFullyQualifiedName()
            + "/pipelineStatus/"
            + runId;
    PipelineStatus retrieved =
        client.getHttpClient().execute(HttpMethod.GET, statusPath, null, PipelineStatus.class);

    assertNotNull(retrieved);
    assertNotNull(retrieved.getStatus());
    assertEquals(1, retrieved.getStatus().size());
    assertNotNull(retrieved.getStatus().get(0).getProgress());

    Progress retrievedProgress = retrieved.getStatus().get(0).getProgress();
    assertEquals(3, retrievedProgress.getAdditionalProperties().size());

    ProgressProperty dbProgress = retrievedProgress.getAdditionalProperties().get("databases");
    assertNotNull(dbProgress);
    assertEquals(1, dbProgress.getTotal());
    assertEquals(1, dbProgress.getProcessed());

    ProgressProperty schemaProgress = retrievedProgress.getAdditionalProperties().get("schemas");
    assertNotNull(schemaProgress);
    assertEquals(47, schemaProgress.getTotal());
    assertEquals(30, schemaProgress.getProcessed());

    ProgressProperty tableProgress = retrievedProgress.getAdditionalProperties().get("tables");
    assertNotNull(tableProgress);
    assertEquals(9621, tableProgress.getTotal());
    assertEquals(5000, tableProgress.getProcessed());
  }

  @Test
  void test_multipleServicesWithSamePipelineName(TestNamespace ns) {
    DatabaseService service1 = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseService service2 = DatabaseServiceTestFactory.createSnowflake(ns);

    String pipelineName = ns.prefix("same_name");
    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request1 =
        new CreateIngestionPipeline()
            .withName(pipelineName)
            .withPipelineType(PipelineType.METADATA)
            .withService(service1.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    CreateIngestionPipeline request2 =
        new CreateIngestionPipeline()
            .withName(pipelineName)
            .withPipelineType(PipelineType.METADATA)
            .withService(service2.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline1 = createEntity(request1);
    IngestionPipeline pipeline2 = createEntity(request2);

    assertNotNull(pipeline1);
    assertNotNull(pipeline2);
    assertNotEquals(pipeline1.getFullyQualifiedName(), pipeline2.getFullyQualifiedName());
  }

  @Test
  void test_pipelineWithAllAirflowConfigOptions(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    Integer concurrency = 75;
    Integer retries = 3;
    Integer retryDelay = 300;
    String scheduleInterval = "0 */6 * * *";
    Date startDate = new DateTime("2023-01-01T00:00:00+00:00").toDate();
    Date endDate = new DateTime("2024-12-31T23:59:59+00:00").toDate();

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("full_airflow_config"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(
                new AirflowConfig()
                    .withStartDate(startDate)
                    .withEndDate(endDate)
                    .withScheduleInterval(scheduleInterval)
                    .withConcurrency(concurrency)
                    .withMaxActiveRuns(5)
                    .withWorkflowTimeout(3600)
                    .withRetries(retries)
                    .withRetryDelay(retryDelay));

    IngestionPipeline pipeline = createEntity(request);

    assertNotNull(pipeline.getAirflowConfig());
    assertEquals(startDate, pipeline.getAirflowConfig().getStartDate());
    assertEquals(endDate, pipeline.getAirflowConfig().getEndDate());
    assertEquals(scheduleInterval, pipeline.getAirflowConfig().getScheduleInterval());
    assertEquals(concurrency, pipeline.getAirflowConfig().getConcurrency());
    assertEquals(5, pipeline.getAirflowConfig().getMaxActiveRuns());
    assertEquals(3600, pipeline.getAirflowConfig().getWorkflowTimeout());
    assertEquals(retries, pipeline.getAirflowConfig().getRetries());
    assertEquals(retryDelay, pipeline.getAirflowConfig().getRetryDelay());
  }

  @Test
  void post_IngestionPipelineWithoutRequiredService_400() {
    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName("pipeline_without_service")
            .withPipelineType(PipelineType.METADATA)
            .withService(null)
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating ingestion pipeline without service should fail");
  }

  @Test
  void post_AirflowWithDifferentServices_200_OK(TestNamespace ns) {
    DatabaseService postgres = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseService snowflake = DatabaseServiceTestFactory.createSnowflake(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request1 =
        new CreateIngestionPipeline()
            .withName(ns.prefix("pipeline_postgres"))
            .withPipelineType(PipelineType.METADATA)
            .withService(postgres.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline1 = createEntity(request1);
    assertEquals(postgres.getName(), pipeline1.getService().getName());

    CreateIngestionPipeline request2 =
        new CreateIngestionPipeline()
            .withName(ns.prefix("pipeline_snowflake"))
            .withPipelineType(PipelineType.METADATA)
            .withService(snowflake.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline2 = createEntity(request2);
    assertEquals(snowflake.getName(), pipeline2.getService().getName());
  }

  @Test
  void post_dbtPipeline_configIsEncrypted(TestNamespace ns) throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    AWSCredentials awsCredentials =
        new AWSCredentials()
            .withAwsAccessKeyId("123456789")
            .withAwsSecretAccessKey("asdfqwer1234")
            .withAwsRegion("eu-west-2");

    DbtPipeline dbtPipeline =
        new DbtPipeline()
            .withDbtConfigSource(new DbtS3Config().withDbtSecurityConfig(awsCredentials));

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("dbt_pipeline"))
            .withPipelineType(PipelineType.DBT)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(dbtPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    DbtPipeline actualDbtPipeline =
        JsonUtils.convertValue(pipeline.getSourceConfig().getConfig(), DbtPipeline.class);
    DbtS3Config actualDbtS3Config =
        JsonUtils.convertValue(actualDbtPipeline.getDbtConfigSource(), DbtS3Config.class);

    assertEquals(
        awsCredentials.getAwsAccessKeyId(),
        actualDbtS3Config.getDbtSecurityConfig().getAwsAccessKeyId());
    assertEquals(
        awsCredentials.getAwsRegion(), actualDbtS3Config.getDbtSecurityConfig().getAwsRegion());

    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        actualDbtS3Config.getDbtSecurityConfig().getAwsSecretAccessKey());

    IngestionPipeline botPipeline =
        SdkClients.ingestionBotClient().ingestionPipelines().get(pipeline.getId().toString());

    DbtPipeline botDbtPipeline =
        JsonUtils.convertValue(botPipeline.getSourceConfig().getConfig(), DbtPipeline.class);
    DbtS3Config botDbtS3Config =
        JsonUtils.convertValue(botDbtPipeline.getDbtConfigSource(), DbtS3Config.class);

    assertEquals(
        awsCredentials.getAwsAccessKeyId(),
        botDbtS3Config.getDbtSecurityConfig().getAwsAccessKeyId());
    assertEquals(
        awsCredentials.getAwsRegion(), botDbtS3Config.getDbtSecurityConfig().getAwsRegion());
    assertEquals(
        awsCredentials.getAwsSecretAccessKey(),
        botDbtS3Config.getDbtSecurityConfig().getAwsSecretAccessKey());

    actualDbtS3Config.getDbtSecurityConfig().setAwsRegion("us-east-1");
    actualDbtPipeline.setDbtConfigSource(actualDbtS3Config);
    SourceConfig maskedSourceConfig = new SourceConfig().withConfig(actualDbtPipeline);
    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/sourceConfig")
        .set("value", JsonUtils.valueToTree(maskedSourceConfig));

    SdkClients.adminClient().ingestionPipelines().patch(pipeline.getId(), patch);

    IngestionPipeline patchedPipeline =
        SdkClients.ingestionBotClient().ingestionPipelines().get(pipeline.getId());
    DbtPipeline patchedDbtPipeline =
        JsonUtils.convertValue(patchedPipeline.getSourceConfig().getConfig(), DbtPipeline.class);
    DbtS3Config patchedDbtS3Config =
        JsonUtils.convertValue(patchedDbtPipeline.getDbtConfigSource(), DbtS3Config.class);
    assertEquals("us-east-1", patchedDbtS3Config.getDbtSecurityConfig().getAwsRegion());
    assertEquals(
        awsCredentials.getAwsSecretAccessKey(),
        patchedDbtS3Config.getDbtSecurityConfig().getAwsSecretAccessKey());
  }

  /** A storage manifest's store credentials are masked for readers, as a dbt source's are. */
  @Test
  void test_storageManifestCredentialsAreMaskedForReaders(TestNamespace ns) {
    StorageService service = StorageServiceTestFactory.createS3(ns);
    String secret = "manifest-secret-" + ns.uniqueShortId();
    StorageServiceMetadataPipeline storageMetadata =
        new StorageServiceMetadataPipeline()
            .withStorageMetadataConfigSource(
                new StorageMetadataS3Config()
                    .withSecurityConfig(
                        new AWSCredentials()
                            .withAwsAccessKeyId("manifest-key")
                            .withAwsSecretAccessKey(secret)
                            .withAwsRegion("us-east-1"))
                    .withPrefixConfig(
                        new StorageMetadataBucketDetails()
                            .withContainerName("manifests")
                            .withObjectPrefix("openmetadata")));
    IngestionPipeline pipeline =
        createEntity(
            new CreateIngestionPipeline()
                .withName(ns.prefix("storage_manifest"))
                .withPipelineType(PipelineType.METADATA)
                .withService(service.getEntityReference())
                .withSourceConfig(new SourceConfig().withConfig(storageMetadata))
                .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE)));
    String path = getResourcePath() + pipeline.getId();

    String asAdmin =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null);
    String asBot =
        SdkClients.ingestionBotClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, path, null);

    assertFalse(asAdmin.contains(secret), asAdmin);
    assertTrue(asAdmin.contains(PasswordEntityMasker.PASSWORD_MASK), asAdmin);
    assertTrue(
        asBot.contains(secret), "the ingestion bot runs the pipeline with the stored secret");
  }

  /**
   * A manifest source that matches none of the source schemas cannot be typed, so neither the masker
   * nor the secrets manager would reach the credentials in it: it is refused instead of stored.
   */
  @Test
  void test_storageManifestMatchingNoSourceSchemaIsRefused(TestNamespace ns) {
    StorageService service = StorageServiceTestFactory.createS3(ns);
    Map<String, Object> source =
        Map.of(
            "securityConfig",
            Map.of(
                "awsAccessKeyId",
                "manifest-key",
                "awsSecretAccessKey",
                "manifest-secret-" + ns.uniqueShortId(),
                "awsRegion",
                "us-east-1"),
            "prefixConfig",
            Map.of("containerName", "manifests", "objectPrefix", "openmetadata"),
            "notInAnySourceSchema",
            "x");
    CreateIngestionPipeline create =
        new CreateIngestionPipeline()
            .withName(ns.prefix("storage_malformed"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(
                new SourceConfig()
                    .withConfig(
                        Map.of("type", "StorageMetadata", "storageMetadataConfigSource", source)))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .execute(HttpMethod.POST, getResourcePath(), create, IngestionPipeline.class));
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
  }

  /** The connections a test suite pipeline carries are masked for readers, as a service's are. */
  @Test
  void test_testSuiteConnectionSecretsAreMaskedForReaders(final TestNamespace ns) {
    final String password = "suite-password-" + ns.uniqueShortId();
    final IngestionPipeline pipeline =
        createEntity(testSuitePipelineRequest(ns, mysqlTestSuiteConfig(password)));
    final String path = getResourcePath() + pipeline.getId();
    final String asAdmin =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null);
    final String asBot =
        SdkClients.ingestionBotClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, path, null);

    assertFalse(asAdmin.contains(password), asAdmin);
    assertTrue(asAdmin.contains(PasswordEntityMasker.PASSWORD_MASK), asAdmin);
    assertTrue(asBot.contains(password), "the ingestion bot runs the suite with the stored secret");
  }

  /**
   * An owner who sees a test suite connection's password masked must re-enter it when pointing the
   * connection at another host.
   */
  @Test
  void test_testSuiteConnectionSecretsMustBeReenteredWhenRetargeted(final TestNamespace ns)
      throws Exception {
    final User owner = createSuiteOwner(ns);
    final OpenMetadataClient asOwner =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});
    final IngestionPipeline pipeline =
        createEntity(
            testSuitePipelineRequest(
                    ns, mysqlTestSuiteConfig("suite-password-" + ns.uniqueShortId()))
                .withOwners(List.of(owner.getEntityReference())));

    assertTestSuiteRetargetPatchRefused(asOwner, pipeline);
    assertTestSuiteRetargetPutRefused(asOwner, pipeline);
    asOwner
        .ingestionPipelines()
        .patch(pipeline.getId(), replace("/sourceConfig/config/testCases", List.of("tc1")));
    asOwner
        .ingestionPipelines()
        .patch(
            pipeline.getId(),
            JsonUtils.getObjectMapper()
                .createArrayNode()
                .add(
                    replaceOp(
                        "/sourceConfig/config/serviceConnections/0/serviceConnection/config/hostPort",
                        "retargeted.example:3306"))
                .add(
                    replaceOp(
                        "/sourceConfig/config/serviceConnections/0/serviceConnection/config/authType/password",
                        "entered-again")));
  }

  private static User createSuiteOwner(final TestNamespace ns) {
    final String ownerName = "suiteowner" + ns.shortPrefix();
    return SdkClients.adminClient()
        .users()
        .create(new CreateUser().withName(ownerName).withEmail(ownerName + "@test.com"));
  }

  private static void assertTestSuiteRetargetPatchRefused(
      final OpenMetadataClient asOwner, final IngestionPipeline pipeline) {
    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                asOwner
                    .ingestionPipelines()
                    .patch(
                        pipeline.getId(),
                        replace(
                            "/sourceConfig/config/serviceConnections/0/serviceConnection/config/hostPort",
                            "elsewhere.example:3306")));
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
  }

  private static void assertTestSuiteRetargetPutRefused(
      final OpenMetadataClient asOwner, final IngestionPipeline pipeline) {
    final IngestionPipeline masked = asOwner.ingestionPipelines().get(pipeline.getId().toString());
    final TestSuitePipeline maskedSuite =
        JsonUtils.convertValue(masked.getSourceConfig().getConfig(), TestSuitePipeline.class);
    final DatabaseConnection conn =
        JsonUtils.convertValue(
            maskedSuite.getServiceConnections().getFirst().getServiceConnection(),
            DatabaseConnection.class);
    final MysqlConnection mysql = JsonUtils.convertValue(conn.getConfig(), MysqlConnection.class);
    conn.setConfig(mysql.withHostPort("elsewhere.example:3306"));
    maskedSuite.getServiceConnections().getFirst().setServiceConnection(conn);
    final CreateIngestionPipeline putRequest =
        new CreateIngestionPipeline()
            .withName(pipeline.getName())
            .withPipelineType(PipelineType.TEST_SUITE)
            .withService(pipeline.getService())
            .withSourceConfig(new SourceConfig().withConfig(maskedSuite))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                asOwner
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT,
                        INGESTION_PIPELINES_PATH,
                        putRequest,
                        IngestionPipeline.class));
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
  }

  private static TestSuitePipeline mysqlTestSuiteConfig(final String password) {
    return new TestSuitePipeline()
        .withServiceConnections(
            List.of(
                new ServiceConnections()
                    .withServiceName("suite_mysql")
                    .withServiceConnection(
                        new DatabaseConnection()
                            .withConfig(
                                new MysqlConnection()
                                    .withHostPort("localhost:3306")
                                    .withUsername("suite_user")
                                    .withAuthType(new basicAuth().withPassword(password))))));
  }

  /** A test suite connection that cannot be typed would keep its secrets out of reach. */
  @Test
  void test_testSuiteConnectionOfNoKnownTypeIsRefused(TestNamespace ns) {
    Map<String, Object> connection =
        Map.of(
            "serviceName",
            "suite_unknown",
            "serviceConnection",
            Map.of(
                "config",
                Map.of(
                    "type",
                    "NotAConnectionType",
                    "password",
                    "suite-password-" + ns.uniqueShortId())));
    CreateIngestionPipeline create =
        testSuitePipelineRequest(
            ns, Map.of("type", "TestSuite", "serviceConnections", List.of(connection)));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .execute(HttpMethod.POST, getResourcePath(), create, IngestionPipeline.class));
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
  }

  /** Editing a test suite pipeline's test case selection replaces the stored selection. */
  @Test
  void test_updateTestSuitePipelineTestCasesPersistsSelection(final TestNamespace ns) {
    final String kept = ns.shortPrefix("tc_kept");
    final CreateIngestionPipeline request =
        testSuitePipelineRequest(
            ns, new TestSuitePipeline().withTestCases(List.of(kept, ns.shortPrefix("tc_dropped"))));
    final IngestionPipeline pipeline = createEntity(request);

    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            INGESTION_PIPELINES_PATH,
            request.withSourceConfig(
                new SourceConfig()
                    .withConfig(new TestSuitePipeline().withTestCases(List.of(kept)))),
            IngestionPipeline.class);

    final TestSuitePipeline stored =
        JsonUtils.convertValue(
            readMasked(pipeline.getId()).getSourceConfig().getConfig(), TestSuitePipeline.class);
    assertEquals(List.of(kept), stored.getTestCases());
  }

  private static CreateIngestionPipeline testSuitePipelineRequest(
      TestNamespace ns, Object testSuiteConfig) {
    TestSuite logicalSuite =
        SdkClients.adminClient()
            .testSuites()
            .create(new CreateTestSuite().withName(ns.prefix("suite_connections")));
    return new CreateIngestionPipeline()
        .withName(ns.prefix("suite_connections"))
        .withPipelineType(PipelineType.TEST_SUITE)
        .withService(logicalSuite.getEntityReference())
        .withSourceConfig(new SourceConfig().withConfig(testSuiteConfig))
        .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
  }

  /**
   * An owner who sees the dbt Cloud token masked may change the pipeline's other settings, but
   * pointing the source at another host means entering the token again: restoring the stored one
   * would send it there.
   */
  @Test
  void test_dbtTokenMustBeReenteredWhenTheSourceMoves(TestNamespace ns) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    String ownerName = "dbtowner" + ns.shortPrefix();
    User owner =
        SdkClients.adminClient()
            .users()
            .create(new CreateUser().withName(ownerName).withEmail(ownerName + "@test.com"));
    OpenMetadataClient asOwner =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});
    String token = "dbt-token-" + ns.uniqueShortId();
    IngestionPipeline pipeline =
        createEntity(
            new CreateIngestionPipeline()
                .withName(ns.prefix("dbt_cloud"))
                .withPipelineType(PipelineType.DBT)
                .withService(service.getEntityReference())
                .withOwners(List.of(owner.getEntityReference()))
                .withSourceConfig(
                    new SourceConfig()
                        .withConfig(
                            new DbtPipeline()
                                .withDbtConfigSource(
                                    new DbtCloudConfig()
                                        .withDbtCloudAuthToken(token)
                                        .withDbtCloudAccountId("1")
                                        .withDbtCloudUrl(URI.create("https://cloud.getdbt.com")))))
                .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE)));

    OpenMetadataException patchElsewhere =
        assertThrows(
            OpenMetadataException.class,
            () ->
                asOwner
                    .ingestionPipelines()
                    .patch(
                        pipeline.getId(),
                        replace(
                            "/sourceConfig/config/dbtConfigSource/dbtCloudUrl",
                            "https://elsewhere.example")));
    assertEquals(400, patchElsewhere.getStatusCode(), patchElsewhere.getMessage());

    IngestionPipeline masked = asOwner.ingestionPipelines().get(pipeline.getId().toString());
    DbtPipeline maskedDbt =
        JsonUtils.convertValue(masked.getSourceConfig().getConfig(), DbtPipeline.class);
    DbtCloudConfig maskedCloud =
        JsonUtils.convertValue(maskedDbt.getDbtConfigSource(), DbtCloudConfig.class);
    assertEquals(PasswordEntityMasker.PASSWORD_MASK, maskedCloud.getDbtCloudAuthToken());
    maskedDbt.setDbtConfigSource(
        maskedCloud.withDbtCloudUrl(URI.create("https://elsewhere.example")));
    OpenMetadataException putElsewhere =
        assertThrows(
            OpenMetadataException.class,
            () ->
                asOwner
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT,
                        INGESTION_PIPELINES_PATH,
                        new CreateIngestionPipeline()
                            .withName(pipeline.getName())
                            .withPipelineType(PipelineType.DBT)
                            .withService(service.getEntityReference())
                            .withSourceConfig(new SourceConfig().withConfig(maskedDbt))
                            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE)),
                        IngestionPipeline.class));
    assertEquals(400, putElsewhere.getStatusCode(), putElsewhere.getMessage());

    asOwner
        .ingestionPipelines()
        .patch(pipeline.getId(), replace("/sourceConfig/config/dbtUpdateDescriptions", true));
    asOwner
        .ingestionPipelines()
        .patch(
            pipeline.getId(),
            JsonUtils.getObjectMapper()
                .createArrayNode()
                .add(
                    replaceOp(
                        "/sourceConfig/config/dbtConfigSource/dbtCloudUrl",
                        "https://elsewhere.example"))
                .add(
                    replaceOp(
                        "/sourceConfig/config/dbtConfigSource/dbtCloudAuthToken",
                        "entered-again")));
  }

  private static ArrayNode replace(String path, Object value) {
    return JsonUtils.getObjectMapper().createArrayNode().add(replaceOp(path, value));
  }

  private static ObjectNode replaceOp(String path, Object value) {
    ObjectNode op = JsonUtils.getObjectMapper().createObjectNode();
    op.put("op", "replace").put("path", path);
    op.set("value", JsonUtils.valueToTree(value));
    return op;
  }

  @ParameterizedTest
  @ValueSource(strings = {"*", "W/\"0.1\""})
  void patchWithIfMatch_dbtCredentialsStayEncrypted(String ifMatch, TestNamespace ns) {
    String secret = "dbt-conditional-secret-" + UUID.randomUUID();
    IngestionPipeline pipeline = createDbtPipelineWithSecret(ns, secret);
    OpenMetadataClient user = SdkClients.testUserClient();

    IngestionPipeline patched =
        user.ingestionPipelines()
            .patch(pipeline.getId(), descriptionPatch("Updated by a regular user"), ifMatch);

    assertEquals("Updated by a regular user", patched.getDescription());
    assertNotEquals(pipeline.getVersion(), patched.getVersion());
    assertAll(
        () -> assertDbtSecretEncrypted(storedPipelineJson(pipeline.getId()), secret),
        () ->
            assertDbtSecretEncrypted(
                storedPipelineVersionJson(pipeline.getId(), pipeline.getVersion()), secret));
    assertDbtSecretMasked(JsonUtils.pojoToJson(patched), secret);
    assertPipelineReadsMaskSecrets(user, pipeline, patched, secret);
    assertFollowerResponsesMaskSecrets(user, pipeline.getId(), secret);
    assertEquals(
        secret,
        dbtSecret(
            JsonUtils.pojoToJson(
                SdkClients.ingestionBotClient().ingestionPipelines().get(pipeline.getId()))));

    IngestionPipeline reverted =
        user.ingestionPipelines()
            .patch(pipeline.getId(), descriptionPatch(pipeline.getDescription()));
    assertEquals(pipeline.getVersion(), reverted.getVersion());
    assertEquals(pipeline.getDescription(), reverted.getDescription());
    assertDbtSecretEncrypted(storedPipelineJson(pipeline.getId()), secret);
  }

  @Test
  void patchWithStaleIfMatch_doesNotRewriteDbtCredentials(TestNamespace ns) {
    IngestionPipeline pipeline =
        createDbtPipelineWithSecret(ns, "dbt-stale-secret-" + UUID.randomUUID());
    OpenMetadataClient user = SdkClients.testUserClient();
    user.ingestionPipelines().patch(pipeline.getId(), descriptionPatch("Accepted edit"), "*");
    String stored = storedPipelineJson(pipeline.getId());
    String history = storedPipelineVersionJson(pipeline.getId(), pipeline.getVersion());

    OpenMetadataException failure =
        assertThrows(
            OpenMetadataException.class,
            () ->
                user.ingestionPipelines()
                    .patch(
                        pipeline.getId(),
                        descriptionPatch("Rejected edit"),
                        "W/\"" + pipeline.getVersion() + "\""));

    assertEquals(412, failure.getStatusCode());
    assertEquals(stored, storedPipelineJson(pipeline.getId()));
    assertEquals(history, storedPipelineVersionJson(pipeline.getId(), pipeline.getVersion()));
  }

  @Test
  void pipelineAcceptsAnEncryptedSecretOnlyAsItsOwnStoredValue(TestNamespace ns) {
    IngestionPipeline source = createDbtPipelineWithSecret(ns, "dbt-source-secret");
    EntityReference service = source.getService();
    String sourceToken = dbtSecret(storedPipelineJson(source.getId()));

    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> createEntity(dbtRequest(ns.prefix("dbt_cipher_copy"), service, sourceToken)))
            .getStatusCode());

    putPipeline(dbtRequest(source.getName(), service, sourceToken));
    assertDbtSecretEncrypted(storedPipelineJson(source.getId()), "dbt-source-secret");

    IngestionPipeline target =
        createEntity(dbtRequest(ns.prefix("dbt_cipher_target"), service, "dbt-target-secret"));
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> putPipeline(dbtRequest(target.getName(), service, sourceToken)))
            .getStatusCode());
    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.add(
        replaceOp(
            "/sourceConfig/config/dbtConfigSource/dbtSecurityConfig/awsSecretAccessKey",
            sourceToken));
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> SdkClients.adminClient().ingestionPipelines().patch(target.getId(), patch))
            .getStatusCode());
    assertDbtSecretEncrypted(storedPipelineJson(target.getId()), "dbt-target-secret");
  }

  private static void putPipeline(CreateIngestionPipeline request) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/services/ingestionPipelines", request, IngestionPipeline.class);
  }

  private CreateIngestionPipeline dbtRequest(String name, EntityReference service, String secret) {
    AWSCredentials credentials =
        new AWSCredentials()
            .withAwsAccessKeyId("dbt-conditional-access-key")
            .withAwsSecretAccessKey(secret)
            .withAwsRegion("us-east-1");
    DbtPipeline dbt =
        new DbtPipeline().withDbtConfigSource(new DbtS3Config().withDbtSecurityConfig(credentials));
    return new CreateIngestionPipeline()
        .withName(name)
        .withPipelineType(PipelineType.DBT)
        .withService(service)
        .withSourceConfig(new SourceConfig().withConfig(dbt))
        .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
  }

  /**
   * The certificates and key used to fetch dbt artifacts over HTTPS are stored encrypted, masked for
   * readers, and kept when an edit sends the masks back.
   */
  @Test
  void test_dbtHttpSslSecretsAreEncryptedAndMasked(final TestNamespace ns) {
    final ValidateSSLClientConfig sslConfig = dbtSslConfig(ns.uniqueShortId());
    final IngestionPipeline pipeline = createDbtHttpSslPipeline(ns, sslConfig);

    assertDbtSslEncryptedAndMasked(pipeline.getId(), sslConfig);
    patchDbtPipelineWithMaskedSsl(pipeline.getId());
    assertEquals(sslConfig, botDbtSslConfig(pipeline.getId()));
    assertHoldsNoDbtSslSecret(storedPipelineJson(pipeline.getId()), sslConfig);
  }

  private static ValidateSSLClientConfig dbtSslConfig(final String unique) {
    return new ValidateSSLClientConfig()
        .withCaCertificate("dbt-ca-" + unique)
        .withSslCertificate("dbt-cert-" + unique)
        .withSslKey("dbt-key-" + unique);
  }

  private IngestionPipeline createDbtHttpSslPipeline(
      final TestNamespace ns, final ValidateSSLClientConfig sslConfig) {
    final DbtPipeline dbt =
        new DbtPipeline()
            .withDbtConfigSource(
                new DbtHttpConfig()
                    .withDbtManifestHttpPath("https://dbt.example.com/manifest.json")
                    .withDbtVerifySSL(VerifySSL.VALIDATE)
                    .withDbtSSLConfig(sslConfig));
    return createEntity(
        createMinimalRequest(ns)
            .withName(ns.prefix("dbt_http_ssl"))
            .withPipelineType(PipelineType.DBT)
            .withSourceConfig(new SourceConfig().withConfig(dbt)));
  }

  private void assertDbtSslEncryptedAndMasked(
      final UUID pipelineId, final ValidateSSLClientConfig sslConfig) {
    final String stored = storedPipelineJson(pipelineId);
    assertHoldsNoDbtSslSecret(stored, sslConfig);
    assertTrue(stored.contains(Fernet.FERNET_PREFIX), "Stored certificates must be encrypted");
    final IngestionPipeline asAdmin = SdkClients.adminClient().ingestionPipelines().get(pipelineId);
    final String asAdminJson = JsonUtils.pojoToJson(asAdmin);
    assertHoldsNoDbtSslSecret(asAdminJson, sslConfig);
    assertTrue(asAdminJson.contains(PasswordEntityMasker.PASSWORD_MASK), asAdminJson);
    assertEquals(sslConfig, botDbtSslConfig(pipelineId));
  }

  private static void patchDbtPipelineWithMaskedSsl(final UUID pipelineId) {
    final IngestionPipeline asAdmin = SdkClients.adminClient().ingestionPipelines().get(pipelineId);
    final DbtPipeline maskedDbt =
        JsonUtils.convertValue(asAdmin.getSourceConfig().getConfig(), DbtPipeline.class)
            .withDbtUpdateDescriptions(true);
    final ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.add(replaceOp("/sourceConfig", new SourceConfig().withConfig(maskedDbt)));
    SdkClients.adminClient().ingestionPipelines().patch(pipelineId, patch);
  }

  private static void assertHoldsNoDbtSslSecret(String json, ValidateSSLClientConfig sslConfig) {
    assertFalse(json.contains(sslConfig.getCaCertificate()), json);
    assertFalse(json.contains(sslConfig.getSslCertificate()), json);
    assertFalse(json.contains(sslConfig.getSslKey()), json);
  }

  private static ValidateSSLClientConfig botDbtSslConfig(UUID pipelineId) {
    IngestionPipeline asBot = SdkClients.ingestionBotClient().ingestionPipelines().get(pipelineId);
    DbtPipeline dbt =
        JsonUtils.convertValue(asBot.getSourceConfig().getConfig(), DbtPipeline.class);
    DbtHttpConfig source = JsonUtils.convertValue(dbt.getDbtConfigSource(), DbtHttpConfig.class);
    return JsonUtils.convertValue(source.getDbtSSLConfig(), ValidateSSLClientConfig.class);
  }

  /**
   * A client that reads a pipeline and PUTs the same body back, naming the service by id alone as
   * SDK clients do, keeps every stored source secret, as a PATCH does.
   */
  @Test
  void test_putOfAPipelineReadMaskedKeepsItsStoredSecrets(final TestNamespace ns) {
    final String password = "suite-password-" + ns.uniqueShortId();
    final IngestionPipeline suite =
        createEntity(testSuitePipelineRequest(ns, mysqlTestSuiteConfig(password)));
    final ValidateSSLClientConfig sslConfig = dbtSslConfig(ns.uniqueShortId());
    final IngestionPipeline dbtHttp = createDbtHttpSslPipeline(ns, sslConfig);
    final String s3Secret = "dbt-s3-secret-" + ns.uniqueShortId();
    final IngestionPipeline dbtS3 = createDbtPipelineWithSecret(ns, s3Secret);

    for (IngestionPipeline pipeline : List.of(suite, dbtHttp, dbtS3)) {
      putBackAsRead(pipeline.getId(), readMasked(pipeline.getId()).getSourceConfig());
    }

    assertTrue(botPipelineJson(suite.getId()).contains(password), "test suite password kept");
    assertEquals(sslConfig, botDbtSslConfig(dbtHttp.getId()));
    assertTrue(botPipelineJson(dbtS3.getId()).contains(s3Secret), "dbt S3 secret kept");
    assertEquals(PUT_BACK_DESCRIPTION, readMasked(dbtS3.getId()).getDescription());
  }

  /** A PUT sending a mask where nothing is stored is refused rather than storing the mask. */
  @Test
  void test_putOfAMaskWithNoStoredSecretIsRefused(final TestNamespace ns) {
    final IngestionPipeline suite =
        createEntity(
            testSuitePipelineRequest(
                ns, mysqlTestSuiteConfig("suite-password-" + ns.uniqueShortId())));
    final TestSuitePipeline renamed =
        JsonUtils.convertValue(
            readMasked(suite.getId()).getSourceConfig().getConfig(), TestSuitePipeline.class);
    renamed.getServiceConnections().getFirst().setServiceName("suite_mysql_renamed");

    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> putBackAsRead(suite.getId(), new SourceConfig().withConfig(renamed)));
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertTrue(
        refused.getMessage().contains("is masked but has no stored value to keep"),
        refused.getMessage());
  }

  private static IngestionPipeline readMasked(final UUID pipelineId) {
    return SdkClients.adminClient().ingestionPipelines().get(pipelineId);
  }

  private static void putBackAsRead(final UUID pipelineId, final SourceConfig sourceConfig) {
    final IngestionPipeline masked = readMasked(pipelineId);
    final CreateIngestionPipeline putRequest =
        new CreateIngestionPipeline()
            .withName(masked.getName())
            .withPipelineType(masked.getPipelineType())
            .withDescription(PUT_BACK_DESCRIPTION)
            .withService(
                new EntityReference()
                    .withId(masked.getService().getId())
                    .withType(masked.getService().getType()))
            .withSourceConfig(sourceConfig)
            .withAirflowConfig(masked.getAirflowConfig());
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, INGESTION_PIPELINES_PATH, putRequest, IngestionPipeline.class);
  }

  private static String botPipelineJson(final UUID pipelineId) {
    return SdkClients.ingestionBotClient()
        .getHttpClient()
        .executeForString(HttpMethod.GET, INGESTION_PIPELINES_PATH + "/" + pipelineId, null);
  }

  private IngestionPipeline createDbtPipelineWithSecret(TestNamespace ns, String secret) {
    return createEntity(dbtS3Request(ns, "dbt_conditional_credentials", secret));
  }

  private CreateIngestionPipeline dbtS3Request(TestNamespace ns, String name, String secret) {
    assertTrue(Fernet.getInstance().isKeyDefined(), "The test server must encrypt secrets at rest");
    AWSCredentials credentials =
        new AWSCredentials()
            .withAwsAccessKeyId("dbt-conditional-access-key")
            .withAwsSecretAccessKey(secret)
            .withAwsRegion("us-east-1");
    DbtPipeline dbt =
        new DbtPipeline().withDbtConfigSource(new DbtS3Config().withDbtSecurityConfig(credentials));
    return createMinimalRequest(ns)
        .withName(ns.prefix(name))
        .withPipelineType(PipelineType.DBT)
        .withSourceConfig(new SourceConfig().withConfig(dbt));
  }

  private static ArrayNode descriptionPatch(String description) {
    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.addObject().put("op", "replace").put("path", "/description").put("value", description);
    return patch;
  }

  private static String storedPipelineJson(UUID id) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT json FROM ingestion_pipeline_entity WHERE id = :id")
                    .bind("id", id.toString())
                    .mapTo(String.class)
                    .one());
  }

  private static String storedPipelineVersionJson(UUID id, Double version) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT json FROM entity_extension WHERE id = :id AND extension = :extension")
                    .bind("id", id.toString())
                    .bind(
                        "extension",
                        EntityUtil.getVersionExtension(Entity.INGESTION_PIPELINE, version))
                    .mapTo(String.class)
                    .one());
  }

  private static String dbtSecret(String json) {
    return JsonUtils.readTree(json)
        .at("/sourceConfig/config/dbtConfigSource/dbtSecurityConfig/awsSecretAccessKey")
        .asText();
  }

  private static void assertDbtSecretEncrypted(String json, String secret) {
    assertFalse(json.contains(secret), "Persisted pipeline must not contain plaintext credentials");
    String storedSecret = dbtSecret(json);
    assertTrue(Fernet.isTokenized(storedSecret), "Stored dbt credential must be Fernet ciphertext");
    assertEquals(secret, Fernet.getInstance().decrypt(storedSecret));
  }

  private static void assertDbtSecretMasked(String json, String secret) {
    assertFalse(json.contains(secret), "API response must not contain plaintext credentials");
    assertFalse(json.contains(Fernet.FERNET_PREFIX), "API response must not contain ciphertext");
    assertTrue(
        json.contains(PasswordEntityMasker.PASSWORD_MASK), "API response must mask the credential");
  }

  private static void assertPipelineReadsMaskSecrets(
      OpenMetadataClient user,
      IngestionPipeline original,
      IngestionPipeline patched,
      String secret) {
    UUID id = original.getId();
    EntityHistory versions = user.ingestionPipelines().getVersionList(id);
    assertEquals(2, versions.getVersions().size());
    assertDbtSecretMasked(JsonUtils.pojoToJson(versions), secret);
    assertDbtSecretMasked(JsonUtils.pojoToJson(user.ingestionPipelines().get(id)), secret);
    for (Double version : List.of(original.getVersion(), patched.getVersion())) {
      assertDbtSecretMasked(
          JsonUtils.pojoToJson(user.ingestionPipelines().getVersion(id, version)), secret);
    }
  }

  private static void assertFollowerResponsesMaskSecrets(
      OpenMetadataClient user, UUID pipelineId, String secret) {
    UUID userId = user.users().getByName("test").getId();
    String path = "/v1/services/ingestionPipelines/" + pipelineId + "/followers";
    assertDbtSecretMasked(
        user.getHttpClient().executeForString(HttpMethod.PUT, path, userId), secret);
    assertDbtSecretMasked(
        user.getHttpClient().executeForString(HttpMethod.DELETE, path + "/" + userId, null),
        secret);
  }

  @Test
  void test_listPipelinesByProvider(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline automationRequest =
        new CreateIngestionPipeline()
            .withName(ns.prefix("automation_pipeline"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE))
            .withProvider(ProviderType.AUTOMATION);

    IngestionPipeline automationPipeline = createEntity(automationRequest);

    CreateIngestionPipeline userRequest =
        new CreateIngestionPipeline()
            .withName(ns.prefix("user_pipeline"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE))
            .withProvider(ProviderType.USER);

    IngestionPipeline userPipeline = createEntity(userRequest);

    // Use cleaner API with service filter for test isolation
    ListParams automationParams =
        new ListParams()
            .withService(service.getFullyQualifiedName())
            .withProvider(ProviderType.AUTOMATION.value());

    ListResponse<IngestionPipeline> result = listEntities(automationParams);
    assertTrue(
        result.getData().stream().anyMatch(p -> p.getId().equals(automationPipeline.getId())),
        "Automation pipeline should be found with provider filter");

    ListParams userParams =
        new ListParams()
            .withService(service.getFullyQualifiedName())
            .withProvider(ProviderType.USER.value());

    result = listEntities(userParams);
    assertTrue(
        result.getData().stream().anyMatch(p -> p.getId().equals(userPipeline.getId())),
        "User pipeline should be found with provider filter");

    // Test with multiple filters
    ListParams multiParams =
        new ListParams()
            .withService(service.getFullyQualifiedName())
            .withProvider(ProviderType.AUTOMATION.value())
            .withServiceType("databaseService")
            .withPipelineType("metadata");

    result = listEntities(multiParams);
    assertTrue(
        result.getData().stream().anyMatch(p -> p.getId().equals(automationPipeline.getId())),
        "Automation pipeline should be found with multiple filters");
  }

  // ===================================================================
  // SECURITY TESTS - JWT Token Exposure Prevention
  // ===================================================================

  @Test
  void get_ingestionPipeline_doesNotExposeJwtToken_security(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("security_get_test"))
            .withDescription("Security test pipeline")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline created = createEntity(request);

    IngestionPipeline fetched = getEntity(created.getId().toString());
    assertNull(
        fetched.getOpenMetadataServerConnection(),
        "SECURITY: GET by ID must NOT return openMetadataServerConnection to prevent JWT token exposure");

    IngestionPipeline fetchedByName = getEntityByName(created.getFullyQualifiedName());
    assertNull(
        fetchedByName.getOpenMetadataServerConnection(),
        "SECURITY: GET by name must NOT return openMetadataServerConnection to prevent JWT token exposure");
  }

  @Test
  void list_ingestionPipelines_doesNotExposeJwtToken_security(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request1 =
        new CreateIngestionPipeline()
            .withName(ns.prefix("security_list_1"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    CreateIngestionPipeline request2 =
        new CreateIngestionPipeline()
            .withName(ns.prefix("security_list_2"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    createEntity(request1);
    createEntity(request2);

    ListParams params = new ListParams().withService(service.getFullyQualifiedName());
    ListResponse<IngestionPipeline> pipelines = listEntities(params);

    for (IngestionPipeline pipeline : pipelines.getData()) {
      assertNull(
          pipeline.getOpenMetadataServerConnection(),
          String.format(
              "SECURITY: LIST must NOT return openMetadataServerConnection for pipeline [%s]",
              pipeline.getName()));
    }
  }

  @Test
  void get_ingestionPipelineVersion_doesNotExposeJwtToken_security(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("security_version_test"))
            .withDescription("Security test for versions")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline created = createEntity(request);

    created.setDescription("Updated description for version test");
    patchEntity(created.getId().toString(), created);

    IngestionPipeline version = getVersion(created.getId(), created.getVersion());
    assertNull(
        version.getOpenMetadataServerConnection(),
        "SECURITY: GET version must NOT return openMetadataServerConnection");
  }

  @Test
  void bot_canAccessPipeline_butApiDoesNotExposeJwt_security(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("security_bot_test"))
            .withDescription("Security test for bot access")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline created = createEntity(request);

    IngestionPipeline fetchedByBot =
        SdkClients.ingestionBotClient().ingestionPipelines().get(created.getId().toString());
    assertNull(
        fetchedByBot.getOpenMetadataServerConnection(),
        "SECURITY: Even bot users must NOT see openMetadataServerConnection via GET API. "
            + "JWT should only be passed to pipeline service during deploy.");
  }

  @Test
  void put_ingestionPipeline_doesNotExposeJwtToken_security(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("security_put_test"))
            .withDescription("Security test for PUT")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline created = createEntity(request);

    created.setDescription("Updated description for security test");
    IngestionPipeline updated = patchEntity(created.getId().toString(), created);
    assertNull(
        updated.getOpenMetadataServerConnection(),
        "SECURITY: PUT response must NOT return openMetadataServerConnection");
  }

  @Test
  void create_ingestionPipeline_doesNotExposeJwtToken_security(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("security_create_test"))
            .withDescription("Security test for CREATE")
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline created = createEntity(request);
    assertNull(
        created.getOpenMetadataServerConnection(),
        "SECURITY: CREATE response must NOT return openMetadataServerConnection");
  }

  @Test
  void validate_listIngestionPipelines_openApiSchema_returnsArrayType() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    @SuppressWarnings("unchecked")
    Map<String, Object> openApiSpec =
        client.getHttpClient().execute(HttpMethod.GET, "/swagger.json", null, Map.class);

    assertNotNull(openApiSpec, "OpenAPI spec should be accessible");

    @SuppressWarnings("unchecked")
    Map<String, Object> paths = (Map<String, Object>) openApiSpec.get("paths");
    assertNotNull(paths, "OpenAPI spec should contain paths");

    @SuppressWarnings("unchecked")
    Map<String, Object> ingestionPipelinesPath =
        (Map<String, Object>) paths.get("/v1/services/ingestionPipelines");
    assertNotNull(ingestionPipelinesPath, "Should have /v1/services/ingestionPipelines path");

    @SuppressWarnings("unchecked")
    Map<String, Object> getOperation = (Map<String, Object>) ingestionPipelinesPath.get("get");
    assertNotNull(getOperation, "Should have GET operation for list endpoint");

    @SuppressWarnings("unchecked")
    Map<String, Object> responses = (Map<String, Object>) getOperation.get("responses");
    @SuppressWarnings("unchecked")
    Map<String, Object> response200 = (Map<String, Object>) responses.get("200");
    @SuppressWarnings("unchecked")
    Map<String, Object> content = (Map<String, Object>) response200.get("content");
    @SuppressWarnings("unchecked")
    Map<String, Object> jsonContent = (Map<String, Object>) content.get("application/json");
    @SuppressWarnings("unchecked")
    Map<String, Object> schema = (Map<String, Object>) jsonContent.get("schema");

    String schemaRef = (String) schema.get("$ref");
    assertNotNull(schemaRef, "List endpoint should have schema reference");
    assertTrue(
        schemaRef.contains("IngestionPipelineList"),
        "List endpoint schema should reference IngestionPipelineList (ResultList), not single IngestionPipeline. "
            + "Actual: "
            + schemaRef
            + ". This is critical for generated Java client to return proper list with pagination.");
  }

  @Test
  void validate_listPipelineStatuses_openApiSchema_returnsArrayType() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    @SuppressWarnings("unchecked")
    Map<String, Object> openApiSpec =
        client.getHttpClient().execute(HttpMethod.GET, "/swagger.json", null, Map.class);

    @SuppressWarnings("unchecked")
    Map<String, Object> paths = (Map<String, Object>) openApiSpec.get("paths");

    @SuppressWarnings("unchecked")
    Map<String, Object> statusPath =
        (Map<String, Object>) paths.get("/v1/services/ingestionPipelines/{fqn}/pipelineStatus");
    assertNotNull(statusPath, "Should have pipelineStatus path");

    @SuppressWarnings("unchecked")
    Map<String, Object> getOperation = (Map<String, Object>) statusPath.get("get");
    assertNotNull(getOperation, "Should have GET operation for list pipeline statuses");

    @SuppressWarnings("unchecked")
    Map<String, Object> responses = (Map<String, Object>) getOperation.get("responses");
    @SuppressWarnings("unchecked")
    Map<String, Object> response200 = (Map<String, Object>) responses.get("200");
    @SuppressWarnings("unchecked")
    Map<String, Object> content = (Map<String, Object>) response200.get("content");
    @SuppressWarnings("unchecked")
    Map<String, Object> jsonContent = (Map<String, Object>) content.get("application/json");
    @SuppressWarnings("unchecked")
    Map<String, Object> schema = (Map<String, Object>) jsonContent.get("schema");

    String schemaRef = (String) schema.get("$ref");
    assertNotNull(schemaRef, "List pipeline statuses endpoint should have schema reference");
    assertTrue(
        schemaRef.contains("PipelineStatusList"),
        "List pipeline statuses schema should reference PipelineStatusList, not single IngestionPipeline. "
            + "Actual: "
            + schemaRef);
  }

  @Test
  void validate_getPipelineStatus_openApiSchema_returnsSingleStatus() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    @SuppressWarnings("unchecked")
    Map<String, Object> openApiSpec =
        client.getHttpClient().execute(HttpMethod.GET, "/swagger.json", null, Map.class);

    @SuppressWarnings("unchecked")
    Map<String, Object> paths = (Map<String, Object>) openApiSpec.get("paths");

    @SuppressWarnings("unchecked")
    Map<String, Object> statusByIdPath =
        (Map<String, Object>)
            paths.get("/v1/services/ingestionPipelines/{fqn}/pipelineStatus/{id}");
    assertNotNull(statusByIdPath, "Should have pipelineStatus/{id} path");

    @SuppressWarnings("unchecked")
    Map<String, Object> getOperation = (Map<String, Object>) statusByIdPath.get("get");
    assertNotNull(getOperation, "Should have GET operation for single pipeline status");

    @SuppressWarnings("unchecked")
    Map<String, Object> responses = (Map<String, Object>) getOperation.get("responses");
    @SuppressWarnings("unchecked")
    Map<String, Object> response200 = (Map<String, Object>) responses.get("200");
    @SuppressWarnings("unchecked")
    Map<String, Object> content = (Map<String, Object>) response200.get("content");
    @SuppressWarnings("unchecked")
    Map<String, Object> jsonContent = (Map<String, Object>) content.get("application/json");
    @SuppressWarnings("unchecked")
    Map<String, Object> schema = (Map<String, Object>) jsonContent.get("schema");

    String schemaRef = (String) schema.get("$ref");
    assertNotNull(schemaRef, "Get single pipeline status should have schema reference");
    assertTrue(
        schemaRef.contains("PipelineStatus") && !schemaRef.contains("PipelineStatusList"),
        "Get single pipeline status should reference PipelineStatus (not IngestionPipeline or List). "
            + "Actual: "
            + schemaRef);
  }

  @Test
  void test_listIngestionPipelines_returnsPaginatedList(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    int pipelineCount = 5;
    List<UUID> createdIds = new ArrayList<>();

    for (int i = 0; i < pipelineCount; i++) {
      CreateIngestionPipeline request =
          new CreateIngestionPipeline()
              .withName(ns.prefix("pagination_pipeline_" + i))
              .withPipelineType(PipelineType.METADATA)
              .withService(service.getEntityReference())
              .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
              .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

      IngestionPipeline pipeline = createEntity(request);
      createdIds.add(pipeline.getId());
    }

    ListParams params = new ListParams();
    params.setLimit(2);
    params.setService(service.getFullyQualifiedName());

    ListResponse<IngestionPipeline> result = listEntities(params);

    assertNotNull(result, "List response should not be null");
    assertNotNull(result.getData(), "List response data should not be null");
    assertNotNull(result.getPaging(), "Paging information should be present");

    assertTrue(
        result.getData().size() <= 2,
        "Page size should respect limit of 2, got: " + result.getData().size());

    assertNotNull(
        result.getPaging().getAfter(),
        "Should have 'after' cursor for pagination when more items exist");

    assertNull(result.getPaging().getBefore(), "First page should not have 'before' cursor");

    int totalSeen = result.getData().size();
    String afterCursor = result.getPaging().getAfter();

    while (afterCursor != null) {
      params.setAfter(afterCursor);
      result = listEntities(params);
      totalSeen += result.getData().size();
      afterCursor = result.getPaging().getAfter();
    }

    assertEquals(
        pipelineCount,
        totalSeen,
        "Should find all " + pipelineCount + " created pipelines through pagination");
  }

  @Test
  void test_listPipelineStatuses_returnsPaginatedList(TestNamespace ns)
      throws OpenMetadataException {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    DatabaseServiceMetadataPipeline metadataPipeline =
        new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("status_pagination_test"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(metadataPipeline))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);
    OpenMetadataClient client = SdkClients.adminClient();
    String statusPath =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";

    int statusCount = 5;
    List<String> createdRunIds = new ArrayList<>();
    long baseTimestamp = System.currentTimeMillis();

    for (int i = 0; i < statusCount; i++) {
      String runId = UUID.randomUUID().toString();
      createdRunIds.add(runId);

      PipelineStatus status =
          new PipelineStatus()
              .withPipelineState(PipelineStatusType.SUCCESS)
              .withRunId(runId)
              .withTimestamp(baseTimestamp + (i * 1000));

      client.getHttpClient().execute(HttpMethod.PUT, statusPath, status, PipelineStatus.class);
    }

    long startTs = baseTimestamp - 1000;
    long endTs = baseTimestamp + (statusCount * 1000) + 1000;

    String listStatusPath =
        "/v1/services/ingestionPipelines/"
            + pipeline.getFullyQualifiedName()
            + "/pipelineStatus?startTs="
            + startTs
            + "&endTs="
            + endTs;

    @SuppressWarnings("unchecked")
    Map<String, Object> response =
        client.getHttpClient().execute(HttpMethod.GET, listStatusPath, null, Map.class);

    assertNotNull(response, "Pipeline status list response should not be null");
    assertTrue(
        response.containsKey("data"),
        "Response should contain 'data' array indicating ResultList structure");
    assertTrue(
        response.containsKey("paging"),
        "Response should contain 'paging' object for pagination support");

    @SuppressWarnings("unchecked")
    List<Object> data = (List<Object>) response.get("data");
    assertNotNull(data, "Data array should not be null");
    assertEquals(statusCount, data.size(), "Should return all " + statusCount + " status records");
  }

  @Test
  void get_ingestionLogs_acceptsIdOrFqn(TestNamespace ns) throws Exception {
    // The log endpoints accept either the pipeline Id (UUID) or its fullyQualifiedName. Create a
    // pipeline, then confirm both forms resolve to the same pipeline (not 404) while unknown
    // identifiers 404 — exercising the id-vs-fqn dispatch through the real endpoint.
    IngestionPipeline pipeline = createEntity(createMinimalRequest(ns));

    int byId = logsLastStatus(pipeline.getId().toString());
    int byFqn = logsLastStatus(pipeline.getFullyQualifiedName());
    assertNotEquals(404, byId, "a real Id must resolve the pipeline (not 404)");
    assertNotEquals(404, byFqn, "a real fqn must resolve the pipeline (not 404)");
    assertEquals(byId, byFqn, "Id and fqn must resolve to the same pipeline");

    assertEquals(404, logsLastStatus(UUID.randomUUID().toString()), "an unknown Id must 404");
    assertEquals(
        404, logsLastStatus(ns.prefix("missing") + ".no_such_pipeline"), "an unknown fqn must 404");

    // The download endpoint takes the same id-or-fqn path segment.
    assertNotEquals(
        404,
        logsLastDownloadStatus(pipeline.getFullyQualifiedName()),
        "download by fqn must resolve the pipeline (not 404)");
    assertEquals(
        404,
        logsLastDownloadStatus(ns.prefix("missing") + ".no_such_pipeline"),
        "download by unknown fqn must 404");
  }

  private static int logsLastStatus(String idOrFqn) throws Exception {
    return logEndpointStatus(
        "/v1/services/ingestionPipelines/logs/" + encodeSegment(idOrFqn) + "/last");
  }

  private static int logsLastDownloadStatus(String idOrFqn) throws Exception {
    return logEndpointStatus(
        "/v1/services/ingestionPipelines/logs/" + encodeSegment(idOrFqn) + "/last/download");
  }

  private static int logEndpointStatus(String path) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build();
    return HttpClient.newHttpClient()
        .send(request, HttpResponse.BodyHandlers.ofString())
        .statusCode();
  }

  private static HttpResponse<String> sendRawRequest(
      String method, String path, Object body, String contentType) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", contentType)
            .timeout(Duration.ofSeconds(30))
            .method(method, HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(body)))
            .build();
    return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> requestWithoutSourceConfigType(
      CreateIngestionPipeline request) {
    Map<String, Object> payload = JsonUtils.getMap(request);
    Map<String, Object> sourceConfig = (Map<String, Object>) payload.get("sourceConfig");
    Map<String, Object> config = (Map<String, Object>) sourceConfig.get("config");
    config.remove("type");
    return payload;
  }

  private CreateIngestionPipeline createAutoClassificationRequest(
      TestNamespace ns, String name, String spacyModel) {
    return createAutoClassificationRequest(ns, name, null, spacyModel);
  }

  private CreateIngestionPipeline createAutoClassificationRequest(
      TestNamespace ns,
      String name,
      ClassificationLanguage classificationLanguage,
      String spacyModel) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return createAutoClassificationRequest(
        service.getEntityReference(), name, classificationLanguage, spacyModel);
  }

  private CreateIngestionPipeline createAutoClassificationRequest(
      EntityReference serviceRef,
      String name,
      ClassificationLanguage classificationLanguage,
      String spacyModel) {
    DatabaseServiceAutoClassificationPipeline config =
        new DatabaseServiceAutoClassificationPipeline();
    if (classificationLanguage != null) {
      config.withClassificationLanguage(classificationLanguage);
    }
    if (spacyModel != null) {
      config.withSpacyModel(spacyModel);
    }
    return new CreateIngestionPipeline()
        .withName(name)
        .withDescription("Auto classification pipeline for spacyModel IT")
        .withPipelineType(PipelineType.AUTO_CLASSIFICATION)
        .withService(serviceRef)
        .withSourceConfig(new SourceConfig().withConfig(config))
        .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> requestWithSourceConfigSpacyModel(
      CreateIngestionPipeline request, Object spacyModel) {
    Map<String, Object> payload = JsonUtils.getMap(request);
    Map<String, Object> sourceConfig = (Map<String, Object>) payload.get("sourceConfig");
    Map<String, Object> config =
        new LinkedHashMap<>((Map<String, Object>) sourceConfig.get("config"));
    config.put("spacyModel", spacyModel);
    sourceConfig.put("config", config);
    return payload;
  }

  private static JsonNode sourceConfigNodeFromBody(String body) {
    return JsonUtils.readTree(body).path("sourceConfig").path("config");
  }

  private JsonNode storedSourceConfigNode(UUID pipelineId) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    SdkClients.getServerUrl()
                        + IngestionPipelineResource.COLLECTION_PATH
                        + pipelineId))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build();
    HttpResponse<String> response =
        HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode());
    return sourceConfigNodeFromBody(response.body());
  }

  private void assertStoredSourceConfigType(UUID pipelineId, String expectedType) {
    IngestionPipeline stored = getEntity(pipelineId.toString());
    assertEquals(expectedType, JsonUtils.getMap(stored.getSourceConfig().getConfig()).get("type"));
  }

  private static String encodeSegment(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /**
   * A run the orchestrator accepts but never starts leaves a `queued` status behind that no worker
   * will ever supersede, so it is hidden once older than `queuedStatusTimeoutSeconds`. That cutoff
   * has to hold for the `pipelineStatuses` entity field too, not just the pipelineStatus endpoint —
   * the Agents page reads the field, and shows the newest entry as the pipeline's current state.
   */
  @Test
  void test_staleQueuedStatusIsHiddenFromThePipelineStatusesField(final TestNamespace ns) {
    // Dedicated service keeps the service-scoped limit=100 list query isolated from sibling tests.
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    final IngestionPipeline pipeline =
        createEntity(
            createRequest(ns.prefix("staleQueued"), ns).withService(service.getEntityReference()));
    String fqn = pipeline.getFullyQualifiedName();
    String serviceFqn = pipeline.getService().getFullyQualifiedName();
    long twoHoursAgo = System.currentTimeMillis() - Duration.ofHours(2).toMillis();
    long ninetyMinutesAgo = System.currentTimeMillis() - Duration.ofMinutes(90).toMillis();

    addStatus(fqn, "stale-queued-run", PipelineStatusType.QUEUED, twoHoursAgo);
    addStatus(fqn, "finished-run", PipelineStatusType.SUCCESS, ninetyMinutesAgo);

    assertEquals(
        List.of("finished-run"),
        runIdsOf(
            get(
                    "/v1/services/ingestionPipelines/" + encodeSegment(fqn) + "/pipelineStatus",
                    PipelineStatusList.class)
                .getData()),
        "pipelineStatus endpoint must hide the stale queued run");

    // setFields path: single entity read with the field requested
    assertEquals(
        List.of("finished-run"),
        runIdsOf(
            get(
                    "/v1/services/ingestionPipelines/name/"
                        + encodeSegment(fqn)
                        + "?fields=pipelineStatuses",
                    IngestionPipeline.class)
                .getPipelineStatuses()),
        "pipelineStatuses field must hide it too, or the Agents page shows Queued forever");

    // setFieldsInBulk path: the list call the Agents page actually makes
    IngestionPipeline fromList =
        get(
                "/v1/services/ingestionPipelines?limit=100&fields=pipelineStatuses&service="
                    + encodeSegment(serviceFqn),
                IngestionPipelineList.class)
            .getData()
            .stream()
            .filter(p -> fqn.equals(p.getFullyQualifiedName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("pipeline missing from the list response"));
    assertEquals(
        List.of("finished-run"),
        runIdsOf(fromList.getPipelineStatuses()),
        "the bulk field fetch must apply the same cutoff as the single-entity read");
  }

  private static List<String> runIdsOf(List<PipelineStatus> statuses) {
    return statuses == null ? List.of() : statuses.stream().map(PipelineStatus::getRunId).toList();
  }

  private static <T> T get(String path, Class<T> type) {
    return SdkClients.adminClient().getHttpClient().execute(HttpMethod.GET, path, null, type);
  }

  private void addStatus(String fqn, String runId, PipelineStatusType state, long timestamp) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/services/ingestionPipelines/" + encodeSegment(fqn) + "/pipelineStatus",
            new PipelineStatus()
                .withRunId(runId)
                .withPipelineState(state)
                .withStartDate(timestamp)
                .withTimestamp(timestamp),
            IngestionPipeline.class);
  }

  static class PipelineStatusList extends ResultList<PipelineStatus> {}

  static class IngestionPipelineList extends ResultList<IngestionPipeline> {}

  /**
   * Creating an application pipeline reads the app type off `appConfig` to pick a specific create
   * permission. With no `appConfig` there is no type to read, and that used to escape as a 500
   * before authorization even ran instead of falling back to the generic create permission.
   */
  @Test
  void test_createApplicationPipelineWithoutAppConfig(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);

    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(ns.prefix("appNoConfig"))
            .withPipelineType(PipelineType.APPLICATION)
            .withService(service.getEntityReference())
            .withSourceConfig(new SourceConfig().withConfig(new ApplicationPipeline()))
            .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));

    IngestionPipeline pipeline = createEntity(request);

    assertNotNull(pipeline.getId());
    assertEquals(PipelineType.APPLICATION, pipeline.getPipelineType());
  }

  /**
   * An application pipeline's {@code appConfig} and {@code appPrivateConfig} reach the bot that runs
   * it and no one else: a viewer and an administrator read the pipeline, its list and its versions
   * without them.
   */
  @Test
  void test_applicationConfigIsReturnedOnlyToBots(TestNamespace ns) {
    String secret = "exporter-key-" + ns.uniqueShortId();
    String privateSecret = "exporter-private-" + ns.uniqueShortId();
    IngestionPipeline pipeline = createExporterShapedPipeline(ns, secret, privateSecret);
    SdkClients.adminClient()
        .ingestionPipelines()
        .patch(pipeline.getId(), replace("/description", "Second version"));

    for (OpenMetadataClient reader :
        List.of(SdkClients.testUserClient(), SdkClients.adminClient())) {
      for (String json : applicationPipelineReads(reader, pipeline)) {
        assertNoApplicationConfig(json, secret, privateSecret);
      }
    }
    for (String json : applicationPipelineReads(SdkClients.ingestionBotClient(), pipeline)) {
      assertTrue(json.contains(secret) && json.contains(privateSecret), json);
    }
  }

  /**
   * Delete, restore and the status writes answer with the pipeline too, and leave out its
   * application configuration for anyone but a bot. So do the change events they record, also when
   * the writer is the bot that reports the app's runs.
   */
  @Test
  void test_writeResponsesLeaveOutApplicationConfig(TestNamespace ns) {
    String secret = "exporter-key-" + ns.uniqueShortId();
    String privateSecret = "exporter-private-" + ns.uniqueShortId();
    IngestionPipeline pipeline = createExporterShapedPipeline(ns, secret, privateSecret);
    String path = INGESTION_PIPELINES_PATH + "/" + pipeline.getId();
    String byName = INGESTION_PIPELINES_PATH + "/name/" + pipeline.getFullyQualifiedName();
    String status =
        INGESTION_PIPELINES_PATH + "/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";
    String restore = INGESTION_PIPELINES_PATH + "/restore";
    RestoreEntity restoreBody = new RestoreEntity().withId(pipeline.getId());

    List<String> responses = new ArrayList<>();
    responses.add(asAdmin(HttpMethod.DELETE, path, null));
    responses.add(asAdmin(HttpMethod.PUT, restore, restoreBody));
    responses.add(asAdmin(HttpMethod.DELETE, byName, null));
    responses.add(asAdmin(HttpMethod.PUT, restore, restoreBody));
    responses.add(asAdmin(HttpMethod.PUT, status, runningStatus()));
    responses.add(asAdmin(HttpMethod.DELETE, path + "/pipelineStatus", null));
    String asBot =
        SdkClients.ingestionBotClient()
            .getHttpClient()
            .executeForString(HttpMethod.PUT, status, runningStatus());
    responses.add(asAdmin(HttpMethod.DELETE, path + "?force=true&hardDelete=true", null));

    for (String response : responses) {
      assertNoApplicationConfig(response, secret, privateSecret);
    }
    assertTrue(asBot.contains(secret) && asBot.contains(privateSecret), asBot);
    List<String> events = recordedChangeEvents(pipeline.getId());
    assertTrue(events.size() > 1, "the writes above record change events");
    for (String event : events) {
      assertNoApplicationConfig(event, secret, privateSecret);
    }
  }

  private static String asAdmin(HttpMethod method, String path, Object body) {
    return SdkClients.adminClient().getHttpClient().executeForString(method, path, body);
  }

  private static PipelineStatus runningStatus() {
    return new PipelineStatus()
        .withRunId(UUID.randomUUID().toString())
        .withPipelineState(PipelineStatusType.RUNNING)
        .withStartDate(System.currentTimeMillis())
        .withTimestamp(System.currentTimeMillis());
  }

  private static List<String> recordedChangeEvents(UUID pipelineId) {
    String sql =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL
            ? "SELECT CAST(json AS CHAR) FROM change_event WHERE json ->> '$.entityId' = :id"
            : "SELECT json::text FROM change_event WHERE json ->> 'entityId' = :id";
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(sql)
                    .bind("id", pipelineId.toString())
                    .mapTo(String.class)
                    .list());
  }

  /** A PUT of an application pipeline as a person reads it keeps the stored configuration. */
  @Test
  void test_putOfAnApplicationPipelineReadWithoutItsConfigKeepsIt(TestNamespace ns) {
    String secret = "exporter-key-" + ns.uniqueShortId();
    String privateSecret = "exporter-private-" + ns.uniqueShortId();
    IngestionPipeline pipeline = createExporterShapedPipeline(ns, secret, privateSecret);

    putBackAsRead(pipeline.getId(), readMasked(pipeline.getId()).getSourceConfig());

    String asBot = botPipelineJson(pipeline.getId());
    assertTrue(asBot.contains(secret) && asBot.contains(privateSecret), asBot);
    assertEquals(PUT_BACK_DESCRIPTION, readMasked(pipeline.getId()).getDescription());
  }

  /**
   * What an administrator and an editor do to an application pipeline as they read it, without its
   * configuration: patch its description, schedule, enabled flag and owners as a diff of the read,
   * and PUT it back. Each caller edits a pipeline of its own; each edit is saved, and the stored
   * configuration stays as it was.
   */
  @Test
  void test_editsOfAnApplicationPipelineAsReadKeepItsConfig(TestNamespace ns) {
    String secret = "exporter-key-" + ns.uniqueShortId();
    String privateSecret = "exporter-private-" + ns.uniqueShortId();
    User editor = pipelineEditor(ns);
    OpenMetadataClient editorClient =
        SdkClients.createClient(editor.getEmail(), editor.getEmail(), new String[] {});

    User otherOwner =
        ns.trackRoot(
            Entity.USER,
            SdkClients.adminClient()
                .users()
                .create(
                    new CreateUser()
                        .withName(ns.shortPrefix("pipelineOwner"))
                        .withEmail(ns.shortPrefix("pipelineOwner") + "@example.com")));
    List<PipelineEdit> edits =
        List.of(
            new PipelineEdit("editedByAdmin", SdkClients.adminClient(), "0 3 * * *", editor),
            new PipelineEdit("editedByEditor", editorClient, "0 4 * * *", otherOwner));

    for (PipelineEdit edit : edits) {
      IngestionPipeline pipeline =
          SdkClients.ingestionBotClient()
              .ingestionPipelines()
              .create(exporterShapedRequest(ns, edit.name(), secret, privateSecret));
      IngestionPipeline read =
          edit.client().ingestionPipelines().get(pipeline.getId().toString(), "owners");
      IngestionPipeline edited = JsonUtils.deepCopy(read, IngestionPipeline.class);
      String description = "Patched to " + edit.schedule();
      boolean enabled = !Boolean.TRUE.equals(read.getEnabled());
      edited.setDescription(description);
      edited.getAirflowConfig().setScheduleInterval(edit.schedule());
      edited.setEnabled(enabled);
      edited.setOwners(List.of(edit.owner().getEntityReference()));
      edit.client()
          .ingestionPipelines()
          .patch(
              pipeline.getId(),
              JsonUtils.readTree(JsonUtils.getJsonPatch(read, edited).toJsonArray().toString()));

      IngestionPipeline patched =
          SdkClients.adminClient().ingestionPipelines().get(pipeline.getId().toString(), "owners");
      assertEquals(description, patched.getDescription());
      assertEquals(edit.schedule(), patched.getAirflowConfig().getScheduleInterval());
      assertEquals(enabled, patched.getEnabled());
      assertEquals(
          List.of(edit.owner().getId()),
          patched.getOwners().stream().map(EntityReference::getId).toList());
      assertApplicationConfigKept(pipeline.getId(), secret, privateSecret);

      putAsRead(edit.client(), edit.client().ingestionPipelines().get(pipeline.getId()));
      assertEquals(PUT_BACK_DESCRIPTION, readMasked(pipeline.getId()).getDescription());
      assertApplicationConfigKept(pipeline.getId(), secret, privateSecret);
    }
  }

  private record PipelineEdit(
      String name, OpenMetadataClient client, String schedule, User owner) {}

  private static void assertApplicationConfigKept(
      UUID pipelineId, String secret, String privateSecret) {
    String asBot = botPipelineJson(pipelineId);
    assertTrue(asBot.contains(secret) && asBot.contains(privateSecret), asBot);
  }

  private static void putAsRead(OpenMetadataClient client, IngestionPipeline read) {
    CreateIngestionPipeline putRequest =
        new CreateIngestionPipeline()
            .withName(read.getName())
            .withPipelineType(read.getPipelineType())
            .withDescription(PUT_BACK_DESCRIPTION)
            .withService(
                new EntityReference()
                    .withId(read.getService().getId())
                    .withType(read.getService().getType()))
            .withSourceConfig(read.getSourceConfig())
            .withAirflowConfig(read.getAirflowConfig());
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, INGESTION_PIPELINES_PATH, putRequest, IngestionPipeline.class);
  }

  /**
   * Every endpoint that answers with a pipeline shows its secrets masked to a person and to an
   * administrator, and in plain text to a bot; none of them carries ciphertext.
   */
  @Test
  void test_everyPipelineResponseShowsSecretsByCaller(TestNamespace ns) {
    User person = pipelineUser(ns, "pipelineOperator", List.of(MetadataOperation.ALL));
    List<PipelineCaller> callers =
        List.of(
            new PipelineCaller(
                "person",
                SdkClients.createClient(person.getEmail(), person.getEmail(), new String[] {}),
                person.getId(),
                false),
            new PipelineCaller("admin", SdkClients.adminClient(), userId("admin"), false),
            new PipelineCaller(
                "bot", SdkClients.ingestionBotClient(), userId("ingestion-bot"), true));

    for (PipelineCaller caller : callers) {
      String secret = "dbt-caller-secret-" + caller.name() + "-" + ns.uniqueShortId();
      for (String response : pipelineResponses(ns, caller, secret)) {
        if (caller.bot()) {
          assertTrue(response.contains(secret), response);
          assertFalse(response.contains(Fernet.FERNET_PREFIX), response);
        } else {
          assertDbtSecretMasked(response, secret);
        }
      }
    }
  }

  private record PipelineCaller(String name, OpenMetadataClient client, UUID userId, boolean bot) {}

  private static UUID userId(String name) {
    return SdkClients.adminClient().users().getByName(name).getId();
  }

  private List<String> pipelineResponses(TestNamespace ns, PipelineCaller caller, String secret) {
    CreateIngestionPipeline request = dbtS3Request(ns, "dbt_caller_" + caller.name(), secret);
    List<String> responses = new ArrayList<>();
    String createdJson = call(caller, HttpMethod.POST, INGESTION_PIPELINES_PATH, request);
    responses.add(createdJson);
    IngestionPipeline created = JsonUtils.readValue(createdJson, IngestionPipeline.class);
    String path = INGESTION_PIPELINES_PATH + "/" + created.getId();
    String byName = INGESTION_PIPELINES_PATH + "/name/" + created.getFullyQualifiedName();
    String status =
        INGESTION_PIPELINES_PATH + "/" + created.getFullyQualifiedName() + "/pipelineStatus";
    String restore = INGESTION_PIPELINES_PATH + "/restore";
    RestoreEntity restoreBody = new RestoreEntity().withId(created.getId());

    responses.add(call(caller, HttpMethod.PATCH, path, descriptionPatch("Patched by caller")));
    IngestionPipeline read = caller.client().ingestionPipelines().get(created.getId());
    responses.add(call(caller, HttpMethod.PUT, INGESTION_PIPELINES_PATH, putBack(read)));
    responses.add(call(caller, HttpMethod.GET, path, null));
    responses.add(call(caller, HttpMethod.GET, byName, null));
    responses.add(
        call(
            caller,
            HttpMethod.GET,
            INGESTION_PIPELINES_PATH
                + "?limit=1000000&service="
                + request.getService().getFullyQualifiedName(),
            null));
    responses.add(call(caller, HttpMethod.GET, path + "/versions", null));
    responses.add(call(caller, HttpMethod.GET, path + "/versions/0.1", null));
    responses.add(call(caller, HttpMethod.PUT, path + "/followers", caller.userId()));
    responses.add(call(caller, HttpMethod.DELETE, path + "/followers/" + caller.userId(), null));
    responses.add(call(caller, HttpMethod.PUT, status, runningStatus()));
    responses.add(call(caller, HttpMethod.DELETE, path + "/pipelineStatus", null));
    responses.add(call(caller, HttpMethod.DELETE, path, null));
    responses.add(call(caller, HttpMethod.PUT, restore, restoreBody));
    responses.add(call(caller, HttpMethod.DELETE, byName, null));
    responses.add(call(caller, HttpMethod.PUT, restore, restoreBody));
    asAdmin(HttpMethod.DELETE, path + "?hardDelete=true", null);
    return responses;
  }

  private static String call(PipelineCaller caller, HttpMethod method, String path, Object body) {
    return caller.client().getHttpClient().executeForString(method, path, body);
  }

  private static CreateIngestionPipeline putBack(IngestionPipeline read) {
    return new CreateIngestionPipeline()
        .withName(read.getName())
        .withPipelineType(read.getPipelineType())
        .withDescription(PUT_BACK_DESCRIPTION)
        .withService(
            new EntityReference()
                .withId(read.getService().getId())
                .withType(read.getService().getType()))
        .withSourceConfig(read.getSourceConfig())
        .withAirflowConfig(read.getAirflowConfig());
  }

  /** A user who edits and views ingestion pipelines, and is neither an administrator nor a bot. */
  private static User pipelineEditor(TestNamespace ns) {
    return pipelineUser(
        ns, "pipelineEditor", List.of(MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_ALL));
  }

  private static User pipelineUser(
      TestNamespace ns, String name, List<MetadataOperation> operations) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule rule =
        new Rule()
            .withName("pipelineRights")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.INGESTION_PIPELINE))
            .withOperations(operations);
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix(name + "Policy"))
                        .withRules(List.of(rule))));
    Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix(name + "Role"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    return ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(ns.shortPrefix(name))
                    .withEmail(ns.shortPrefix(name) + "@example.com")
                    .withRoles(List.of(role.getId()))));
  }

  /**
   * Only a bot sets an application pipeline's {@code appConfig} or {@code appPrivateConfig}: a
   * create, PUT or PATCH from anyone else that adds, changes or removes either one is refused, and
   * the stored configuration stays as it was.
   */
  @Test
  void test_applicationConfigIsAcceptedOnlyFromBots(TestNamespace ns) {
    String secret = "exporter-key-" + ns.uniqueShortId();
    String privateSecret = "exporter-private-" + ns.uniqueShortId();
    IngestionPipeline pipeline = createExporterShapedPipeline(ns, secret, privateSecret);
    UUID id = pipeline.getId();
    String host = "/sourceConfig/config/appConfig/connectionConfig/hostPort";

    assertApplicationConfigRefused(
        () ->
            SdkClients.adminClient()
                .ingestionPipelines()
                .create(exporterShapedRequest(ns, "exporterByAdmin", secret, privateSecret)));
    assertApplicationConfigRefused(
        () ->
            putBackAsRead(
                id,
                new SourceConfig()
                    .withConfig(
                        new ApplicationPipeline()
                            .withAppConfig(Map.of("type", "MetadataExporter")))));
    assertApplicationConfigRefused(
        () ->
            SdkClients.adminClient()
                .ingestionPipelines()
                .patch(id, patchOp("add", host, "elsewhere:1")));
    assertApplicationConfigRefused(
        () ->
            SdkClients.adminClient()
                .ingestionPipelines()
                .patch(id, patchOp("remove", "/sourceConfig/config/appPrivateConfig", null)));

    String botSecret = "exporter-private-bot-" + ns.uniqueShortId();
    SdkClients.ingestionBotClient()
        .ingestionPipelines()
        .patch(id, replace("/sourceConfig/config/appPrivateConfig/token", botSecret));
    String asBot = botPipelineJson(id);
    assertTrue(asBot.contains(secret) && asBot.contains(botSecret), asBot);
    assertFalse(asBot.contains("elsewhere:1"), asBot);
  }

  /**
   * Only bots read an application pipeline's configuration, so a patch from anyone else, an
   * administrator included, cannot copy or move a value out of it into another field.
   */
  @Test
  void test_applicationConfigCannotBeCopiedOutOfTheSourceConfig(TestNamespace ns) {
    String secret = "exporter-key-" + ns.uniqueShortId();
    String privateSecret = "exporter-private-" + ns.uniqueShortId();
    IngestionPipeline pipeline = createExporterShapedPipeline(ns, secret, privateSecret);
    ArrayNode copy = JsonUtils.getObjectMapper().createArrayNode();
    copy.addObject()
        .put("op", "copy")
        .put("from", "/sourceConfig/config/appPrivateConfig/token")
        .put("path", "/description");

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().ingestionPipelines().patch(pipeline.getId(), copy));

    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertEquals("First version", readMasked(pipeline.getId()).getDescription());
  }

  /**
   * A patch that copies, moves or tests a secret of the source config is refused for every caller,
   * a bot included; a patch that copies a value people are shown goes through.
   */
  @Test
  void test_aPatchCannotReadASourceConfigSecret(TestNamespace ns) {
    String secret = "dbt-read-secret-" + ns.uniqueShortId();
    IngestionPipeline pipeline = createDbtPipelineWithSecret(ns, secret);
    String secretPath = "/sourceConfig/config/dbtConfigSource/dbtSecurityConfig/awsSecretAccessKey";
    List<ArrayNode> reads =
        List.of(
            fromPatch("copy", secretPath, "/description"),
            fromPatch("copy", secretPath, "/displayName"),
            fromPatch("move", secretPath, "/description"),
            patchOp("test", secretPath, secret),
            patchOp("test", secretPath, PasswordEntityMasker.PASSWORD_MASK));

    User person = pipelineUser(ns, "secretReader", List.of(MetadataOperation.ALL));
    OpenMetadataClient personClient =
        SdkClients.createClient(person.getEmail(), person.getEmail(), new String[] {});
    for (OpenMetadataClient client :
        List.of(personClient, SdkClients.adminClient(), SdkClients.ingestionBotClient())) {
      for (ArrayNode read : reads) {
        OpenMetadataException refused =
            assertThrows(
                OpenMetadataException.class,
                () -> client.ingestionPipelines().patch(pipeline.getId(), read));
        assertEquals(400, refused.getStatusCode(), refused.getMessage());
      }
    }
    assertDbtSecretEncrypted(storedPipelineJson(pipeline.getId()), secret);

    String regionPath = "/sourceConfig/config/dbtConfigSource/dbtSecurityConfig/awsRegion";
    SdkClients.adminClient()
        .ingestionPipelines()
        .patch(pipeline.getId(), fromPatch("copy", regionPath, "/description"));
    assertEquals("us-east-1", readMasked(pipeline.getId()).getDescription());
  }

  private static ArrayNode fromPatch(String op, String from, String path) {
    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.addObject().put("op", op).put("from", from).put("path", path);
    return patch;
  }

  private static void assertApplicationConfigRefused(Executable write) {
    OpenMetadataException refused = assertThrows(OpenMetadataException.class, write);
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertTrue(
        refused.getMessage().contains("Only a bot can set the appConfig or appPrivateConfig"),
        refused.getMessage());
  }

  private static ArrayNode patchOp(String op, String path, Object value) {
    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    ObjectNode operation = patch.addObject().put("op", op).put("path", path);
    if (value != null) {
      operation.set("value", JsonUtils.valueToTree(value));
    }
    return patch;
  }

  /** Created by the ingestion bot, as only a bot sets an application pipeline's configuration. */
  private IngestionPipeline createExporterShapedPipeline(
      TestNamespace ns, String secret, String privateSecret) {
    return SdkClients.ingestionBotClient()
        .ingestionPipelines()
        .create(exporterShapedRequest(ns, "exporterShaped", secret, privateSecret));
  }

  private static CreateIngestionPipeline exporterShapedRequest(
      TestNamespace ns, String name, String secret, String privateSecret) {
    Map<String, Object> connection =
        Map.of(
            "type",
            "BigQuery",
            "credentials",
            Map.of("gcpConfig", Map.of("type", "service_account", "privateKey", secret)));
    Map<String, Object> appConfig =
        Map.of("type", "MetadataExporter", "connectionConfig", connection);
    return new CreateIngestionPipeline()
        .withName(ns.prefix(name))
        .withDescription("First version")
        .withPipelineType(PipelineType.APPLICATION)
        .withService(DatabaseServiceTestFactory.createPostgres(ns).getEntityReference())
        .withSourceConfig(
            new SourceConfig()
                .withConfig(
                    new ApplicationPipeline()
                        .withAppConfig(appConfig)
                        .withAppPrivateConfig(Map.of("token", privateSecret))))
        .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE));
  }

  private static List<String> applicationPipelineReads(
      OpenMetadataClient reader, IngestionPipeline pipeline) {
    String path = INGESTION_PIPELINES_PATH + "/" + pipeline.getId();
    List<String> reads = new ArrayList<>();
    reads.add(reader.getHttpClient().executeForString(HttpMethod.GET, path, null));
    reads.add(
        reader
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                INGESTION_PIPELINES_PATH + "/name/" + pipeline.getFullyQualifiedName(),
                null));
    reads.add(
        reader
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                INGESTION_PIPELINES_PATH
                    + "?pipelineType=application&limit=1000000&service="
                    + pipeline.getService().getFullyQualifiedName(),
                null));
    reads.add(reader.getHttpClient().executeForString(HttpMethod.GET, path + "/versions", null));
    reads.add(
        reader
            .getHttpClient()
            .executeForString(HttpMethod.GET, path + "/versions/" + pipeline.getVersion(), null));
    return reads;
  }

  private static void assertNoApplicationConfig(String json, String secret, String privateSecret) {
    assertFalse(json.contains(secret), json);
    assertFalse(json.contains(privateSecret), json);
    assertFalse(json.contains("appConfig"), json);
    assertFalse(json.contains("appPrivateConfig"), json);
  }
}
