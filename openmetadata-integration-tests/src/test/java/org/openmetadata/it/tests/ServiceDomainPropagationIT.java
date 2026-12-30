package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.SearchServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * A domain set on a service reaches every kind of child entity, on the entity and in its search
 * document, and leaves it again when the service's domain is removed. This is the server half of
 * playwright/e2e/Pages/EntityDomainPropagation.spec.ts, which sets the domain from the service
 * page and checks the child in Explore.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class ServiceDomainPropagationIT {

  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

  /** Creates a service, returning its REST path and FQN. */
  private interface ServiceMaker {
    String[] make(TestNamespace ns);
  }

  /** A child kind: how to create one under a service FQN, returning the child's REST path. */
  private record Child(
      String label, ServiceMaker service, BiFunction<TestNamespace, String, String> create) {
    @Override
    public String toString() {
      return label;
    }
  }

  private static String post(String path, ObjectNode body) {
    String created =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.POST, path, body);
    return path + "/" + JsonUtils.readTree(created).path("id").asText();
  }

  private static ObjectNode named(TestNamespace ns, String name) {
    return JSON.objectNode().put("name", ns.prefix(name));
  }

  private static ArrayNode columns(String dataType) {
    ArrayNode columns = JSON.arrayNode();
    columns.addObject().put("name", "id").put("dataType", dataType);
    return columns;
  }

  private static String fqnOf(String path) {
    String body =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null);
    return JsonUtils.readTree(body).path("fullyQualifiedName").asText();
  }

  private static String schemaUnder(TestNamespace ns, String serviceFqn) {
    String database = post("/v1/databases", named(ns, "db").put("service", serviceFqn));
    return fqnOf(post("/v1/databaseSchemas", named(ns, "schema").put("database", fqnOf(database))));
  }

  private static ServiceMaker service(
      String path, java.util.function.Function<TestNamespace, Object> factory) {
    return ns -> {
      JsonNode created = JsonUtils.valueToTree(factory.apply(ns));
      return new String[] {
        path + "/" + created.path("id").asText(), created.path("fullyQualifiedName").asText()
      };
    };
  }

  static Stream<Arguments> children() {
    ServiceMaker database =
        service("/v1/services/databaseServices", DatabaseServiceTestFactory::createPostgres);
    ServiceMaker api = service("/v1/services/apiServices", APIServiceTestFactory::createRest);
    ServiceMaker dashboard =
        service("/v1/services/dashboardServices", DashboardServiceTestFactory::createLooker);
    ServiceMaker pipeline =
        service("/v1/services/pipelineServices", PipelineServiceTestFactory::createAirflow);
    ServiceMaker messaging =
        service("/v1/services/messagingServices", MessagingServiceTestFactory::createKafka);
    ServiceMaker mlmodel =
        service("/v1/services/mlmodelServices", MlModelServiceTestFactory::createMlflow);
    ServiceMaker storage =
        service("/v1/services/storageServices", StorageServiceTestFactory::createS3);
    ServiceMaker search =
        service("/v1/services/searchServices", SearchServiceTestFactory::createElasticSearch);
    ServiceMaker drive =
        service("/v1/services/driveServices", DriveServiceTestFactory::createGoogleDrive);

    List<Child> children = new ArrayList<>();
    children.add(
        new Child(
            "Table",
            database,
            (ns, svc) ->
                post(
                    "/v1/tables",
                    named(ns, "table")
                        .put("databaseSchema", schemaUnder(ns, svc))
                        .set("columns", columns("INT")))));
    children.add(
        new Child(
            "Stored Procedure",
            database,
            (ns, svc) -> {
              ObjectNode body = named(ns, "procedure").put("databaseSchema", schemaUnder(ns, svc));
              body.putObject("storedProcedureCode").put("code", "select 1");
              return post("/v1/storedProcedures", body);
            }));
    children.add(
        new Child(
            "Api Endpoint",
            api,
            (ns, svc) -> {
              String collection =
                  fqnOf(post("/v1/apiCollections", named(ns, "collection").put("service", svc)));
              return post(
                  "/v1/apiEndpoints",
                  named(ns, "endpoint")
                      .put("apiCollection", collection)
                      .put("endpointURL", "https://localhost:8585/api/v1/pw"));
            }));
    children.add(
        new Child(
            "Dashboard",
            dashboard,
            (ns, svc) -> post("/v1/dashboards", named(ns, "dashboard").put("service", svc))));
    children.add(
        new Child(
            "Chart",
            dashboard,
            (ns, svc) -> post("/v1/charts", named(ns, "chart").put("service", svc))));
    children.add(
        new Child(
            "Dashboard Data Model",
            dashboard,
            (ns, svc) ->
                post(
                    "/v1/dashboard/datamodels",
                    named(ns, "model")
                        .put("service", svc)
                        .put("dataModelType", "LookMlView")
                        .set("columns", columns("INT")))));
    children.add(
        new Child(
            "Pipeline",
            pipeline,
            (ns, svc) -> post("/v1/pipelines", named(ns, "pipeline").put("service", svc))));
    children.add(
        new Child(
            "Topic",
            messaging,
            (ns, svc) ->
                post("/v1/topics", named(ns, "topic").put("service", svc).put("partitions", 1))));
    children.add(
        new Child(
            "Ml Model",
            mlmodel,
            (ns, svc) ->
                post(
                    "/v1/mlmodels",
                    named(ns, "model").put("service", svc).put("algorithm", "regression"))));
    children.add(
        new Child(
            "Container",
            storage,
            (ns, svc) -> post("/v1/containers", named(ns, "container").put("service", svc))));
    children.add(
        new Child(
            "Search Index",
            search,
            (ns, svc) ->
                post(
                    "/v1/searchIndexes",
                    named(ns, "index").put("service", svc).set("fields", columns("TEXT")))));
    children.add(
        new Child(
            "Directory",
            drive,
            (ns, svc) -> post("/v1/drives/directories", named(ns, "dir").put("service", svc))));
    children.add(
        new Child(
            "File",
            drive,
            (ns, svc) -> post("/v1/drives/files", named(ns, "file").put("service", svc))));
    children.add(
        new Child(
            "Spreadsheet",
            drive,
            (ns, svc) -> post("/v1/drives/spreadsheets", named(ns, "sheet").put("service", svc))));
    children.add(
        new Child(
            "Worksheet",
            drive,
            (ns, svc) -> {
              String sheet =
                  fqnOf(post("/v1/drives/spreadsheets", named(ns, "book").put("service", svc)));
              return post("/v1/drives/worksheets", named(ns, "ws").put("spreadsheet", sheet));
            }));
    return children.stream().map(Arguments::of);
  }

  private static void patchServiceDomains(String servicePath, Domain domain) {
    ArrayNode patch = JSON.arrayNode();
    ObjectNode op = patch.addObject().put("op", "add").put("path", "/domains");
    ArrayNode value = op.putArray("value");
    if (domain != null) {
      value.addObject().put("id", domain.getId().toString()).put("type", "domain");
    }
    SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.PATCH, servicePath, patch);
  }

  private static List<String> entityDomains(String childPath) {
    JsonNode child =
        JsonUtils.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(HttpMethod.GET, childPath + "?fields=domains", null));
    List<String> ids = new ArrayList<>();
    child.path("domains").forEach(d -> ids.add(d.path("id").asText()));
    return ids;
  }

  private static List<String> searchDomains(String childPath) throws Exception {
    String id = childPath.substring(childPath.lastIndexOf('/') + 1);
    JsonNode hit =
        JsonUtils.readTree(
                SdkClients.adminClient().search().query("id:" + id).index("all").execute())
            .path("hits")
            .path("hits")
            .path(0);
    assertTrue(hit.has("_source"), "the child is indexed");
    List<String> ids = new ArrayList<>();
    hit.path("_source").path("domains").forEach(d -> ids.add(d.path("id").asText()));
    return ids;
  }

  private static void awaitDomains(String childPath, List<String> expected) {
    Awaitility.await("child domains " + expected)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertEquals(expected, entityDomains(childPath), "entity domains");
              assertEquals(expected, searchDomains(childPath), "search document domains");
            });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("children")
  void aServiceDomainReachesTheChildAndLeavesWithIt(Child kind, TestNamespace ns) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(
                        ns.prefix("svc_domain_" + UUID.randomUUID().toString().substring(0, 8)))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Set on a service"));
    String[] service = kind.service().make(ns);
    String child = kind.create().apply(ns, service[1]);

    patchServiceDomains(service[0], domain);

    awaitDomains(child, List.of(domain.getId().toString()));

    patchServiceDomains(service[0], null);

    awaitDomains(child, List.of());
  }
}
