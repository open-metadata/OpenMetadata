package org.openmetadata.it.tests.search;

import static org.openmetadata.it.tests.search.SearchAssetFixtures.client;

import java.net.URI;
import java.util.Map;
import java.util.function.Function;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.factories.LLMServiceTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.SearchServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.api.services.CreateMcpService.McpServiceType;
import org.openmetadata.schema.api.services.CreateSecurityService;
import org.openmetadata.schema.api.services.CreateSecurityService.SecurityServiceType;
import org.openmetadata.schema.entity.services.SecurityService;
import org.openmetadata.schema.services.connections.mcp.McpConnection.DiscoveryMethod;
import org.openmetadata.schema.services.connections.security.RangerConnection;
import org.openmetadata.schema.type.McpConnection;
import org.openmetadata.schema.type.SecurityConnection;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Every service type a user can follow whose index the profile Following tab searches ({@code
 * all}). Metadata services are left out: their index is in no parent alias.
 */
enum FollowedService {
  API("apiServices", APIServiceTestFactory::createRest),
  DASHBOARD("dashboardServices", DashboardServiceTestFactory::createMetabase),
  DATABASE("databaseServices", DatabaseServiceTestFactory::createPostgres),
  DRIVE("driveServices", DriveServiceTestFactory::createGoogleDrive),
  LLM("llmServices", LLMServiceTestFactory::createOpenAI),
  MCP("mcpServices", FollowedService::createMcpService),
  MESSAGING("messagingServices", MessagingServiceTestFactory::createKafka),
  ML_MODEL("mlmodelServices", MlModelServiceTestFactory::createMlflow),
  PIPELINE("pipelineServices", PipelineServiceTestFactory::createAirflow),
  SEARCH("searchServices", SearchServiceTestFactory::createElasticSearch),
  SECURITY("securityServices", FollowedService::createSecurityService),
  STORAGE("storageServices", StorageServiceTestFactory::createS3);

  final String collection;
  private final Function<TestNamespace, EntityInterface<?>> creator;

  FollowedService(String collection, Function<TestNamespace, EntityInterface<?>> creator) {
    this.collection = collection;
    this.creator = creator;
  }

  EntityInterface<?> create(TestNamespace ns) {
    return creator.apply(ns);
  }

  // The service wrapper and its config are both generated as McpConnection, so the config stays
  // qualified.
  private static EntityInterface<?> createMcpService(TestNamespace ns) {
    return client()
        .mcpServices()
        .create(
            new CreateMcpService()
                .withName(ns.prefix("followed_mcp"))
                .withServiceType(McpServiceType.Mcp)
                .withConnection(
                    new McpConnection()
                        .withConfig(
                            new org.openmetadata.schema.services.connections.mcp.McpConnection()
                                .withDiscoveryMethod(DiscoveryMethod.Registry)
                                .withRegistryUrl("http://localhost:8080"))));
  }

  private static EntityInterface<?> createSecurityService(TestNamespace ns) {
    CreateSecurityService request =
        new CreateSecurityService()
            .withName(ns.prefix("followed_ranger"))
            .withServiceType(SecurityServiceType.Ranger)
            .withConnection(
                new SecurityConnection()
                    .withConfig(
                        new RangerConnection()
                            .withHostPort(URI.create("http://localhost:6080"))
                            .withAuthType(Map.of("username", "admin", "password", "admin"))));
    return client()
        .getHttpClient()
        .execute(HttpMethod.POST, "/v1/services/securityServices", request, SecurityService.class);
  }
}
