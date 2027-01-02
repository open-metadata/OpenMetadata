package org.openmetadata.service.rdf;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.update.UpdateAction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ServiceAttributes;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.ontology.RelationshipTypeResolver;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.rdf.translator.ConceptBindingLookup.ServedBinding;
import org.openmetadata.service.rdf.translator.ConceptBindingLookup.ServedColumn;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.rdf.translator.RdfOkfSignalProjector;
import org.openmetadata.service.rdf.translator.ReferenceScope;

final class RdfProjectionFixtures {
  private static final String BASE = "https://open-metadata.org/";
  private static final ObjectMapper JSON = new ObjectMapper();

  private RdfProjectionFixtures() {}

  static Model project() throws IOException {
    final Model projection = ModelFactory.createDefaultModel();
    final JsonLdTranslator translator = RdfSchemaFixture.translator();
    for (String schema : RdfSchemaFixture.entitySchemas()) {
      final Model entity = translator.toRdf(RdfSchemaFixture.entity(schema));
      projection.add(entity);
      entity.close();
    }
    for (JsonNode fixture : read("/rdf/projection-entities.json")) {
      final Model entity =
          translator.toRdf(
              new RdfSchemaFixture.FixtureEntity(
                  fixture.get("type").asText(), (ObjectNode) fixture.get("fields")));
      projection.add(entity);
      entity.close();
    }
    projectRelationships(projection);
    projectConceptBindings(projection);
    projectAccessAttributes(projection, translator);
    projectOkfSignals(projection, translator);
    return projection;
  }

  private static void projectOkfSignals(final Model projection, final JsonLdTranslator translator) {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", "table");
    final String fqn = "service.db.schema.catalog_items";
    final Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("catalog_items")
            .withFullyQualifiedName(fqn)
            .withProfile(new TableProfile().withTimestamp(1_700_000_000_000L).withRowCount(150.0))
            .withColumns(
                List.of(
                    new Column()
                        .withName("id")
                        .withFullyQualifiedName(fqn + ".id")
                        .withDataType(ColumnDataType.BIGINT)
                        .withConstraint(ColumnConstraint.PRIMARY_KEY)
                        .withProfile(
                            new ColumnProfile()
                                .withName("id")
                                .withValuesCount(150.0)
                                .withNullCount(0.0)
                                .withDistinctCount(150.0)),
                    new Column()
                        .withName("name")
                        .withFullyQualifiedName(fqn + ".name")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withProfile(
                            new ColumnProfile()
                                .withName("name")
                                .withValuesCount(150.0)
                                .withNullCount(0.0)
                                .withDistinctCount(100.0)),
                    new Column()
                        .withName("status")
                        .withFullyQualifiedName(fqn + ".status")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDescription("Allowed values: 'Active', 'Pending'")
                        .withProfile(
                            new ColumnProfile()
                                .withName("status")
                                .withDistinctCount(5.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(
                                            List.of(
                                                "Active", "Pending", "Archived", "err_1", "bad#2"))
                                        .withCounts(List.of(90, 40, 18, 1, 1)))),
                    new Column()
                        .withName("tags")
                        .withFullyQualifiedName(fqn + ".tags")
                        .withDataType(ColumnDataType.VARCHAR),
                    new Column()
                        .withName("frame_version")
                        .withFullyQualifiedName(fqn + ".frame_version")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withProfile(
                            new ColumnProfile()
                                .withName("frame_version")
                                .withDistinctCount(3.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(List.of("2003", "2015", "future"))
                                        .withCounts(List.of(60, 60, 30)))),
                    new Column()
                        .withName("legalities")
                        .withFullyQualifiedName(fqn + ".legalities")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withProfile(
                            new ColumnProfile()
                                .withName("legalities")
                                .withDistinctCount(2.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(
                                            List.of(
                                                "{'brawl': True, 'commander': False}",
                                                "{'brawl': False, 'commander': True}"))
                                        .withCounts(List.of(80, 70)))),
                    new Column()
                        .withName("amount")
                        .withFullyQualifiedName(fqn + ".amount")
                        .withDataType(ColumnDataType.DECIMAL)
                        .withProfile(
                            new ColumnProfile()
                                .withName("amount")
                                .withDistinctCount(4.0)
                                .withMin(-5.0)
                                .withMax(100.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(List.of("-5", "0", "25", "100"))
                                        .withCounts(List.of(3, 2, 70, 75)))),
                    new Column()
                        .withName("milliseconds")
                        .withFullyQualifiedName(fqn + ".milliseconds")
                        .withDataType(ColumnDataType.INT),
                    new Column()
                        .withName("duration")
                        .withFullyQualifiedName(fqn + ".duration")
                        .withDataType(ColumnDataType.VARCHAR),
                    new Column()
                        .withName("created_date")
                        .withFullyQualifiedName(fqn + ".created_date")
                        .withDataType(ColumnDataType.DATE)
                        .withProfile(
                            new ColumnProfile()
                                .withName("created_date")
                                .withMin("2024-01-01")
                                .withMax("2025-12-31"))));
    final TableData sampleData =
        new TableData()
            .withColumns(List.of("status", "tags", "milliseconds", "duration"))
            .withRows(
                List.of(
                    List.of("N/A", "Red, Blue", 90500, "1:30.500"),
                    List.of("Active", "red, Green", 125000, "2:05.000"),
                    List.of("Pending", "Blue, Green", 61250, "1:01.250")));
    final Model knowledgeModel = translator.toRdf(table);
    final Model okfModel = new RdfOkfSignalProjector(BASE).project(table, sampleData);
    try {
      projection.add(knowledgeModel);
      projection.add(okfModel);
    } finally {
      knowledgeModel.close();
      okfModel.close();
    }
  }

