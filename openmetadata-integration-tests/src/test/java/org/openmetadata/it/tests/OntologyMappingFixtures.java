package org.openmetadata.it.tests;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.OntologyMappingHealth;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntry;
import org.openmetadata.schema.api.data.UpdateOntologyConceptBinding;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyAssetConceptLinks;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyConceptBindingsResponse;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;

/** REST helpers shared by the table binding, mapping source and mapping health tests. */
final class OntologyMappingFixtures {
  static final URI CUSTOMER = URI.create("urn:Customer");
  static final URI ORDER = URI.create("urn:Order");
  private static final URI XSD_STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");

  private OntologyMappingFixtures() {}

  static OpenMetadataClient admin() {
    return SdkClients.adminClient();
  }

  /** A schema in a database of its own, so two calls give two databases. */
  static DatabaseSchema schema(final TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(ns);
  }

  static Table table(final DatabaseSchema schema, final String name, final Column... columns) {
    return admin()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(columns)));
  }

  static Table ownedTable(
      final DatabaseSchema schema,
      final String name,
      final EntityReference owner,
      final Column... columns) {
    return admin()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withOwners(List.of(owner))
                .withColumns(List.of(columns)));
  }

  static Column column(final String name, final ColumnDataType type) {
    final Column column = new Column().withName(name).withDataType(type);
    return type == ColumnDataType.VARCHAR ? column.withDataLength(64) : column;
  }

  static OntologyProperty dataProperty(
      final Ontology ontology, final String name, final OntologyConcept domain) {
    return admin()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(name)
                .withOntology(ontology.getFullyQualifiedName())
                .withKind(OntologyPropertyKind.DATA)
                .withDomain(List.of(domain.getIri()))
                .withRange(List.of(XSD_STRING)));
  }

  static OntologyProperty objectProperty(
      final Ontology ontology,
      final String name,
      final OntologyConcept domain,
      final OntologyConcept range) {
    return admin()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(name)
                .withOntology(ontology.getFullyQualifiedName())
                .withKind(OntologyPropertyKind.OBJECT)
                .withDomain(List.of(domain.getIri()))
                .withRange(List.of(range.getIri())));
  }

  static OntologyAssetBinding binding(final Table table) {
    return new OntologyAssetBinding()
        .withAssetType(OntologyBindingAssetType.TABLE)
        .withAssetId(table.getId());
  }

  static OntologyAssetBinding binding(
      final Table table, final OntologyBindingRole role, final String... keyColumns) {
    return binding(table)
        .withRole(role)
        .withSubjectKey(List.of(keyColumns).stream().map(List::of).toList());
  }

  static OntologyColumnBinding column(final OntologyProperty property, final String name) {
    return new OntologyColumnBinding()
        .withPropertyId(property.getId())
        .withColumnPath(List.of(name));
  }

  static OntologyRowFilter filter(
      final String column, final OntologyRowFilterOperator operator, final Object value) {
    return new OntologyRowFilter()
        .withColumn(List.of(column))
        .withOperator(operator)
        .withValue(value);
  }

  static OntologyColumnJoin join(
      final Table target,
      final OntologyJoinStatus status,
      final String child,
      final String parent) {
    return new OntologyColumnJoin()
        .withTargetAssetId(target.getId())
        .withStatus(status)
        .withOn(
            List.of(
                new OntologyJoinColumnPair()
                    .withChild(List.of(child))
                    .withParent(List.of(parent))));
  }

  static String bindingsPath(final OntologyConcept concept) {
    return "/v1/ontologyConcepts/" + concept.getId() + "/bindings";
  }

  static OntologyConceptBindingsResponse put(
      final OpenMetadataClient client,
      final OntologyConcept concept,
      final OntologyAssetBinding asset,
      final long revision) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            bindingsPath(concept),
            new UpdateOntologyConceptBinding().withExpectedRevision(revision).withAsset(asset),
            OntologyConceptBindingsResponse.class);
  }

  static OntologyConceptBindingsResponse bindings(
      final OpenMetadataClient client, final OntologyConcept concept) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.GET, bindingsPath(concept), null, OntologyConceptBindingsResponse.class);
  }

  /** The classes a table is bound to, each with the columns bound to it. */
  static OntologyAssetConceptLinks conceptsBoundTo(
      final OpenMetadataClient client, final Table table) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologyConcepts/boundTo/table/" + table.getId(),
            null,
            OntologyAssetConceptLinks.class);
  }

  static void unbind(
      final OpenMetadataClient client,
      final OntologyConcept concept,
      final Table table,
      final long revision) {
    client
        .getHttpClient()
        .execute(
            HttpMethod.DELETE,
            bindingsPath(concept) + "/table/" + table.getId() + "?expectedRevision=" + revision,
            null,
            OntologyConceptBindingsResponse.class);
  }

  static Ontology setMappingSource(
      final OpenMetadataClient client, final Ontology ontology, final EntityReference database) {
    final var patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "add")
        .put("path", "/mappingSource")
        .set(
            "value",
            JsonUtils.getObjectMapper()
                .createObjectNode()
                .put("id", database.getId().toString())
                .put("type", database.getType()));
    return patch(client, ontology.getId(), patch);
  }

  static Ontology clearMappingSource(final OpenMetadataClient client, final Ontology ontology) {
    final var patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.addObject().put("op", "remove").put("path", "/mappingSource");
    return patch(client, ontology.getId(), patch);
  }

  private static Ontology patch(
      final OpenMetadataClient client, final UUID ontologyId, final Object patch) {
    return client
        .getHttpClient()
        .execute(HttpMethod.PATCH, "/v1/ontologies/" + ontologyId, patch, Ontology.class);
  }

  static EntityReference mappingSource(final OpenMetadataClient client, final Ontology ontology) {
    return client.ontologies().get(ontology.getId().toString(), "mappingSource").getMappingSource();
  }

  static OntologyMappingHealth health(
      final OpenMetadataClient client, final Ontology ontology, final String query) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologies/" + ontology.getId() + "/mappingHealth" + query,
            null,
            OntologyMappingHealth.class);
  }

  /** Each finding as its type, class and table names, the shape most assertions compare. */
  static List<String> summary(final List<OntologyMappingHealthEntry> entries) {
    return entries.stream()
        .map(
            entry ->
                "%s %s %s"
                    .formatted(
                        entry.getType().value(),
                        entry.getConcept() == null ? "-" : entry.getConcept().getName(),
                        entry.getAsset() == null ? "-" : entry.getAsset().getName()))
        .toList();
  }
}
