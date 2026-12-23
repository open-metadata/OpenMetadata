package org.openmetadata.it.catalog.databases;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateStoredProcedure;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * A policy sees the owner, the domain and the tag an asset inherits, whichever of its schema,
 * database and service each one is set on. A database takes no owners from its service, so the
 * owner is only set on the schema or the database.
 */
@ExtendWith(TestNamespaceExtension.class)
class TableInheritedPolicyIT {

  /** False as soon as one of the three is not inherited: hasDomain() holds without a domain. */
  private static final String OWNED_IN_A_FOREIGN_DOMAIN_AND_SENSITIVE =
      "isOwner() && !hasDomain() && matchAnyTag('PII.Sensitive')";

  private static final RequestOptions JSON_PATCH =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  private enum Level {
    SCHEMA("/v1/databaseSchemas/"),
    DATABASE("/v1/databases/"),
    SERVICE("/v1/services/databaseServices/");

    private final String path;

    Level(String path) {
      this.path = path;
    }
  }

  private record Inherited(String assetPath, Level owner, Level domain, Level tag) {}

  static Stream<Inherited> levelsThatPassTheAttributesDown() {
    return Stream.of(
        new Inherited("/v1/tables/", Level.SCHEMA, Level.DATABASE, Level.SERVICE),
        new Inherited("/v1/tables/", Level.SCHEMA, Level.SERVICE, Level.DATABASE),
        new Inherited("/v1/tables/", Level.DATABASE, Level.SERVICE, Level.SCHEMA),
        new Inherited("/v1/tables/", Level.DATABASE, Level.SCHEMA, Level.SERVICE),
        new Inherited("/v1/storedProcedures/", Level.SCHEMA, Level.DATABASE, Level.SERVICE),
        new Inherited("/v1/storedProcedures/", Level.SCHEMA, Level.SERVICE, Level.DATABASE),
        new Inherited("/v1/storedProcedures/", Level.DATABASE, Level.SERVICE, Level.SCHEMA),
        new Inherited("/v1/storedProcedures/", Level.DATABASE, Level.SCHEMA, Level.SERVICE));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("levelsThatPassTheAttributesDown")
  void deny_seesOwnerDomainAndTagInheritedFromDifferentLevels(
      Inherited inherited, TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Map<String, EntityReference> assets = createAssets(ns, schema);
    EntityReference asset = assets.get(inherited.assetPath());
    Table elsewhere =
        TableTestFactory.createWithName(
            ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName(), "elsewhere");
    addEdge(elsewhere.getEntityReference(), asset);
    User user =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("levels"),
            asset.getType(),
            MetadataOperation.VIEW_BASIC,
            OWNED_IN_A_FOREIGN_DOMAIN_AND_SENSITIVE);
    OpenMetadataClient caller =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    String edge = "/v1/lineage/getLineageEdge/" + elsewhere.getId() + "/" + asset.getId();
    get(caller, inherited.assetPath() + asset.getId());
    get(caller, edge);

    patch(schema, inherited.owner(), "/owners", List.of(user.getEntityReference()));
    patch(schema, inherited.domain(), "/domains", List.of(createDomain(ns).getEntityReference()));
    get(caller, inherited.assetPath() + asset.getId());
    patch(
        schema,
        inherited.tag(),
        "/tags",
        List.of(
            Map.of("tagFQN", "PII.Sensitive", "source", "Classification", "labelType", "Manual")));

    JsonNode read =
        get(
            SdkClients.adminClient(),
            inherited.assetPath() + asset.getId() + "?fields=owners,domains,tags");
    assertEquals(user.getId().toString(), read.at("/owners/0/id").asText());
    assertEquals(1, read.path("domains").size());
    assertEquals("PII.Sensitive", read.at("/tags/0/tagFQN").asText());
    assertThrows(
        ForbiddenException.class, () -> get(caller, inherited.assetPath() + asset.getId()));
    assertThrows(ForbiddenException.class, () -> get(caller, edge));
  }

  private static Map<String, EntityReference> createAssets(
      TestNamespace ns, DatabaseSchema schema) {
    CreateStoredProcedure procedure =
        new CreateStoredProcedure()
            .withName(ns.prefix("procedure"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withStoredProcedureCode(
                new StoredProcedureCode()
                    .withCode("select 1")
                    .withLanguage(StoredProcedureLanguage.SQL));
    return Map.of(
        "/v1/tables/",
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "inherits")
            .getEntityReference(),
        "/v1/storedProcedures/",
        SdkClients.adminClient().storedProcedures().create(procedure).getEntityReference());
  }

  private static Domain createDomain(TestNamespace ns) {
    CreateDomain domain =
        new CreateDomain()
            .withName(ns.prefix("foreign"))
            .withDescription("A domain the caller is not in")
            .withDomainType(CreateDomain.DomainType.AGGREGATE);
    return ns.trackRoot(Entity.DOMAIN, SdkClients.adminClient().domains().create(domain));
  }

  private static void addEdge(EntityReference from, EntityReference to) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage().withEdge(new EntitiesEdge().withFromEntity(from).withToEntity(to)));
  }

  private static void patch(DatabaseSchema schema, Level level, String field, Object value) {
    UUID ancestor =
        switch (level) {
          case SCHEMA -> schema.getId();
          case DATABASE -> schema.getDatabase().getId();
          case SERVICE -> schema.getService().getId();
        };
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            level.path + ancestor,
            JsonUtils.valueToTree(List.of(Map.of("op", "add", "path", field, "value", value))),
            JSON_PATCH);
  }

  private static JsonNode get(OpenMetadataClient caller, String path) {
    return JsonUtils.readTree(
        caller.getHttpClient().executeForString(HttpMethod.GET, path, null, null));
  }
}