  /** The literals access policies match on: a table's policy tags and a service's environment. */
  private static void projectAccessAttributes(
      final Model projection, final JsonLdTranslator translator) {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", "table");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("databaseservice", "databaseService");
    final Table tagged =
        new Table()
            .withId(UUID.randomUUID())
            .withName("tagged")
            .withFullyQualifiedName("service.db.schema.tagged")
            .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")));
    final DatabaseService service =
        new DatabaseService()
            .withId(UUID.randomUUID())
            .withName("warehouse")
            .withFullyQualifiedName("warehouse")
            .withServiceAttributes(
                new ServiceAttributes().withEnvironment(ServiceAttributes.Environment.PRODUCTION));
    for (EntityInterface entity : List.<EntityInterface>of(tagged, service)) {
      final Model model = translator.toRdf(entity);
      projection.add(model);
      model.close();
    }
  }

  private static void projectConceptBindings(final Model projection) {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", "table");
    final Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("customers")
            .withFullyQualifiedName("service.db.schema.customers")
            .withColumns(
                List.of(
                    new Column()
                        .withName("email")
                        .withDataType(ColumnDataType.STRING)
                        .withFullyQualifiedName("service.db.schema.customers.email")));
    final JsonLdTranslator translator =
        new JsonLdTranslator(
            JsonUtils.getObjectMapper(),
            BASE,
            (type, fqns) -> Map.of(),
            assetIds ->
                Map.of(
                    table.getId(),
                    List.of(
                        new ServedBinding(
                            "https://example.org/onto/Customer",
                            List.of(
                                new ServedColumn(
                                    "https://example.org/onto/email", List.of("email")))))),
            ReferenceScope.ALL);
    final Model bound = translator.toRdf(table);
    projection.add(bound);
    bound.close();
  }

  private static void projectRelationships(final Model projection) throws IOException {
    final Dataset dataset = DatasetFactory.create();
    try {
      final RdfStorageInterface storage = mock(RdfStorageInterface.class);
      doAnswer(
              call -> {
                UpdateAction.parseExecute(call.getArgument(0, String.class), dataset);
                return null;
              })
          .when(storage)
          .executeSparqlUpdate(anyString());
      final CollectionDAO.RelationshipTypeDAO types = mock(CollectionDAO.RelationshipTypeDAO.class);
      final RdfRepository repository =
          new RdfRepository(
              new RdfConfiguration().withEnabled(true).withBaseUri(URI.create(BASE)),
              storage,
              null,
              () -> new RelationshipTypeResolver(types));
      final UUID source = UUID.randomUUID();
      final UUID target = UUID.randomUUID();
      for (Relationship relationship : Relationship.values()) {
        repository.addRelationship(
            new EntityRelationship()
                .withFromId(source)
                .withFromEntity("table")
                .withToId(target)
                .withToEntity("table")
                .withRelationshipType(relationship));
      }
      for (JsonNode definition : read("/json/data/ontology/relationshipTypes.json")) {
        final RelationshipType type = JSON.treeToValue(definition, RelationshipType.class);
        when(types.findEntityByName(type.getName(), Include.NON_DELETED)).thenReturn(type);
        repository.bulkAddGlossaryTermRelations(
            List.of(new RdfRepository.GlossaryTermRelationData(source, target, type.getName())));
      }
      repository.addLineageWithDetails("table", source, "table", target, lineageDetails());
      projection.add(dataset.getNamedModel(BASE + "graph/knowledge"));
    } finally {
      dataset.close();
    }
  }

  private static LineageDetails lineageDetails() {
    return new LineageDetails()
        .withSqlQuery("SELECT id FROM source")
        .withSource(LineageDetails.Source.MANUAL)
        .withDescription("Projection contract fixture")
        .withCreatedAt(1000L)
        .withUpdatedAt(2000L)
        .withCreatedBy("admin")
        .withUpdatedBy("admin")
        .withPipeline(new EntityReference().withId(UUID.randomUUID()).withType("pipeline"))
        .withColumnsLineage(
            List.of(
                new ColumnLineage()
                    .withFromColumns(List.of("service.db.schema.source.id"))
                    .withToColumn("service.db.schema.target.id")
                    .withFunction("identity")));
  }

  private static JsonNode read(final String path) throws IOException {
    try (InputStream input = RdfProjectionFixtures.class.getResourceAsStream(path)) {
      if (input == null) throw new IllegalStateException("Missing projection fixture: " + path);
      return JSON.readTree(input);
    }
  }
}
