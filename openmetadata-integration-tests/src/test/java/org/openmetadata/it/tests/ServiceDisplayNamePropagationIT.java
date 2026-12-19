package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * A service's display name reaches its children's search documents, and when it is cleared they
 * fall back to the service name, as a reindex writes them. The clear used to submit a blank script
 * that the engine could not compile, so the children kept the old name (#40249).
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class ServiceDisplayNamePropagationIT {

  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

  @Test
  void aClearedServiceDisplayNameFallsBackToTheServiceNameInChildren(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    String servicePath = "/v1/services/databaseServices/" + service.getId();
    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db"))
                    .withService(service.getFullyQualifiedName()));
    String displayName = "Shown " + service.getName();

    patchDisplayName(servicePath, "add", displayName);
    awaitChildServiceDisplayName(database, displayName);

    patchDisplayName(servicePath, "remove", null);
    awaitChildServiceDisplayName(database, service.getName());
  }

  private static void patchDisplayName(String servicePath, String op, String value) {
    ArrayNode patch = JSON.arrayNode();
    var operation = patch.addObject().put("op", op).put("path", "/displayName");
    if (value != null) {
      operation.put("value", value);
    }
    SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.PATCH, servicePath, patch);
  }

  private static void awaitChildServiceDisplayName(Database database, String expected) {
    Awaitility.await("child service.displayName " + expected)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals(expected, searchedServiceDisplayName(database), "search document"));
  }

  private static String searchedServiceDisplayName(Database database) throws Exception {
    JsonNode hit =
        JsonUtils.readTree(
                SdkClients.adminClient()
                    .search()
                    .query("id:" + database.getId())
                    .index("database_search_index")
                    .execute())
            .path("hits")
            .path("hits")
            .path(0);
    assertTrue(hit.has("_source"), "the database is indexed");
    return hit.path("_source").path("service").path("displayName").asText();
  }
}
