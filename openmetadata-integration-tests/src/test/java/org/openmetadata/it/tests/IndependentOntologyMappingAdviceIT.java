/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.health;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.summary;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntry;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * The mapping health read advises on a key column whose data is masked and on a column whose type
 * cannot hold the datatype of its property, for the tables and properties the caller may view.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyMappingAdviceIT extends BaseOntologyApprovalIT {
  private static final String INTEGER = "http://www.w3.org/2001/XMLSchema#integer";
  private static final String SENSITIVE = "PII.Sensitive";

  @Test
  void anEditorSeesTheSensitiveKeyAndTheColumnTypeThatCannotHoldItsProperty(
      final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final Table customers = customers(schema(ns), "customers", tag(SENSITIVE));
    final var age = integerProperty(ontology, customer, "age");
    put(
        admin(),
        customer,
        binding(customers, OntologyBindingRole.IDENTITY, "email")
            .withColumns(List.of(column(age, "age"))),
        0L);

    final var entries = health(admin(), ontology, "").getEntries();

    assertEquals(
        List.of("sensitiveKeyColumn Customer customers", "columnTypeMismatch Customer customers"),
        summary(entries));
    assertEquals(
        "{\"type\":\"sensitiveKeyColumn\",\"concept\":\"Customer\",\"asset\":\"customers\","
            + "\"columnPath\":[\"email\"]}",
        json(entries.get(0)));
    assertEquals(
        "{\"type\":\"columnTypeMismatch\",\"concept\":\"Customer\",\"asset\":\"customers\","
            + "\"property\":\"age\",\"columnPath\":[\"age\"],\"dataType\":\"VARCHAR\","
            + "\"propertyDatatype\":\""
            + INTEGER
            + "\"}",
        json(entries.get(1)));
  }

  @Test
  void aTableTagIsEnoughAndRemovingTheTagRemovesTheFinding(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final Table customers = customers(schema(ns), "customers", tag(SENSITIVE));
    put(admin(), customer, binding(customers, OntologyBindingRole.IDENTITY, "email", "id"), 0L);

    assertEquals(
        List.of("sensitiveKeyColumn Customer customers", "sensitiveKeyColumn Customer customers"),
        summary(health(admin(), ontology, "").getEntries()));

    admin()
        .tables()
        .patch(
            customers.getId(),
            JsonUtils.getObjectMapper()
                .createArrayNode()
                .add(JsonUtils.valueToTree(Map.of("op", "remove", "path", "/tags/0"))));

    assertEquals(List.of(), summary(health(admin(), ontology, "").getEntries()));
  }

  @Test
  void aBindingWithATaggedKeyStillWritesAndTheFindingFollowsTheTag(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final Table customers = customers(schema(ns), "customers");

    final var written =
        put(admin(), customer, binding(customers, OntologyBindingRole.IDENTITY, "email"), 0L);

    assertEquals(OntologyBindingRole.IDENTITY, written.getAssets().getFirst().getRole());
    assertEquals(List.of(List.of("email")), written.getAssets().getFirst().getSubjectKey());
    assertEquals(List.of(), summary(health(admin(), ontology, "").getEntries()));

    admin()
        .tables()
        .patch(
            customers.getId(),
            JsonUtils.getObjectMapper()
                .createArrayNode()
                .add(
                    JsonUtils.valueToTree(
                        Map.of(
                            "op", "add", "path", "/columns/0/tags/-", "value", tag(SENSITIVE)))));
    final var rewritten =
        put(admin(), customer, binding(customers, OntologyBindingRole.IDENTITY, "email"), 1L);

    assertEquals(OntologyBindingRole.IDENTITY, rewritten.getAssets().getFirst().getRole());
    assertEquals(
        List.of("sensitiveKeyColumn Customer customers"),
        summary(health(admin(), ontology, "").getEntries()));

    admin()
        .tables()
        .patch(
            customers.getId(),
            JsonUtils.getObjectMapper()
                .createArrayNode()
                .add(JsonUtils.valueToTree(Map.of("op", "remove", "path", "/columns/0/tags/0"))));

    assertEquals(List.of(), summary(health(admin(), ontology, "").getEntries()));
  }

  @Test
  void aReaderDeniedTheTableSeesNeitherFinding(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var age = integerProperty(ontology, customer, "age");
    final DatabaseSchema schema = schema(ns);
    try (var fixtures = new RdfAccessFixtures("adviceTable" + ns.shortPrefix())) {
      final var reader = OntologyBindingFixtures.ownerReader(fixtures, Entity.TABLE);
      final Table hidden = customers(schema, "customers", tag(SENSITIVE));
      put(
          admin(),
          customer,
          binding(hidden, OntologyBindingRole.IDENTITY, "email")
              .withColumns(List.of(column(age, "age"))),
          0L);

      assertEquals(List.of(), health(reader, ontology, "").getEntries());
      assertEquals(
          List.of("sensitiveKeyColumn Customer customers", "columnTypeMismatch Customer customers"),
          summary(health(admin(), ontology, "").getEntries()));
    }
  }

  @Test
  void aReaderDeniedThePropertySeesTheSensitiveKeyAndNoColumnTypeFinding(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final Table customers = customers(schema(ns), "customers", tag(SENSITIVE));
    try (var fixtures = new RdfAccessFixtures("adviceProperty" + ns.shortPrefix())) {
      final var reader = OntologyBindingFixtures.ownerReader(fixtures, Entity.ONTOLOGY_PROPERTY);
      final var age = integerProperty(ontology, customer, "age");
      put(
          admin(),
          customer,
          binding(customers, OntologyBindingRole.IDENTITY, "email")
              .withColumns(List.of(column(age, "age"))),
          0L);

      final var seen = summary(health(reader, ontology, "").getEntries());

      assertEquals(List.of("sensitiveKeyColumn Customer customers"), seen);
      assertEquals(
          List.of("sensitiveKeyColumn Customer customers", "columnTypeMismatch Customer customers"),
          summary(health(admin(), ontology, "").getEntries()));
    }
  }

  /** A table with an {@code id}, an {@code email} and an {@code age} column, the last two text. */
  static Table customers(
      final DatabaseSchema schema, final String name, final TagLabel... tableTags) {
    return admin()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withTags(List.of(tableTags))
                .withColumns(
                    List.of(
                        column("email", ColumnDataType.VARCHAR),
                        column("id", ColumnDataType.BIGINT),
                        column("age", ColumnDataType.VARCHAR))));
  }

  static TagLabel tag(final String fqn) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withSource(TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  static OntologyProperty integerProperty(
      final Ontology ontology, final OntologyConcept domain, final String name) {
    return admin()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(name)
                .withOntology(ontology.getFullyQualifiedName())
                .withKind(OntologyPropertyKind.DATA)
                .withDomain(List.of(domain.getIri()))
                .withRange(List.of(URI.create(INTEGER))));
  }

  /** The entry with its class, table and property references reduced to their names. */
  private static String json(final OntologyMappingHealthEntry entry) {
    final ObjectNode node = (ObjectNode) JsonUtils.valueToTree(entry);
    for (final String field : List.of("concept", "asset", "property")) {
      if (node.has(field)) {
        node.put(field, node.get(field).get("name").asText());
      }
    }
    return node.toString();
  }
}
