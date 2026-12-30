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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntry;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.BoundTable;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Context;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Identity;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Progress;

/** The advice about sensitive key columns and about columns whose type cannot hold a property. */
class OntologyMappingAdviceRulesTest {
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
  private static final EntityReference SALES = reference("database", "sales");
  private static final EntityReference CUSTOMER = reference("ontologyConcept", "Customer");

  @Test
  void aTaggedKeyColumnIsReportedAndAnUntaggedOneIsNot() {
    final Table table =
        table(
            "customers",
            column("id", ColumnDataType.BIGINT),
            tagged(column("email", ColumnDataType.VARCHAR), "PII.Sensitive"));

    assertEquals(
        List.of("sensitiveKeyColumn [email]"),
        advice(table, OntologyBindingRole.IDENTITY, List.of(List.of("email")), List.of()));
    assertEquals(
        List.of(), advice(table, OntologyBindingRole.IDENTITY, List.of(List.of("id")), List.of()));
  }

  @Test
  void aKeyColumnUnderATaggedParentIsReportedAndSoIsAKeyThatCoversATaggedChild() {
    final Table table =
        table(
            "customers",
            tagged(
                column("contact", ColumnDataType.STRUCT)
                    .withChildren(List.of(column("phone", ColumnDataType.VARCHAR))),
                "PII.Sensitive"),
            column("profile", ColumnDataType.STRUCT)
                .withChildren(
                    List.of(tagged(column("ssn", ColumnDataType.VARCHAR), "PII.Sensitive"))));

    assertEquals(
        List.of("sensitiveKeyColumn [contact, phone]"),
        advice(
            table, OntologyBindingRole.IDENTITY, List.of(List.of("contact", "phone")), List.of()));
    assertEquals(
        List.of("sensitiveKeyColumn [profile]"),
        advice(table, OntologyBindingRole.IDENTITY, List.of(List.of("profile")), List.of()));
    assertEquals(
        List.of(),
        advice(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(List.of("profile", "missing")),
            List.of()));
  }

  @Test
  void aTaggedTableReportsEveryKeyColumnInKeyOrder() {
    final Table table =
        tagged(
            table(
                "customers",
                column("tenant", ColumnDataType.VARCHAR),
                column("id", ColumnDataType.BIGINT)),
            "PII.Sensitive");

    assertEquals(
        List.of("sensitiveKeyColumn [id]", "sensitiveKeyColumn [tenant]"),
        advice(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(List.of("id"), List.of("tenant")),
            List.of()));
  }

  @Test
  void aKeyOfTwoColumnsWithOneTaggedReportsThatColumnOnly() {
    final Table table =
        table(
            "customers",
            column("tenant", ColumnDataType.VARCHAR),
            tagged(column("id", ColumnDataType.BIGINT), "PII.Sensitive"));

    assertEquals(
        List.of("sensitiveKeyColumn [id]"),
        advice(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(List.of("tenant"), List.of("id")),
            List.of()));
  }

  @Test
  void aContributingTableIsCheckedAndABindingWithNoRoleIsNot() {
    final Table table =
        table("customers", tagged(column("id", ColumnDataType.BIGINT), "PII.Sensitive"));

    assertEquals(
        List.of("sensitiveKeyColumn [id]"),
        advice(table, OntologyBindingRole.CONTRIBUTING, List.of(List.of("id")), List.of()));
    assertEquals(List.of(), advice(table, null, List.of(List.of("id")), List.of()));
  }

  @Test
  void aKeyColumnThatWasDroppedIsNoFinding() {
    final Table table =
        tagged(table("customers", column("id", ColumnDataType.BIGINT)), "PII.Sensitive");

    assertEquals(
        List.of(),
        advice(table, OntologyBindingRole.IDENTITY, List.of(List.of("gone")), List.of()));
  }

  @Test
  void otherTagsAreNotSensitive() {
    final Table table =
        tagged(
            table(
                "customers",
                tagged(
                    column("id", ColumnDataType.BIGINT),
                    "PII.NonSensitive",
                    "Tier.Tier1",
                    "PII.SensitiveData")),
            "PII.NonSensitive");

    assertEquals(
        List.of(), advice(table, OntologyBindingRole.IDENTITY, List.of(List.of("id")), List.of()));
  }

  @ParameterizedTest(name = "{0} against {1} is a mismatch: {2}")
  @CsvSource(
      delimiter = ',',
      value = {
        "integer,INT,false",
        "integer,VARCHAR,true",
        "integer,DATE,true",
        "integer,TIMESTAMP,true",
        "integer,TIME,true",
        "integer,BOOLEAN,true",
        "integer,BIT,true",
        "integer,JSON,false",
        "integer,UNKNOWN,false",
        "int,INT,false",
        "int,VARCHAR,true",
        "int,DATE,true",
        "int,TIMESTAMP,true",
        "int,TIME,true",
        "int,BOOLEAN,true",
        "int,BIT,true",
        "int,JSON,false",
        "int,UNKNOWN,false",
        "long,INT,false",
        "long,VARCHAR,true",
        "long,DATE,true",
        "long,TIMESTAMP,true",
        "long,TIME,true",
        "long,BOOLEAN,true",
        "long,BIT,true",
        "long,JSON,false",
        "long,UNKNOWN,false",
        "short,INT,false",
        "short,VARCHAR,true",
        "short,DATE,true",
        "short,TIMESTAMP,true",
        "short,TIME,true",
        "short,BOOLEAN,true",
        "short,BIT,true",
        "short,JSON,false",
        "short,UNKNOWN,false",
        "byte,INT,false",
        "byte,VARCHAR,true",
        "byte,DATE,true",
        "byte,TIMESTAMP,true",
        "byte,TIME,true",
        "byte,BOOLEAN,true",
        "byte,BIT,true",
        "byte,JSON,false",
        "byte,UNKNOWN,false",
        "nonNegativeInteger,INT,false",
        "nonNegativeInteger,VARCHAR,true",
        "nonNegativeInteger,DATE,true",
        "nonNegativeInteger,TIMESTAMP,true",
        "nonNegativeInteger,TIME,true",
        "nonNegativeInteger,BOOLEAN,true",
        "nonNegativeInteger,BIT,true",
        "nonNegativeInteger,JSON,false",
        "nonNegativeInteger,UNKNOWN,false",
        "positiveInteger,INT,false",
        "positiveInteger,VARCHAR,true",
        "positiveInteger,DATE,true",
        "positiveInteger,TIMESTAMP,true",
        "positiveInteger,TIME,true",
        "positiveInteger,BOOLEAN,true",
        "positiveInteger,BIT,true",
        "positiveInteger,JSON,false",
        "positiveInteger,UNKNOWN,false",
        "negativeInteger,INT,false",
        "negativeInteger,VARCHAR,true",
        "negativeInteger,DATE,true",
        "negativeInteger,TIMESTAMP,true",
        "negativeInteger,TIME,true",
        "negativeInteger,BOOLEAN,true",
        "negativeInteger,BIT,true",
        "negativeInteger,JSON,false",
        "negativeInteger,UNKNOWN,false",
        "nonPositiveInteger,INT,false",
        "nonPositiveInteger,VARCHAR,true",
        "nonPositiveInteger,DATE,true",
        "nonPositiveInteger,TIMESTAMP,true",
        "nonPositiveInteger,TIME,true",
        "nonPositiveInteger,BOOLEAN,true",
        "nonPositiveInteger,BIT,true",
        "nonPositiveInteger,JSON,false",
        "nonPositiveInteger,UNKNOWN,false",
        "unsignedLong,INT,false",
        "unsignedLong,VARCHAR,true",
        "unsignedLong,DATE,true",
        "unsignedLong,TIMESTAMP,true",
        "unsignedLong,TIME,true",
        "unsignedLong,BOOLEAN,true",
        "unsignedLong,BIT,true",
        "unsignedLong,JSON,false",
        "unsignedLong,UNKNOWN,false",
        "unsignedInt,INT,false",
        "unsignedInt,VARCHAR,true",
        "unsignedInt,DATE,true",
        "unsignedInt,TIMESTAMP,true",
        "unsignedInt,TIME,true",
        "unsignedInt,BOOLEAN,true",
        "unsignedInt,BIT,true",
        "unsignedInt,JSON,false",
        "unsignedInt,UNKNOWN,false",
        "unsignedShort,INT,false",
        "unsignedShort,VARCHAR,true",
        "unsignedShort,DATE,true",
        "unsignedShort,TIMESTAMP,true",
        "unsignedShort,TIME,true",
        "unsignedShort,BOOLEAN,true",
        "unsignedShort,BIT,true",
        "unsignedShort,JSON,false",
        "unsignedShort,UNKNOWN,false",
        "unsignedByte,INT,false",
        "unsignedByte,VARCHAR,true",
        "unsignedByte,DATE,true",
        "unsignedByte,TIMESTAMP,true",
        "unsignedByte,TIME,true",
        "unsignedByte,BOOLEAN,true",
        "unsignedByte,BIT,true",
        "unsignedByte,JSON,false",
        "unsignedByte,UNKNOWN,false",
        "decimal,INT,false",
        "decimal,VARCHAR,true",
        "decimal,DATE,true",
        "decimal,TIMESTAMP,true",
        "decimal,TIME,true",
        "decimal,BOOLEAN,true",
        "decimal,BIT,true",
        "decimal,JSON,false",
        "decimal,UNKNOWN,false",
        "float,INT,false",
        "float,VARCHAR,true",
        "float,DATE,true",
        "float,TIMESTAMP,true",
        "float,TIME,true",
        "float,BOOLEAN,true",
        "float,BIT,true",
        "float,JSON,false",
        "float,UNKNOWN,false",
        "double,INT,false",
        "double,VARCHAR,true",
        "double,DATE,true",
        "double,TIMESTAMP,true",
        "double,TIME,true",
        "double,BOOLEAN,true",
        "double,BIT,true",
        "double,JSON,false",
        "double,UNKNOWN,false",
        "date,INT,true",
        "date,VARCHAR,true",
        "date,DATE,false",
        "date,TIMESTAMP,false",
        "date,TIME,true",
        "date,BOOLEAN,true",
        "date,BIT,true",
        "date,JSON,false",
        "date,UNKNOWN,false",
        "dateTime,INT,true",
        "dateTime,VARCHAR,true",
        "dateTime,DATE,false",
        "dateTime,TIMESTAMP,false",
        "dateTime,TIME,true",
        "dateTime,BOOLEAN,true",
        "dateTime,BIT,true",
        "dateTime,JSON,false",
        "dateTime,UNKNOWN,false",
        "dateTimeStamp,INT,true",
        "dateTimeStamp,VARCHAR,true",
        "dateTimeStamp,DATE,false",
        "dateTimeStamp,TIMESTAMP,false",
        "dateTimeStamp,TIME,true",
        "dateTimeStamp,BOOLEAN,true",
        "dateTimeStamp,BIT,true",
        "dateTimeStamp,JSON,false",
        "dateTimeStamp,UNKNOWN,false",
        "time,INT,true",
        "time,VARCHAR,true",
        "time,DATE,false",
        "time,TIMESTAMP,false",
        "time,TIME,false",
        "time,BOOLEAN,true",
        "time,BIT,true",
        "time,JSON,false",
        "time,UNKNOWN,false",
        "boolean,INT,false",
        "boolean,VARCHAR,true",
        "boolean,DATE,true",
        "boolean,TIMESTAMP,true",
        "boolean,TIME,true",
        "boolean,BOOLEAN,false",
        "boolean,BIT,false",
        "boolean,JSON,false",
        "boolean,UNKNOWN,false",
        "string,INT,false",
        "string,VARCHAR,false",
        "string,DATE,false",
        "string,TIMESTAMP,false",
        "string,TIME,false",
        "string,BOOLEAN,false",
        "string,BIT,false",
        "string,JSON,false",
        "string,UNKNOWN,false",
        "anyURI,INT,false",
        "anyURI,VARCHAR,false",
        "anyURI,DATE,false",
        "anyURI,TIMESTAMP,false",
        "anyURI,TIME,false",
        "anyURI,BOOLEAN,false",
        "anyURI,BIT,false",
        "anyURI,JSON,false",
        "anyURI,UNKNOWN,false",
        "duration,INT,false",
        "duration,VARCHAR,false",
        "duration,DATE,false",
        "duration,TIMESTAMP,false",
        "duration,TIME,false",
        "duration,BOOLEAN,false",
        "duration,BIT,false",
        "duration,JSON,false",
        "duration,UNKNOWN,false",
        "hexBinary,INT,false",
        "hexBinary,VARCHAR,false",
        "hexBinary,DATE,false",
        "hexBinary,TIMESTAMP,false",
        "hexBinary,TIME,false",
        "hexBinary,BOOLEAN,false",
        "hexBinary,BIT,false",
        "hexBinary,JSON,false",
        "hexBinary,UNKNOWN,false",
        "gYear,INT,false",
        "gYear,VARCHAR,false",
        "gYear,DATE,false",
        "gYear,TIMESTAMP,false",
        "gYear,TIME,false",
        "gYear,BOOLEAN,false",
        "gYear,BIT,false",
        "gYear,JSON,false",
        "gYear,UNKNOWN,false",
      })
  void aColumnTypeIsCheckedAgainstTheDatatypeOfItsProperty(
      final String datatype, final ColumnDataType type, final boolean mismatch) {
    final Table table = table("customers", column("c", type));
    final OntologyProperty property = dataProperty("p", XSD + datatype);

    assertEquals(
        mismatch ? List.of("columnTypeMismatch [c] " + type + " " + XSD + datatype) : List.of(),
        advice(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(),
            List.of(binding(property, "c")),
            property));
  }

  @ParameterizedTest
  @CsvSource({"VARCHAR,true", "INT,true", "DATE,false", "TIMESTAMP,false", "DATETIME,false"})
  void aColumnTypeIsCheckedAgainstThePlatformDateType(
      final ColumnDataType type, final boolean mismatch) {
    final Table table = table("customers", column("c", type));
    final OntologyProperty property = dataProperty("p", OwlDatatypeSupport.DATE.toString());

    assertEquals(
        mismatch
            ? List.of("columnTypeMismatch [c] " + type + " " + OwlDatatypeSupport.DATE)
            : List.of(),
        advice(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(),
            List.of(binding(property, "c")),
            property));
  }

  @Test
  void aPropertyWithNoSingleDatatypeIsNeverChecked() {
    final Table table = table("customers", column("c", ColumnDataType.VARCHAR));
    final OntologyProperty noRange = dataProperty("noRange");
    final OntologyProperty twoRanges = dataProperty("twoRanges", XSD + "integer", XSD + "decimal");
    final OntologyProperty classRange = dataProperty("classRange", "urn:Customer");
    final OntologyProperty relation =
        property("relation", OntologyPropertyKind.OBJECT)
            .withRange(List.of(URI.create(XSD + "integer")));

    for (final OntologyProperty property : List.of(noRange, twoRanges, classRange, relation)) {
      assertEquals(
          List.of(),
          advice(
              table,
              OntologyBindingRole.IDENTITY,
              List.of(),
              List.of(binding(property, "c")),
              property),
          property.getName());
    }
  }

  @Test
  void aColumnThatWasDroppedAndADeprecatedPropertyAreHandledLikeAnyOther() {
    final Table table = table("customers", column("c", ColumnDataType.VARCHAR));
    final OntologyProperty deprecated = dataProperty("old", XSD + "integer").withDeprecated(true);

    assertEquals(
        List.of("columnTypeMismatch [c] VARCHAR " + XSD + "integer"),
        advice(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(),
            List.of(binding(deprecated, "c")),
            deprecated));
    assertEquals(
        List.of(),
        advice(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(),
            List.of(binding(deprecated, "gone")),
            deprecated));
  }

  @Test
  void aPropertyTheCallerMayNotViewGivesNoTypeFinding() {
    final Table table = table("customers", column("c", ColumnDataType.VARCHAR));
    final OntologyProperty hidden = dataProperty("hidden", XSD + "integer");

    assertEquals(
        List.of(),
        advice(table, OntologyBindingRole.IDENTITY, List.of(), List.of(binding(hidden, "c"))));
  }

  @Test
  void theFindingsOfOneTableComeInTheOrderExistingThenSensitiveKeysThenTypes() {
    final Table customers = table("customers", column("id", ColumnDataType.BIGINT));
    final Table table =
        tagged(
            table(
                "orders",
                column("tenant", ColumnDataType.VARCHAR),
                column("order_id", ColumnDataType.BIGINT),
                column("customer_id", ColumnDataType.BIGINT),
                column("placed", ColumnDataType.VARCHAR),
                column("quantity", ColumnDataType.VARCHAR)),
            "PII.Sensitive");
    final OntologyProperty placedBy = property("placedBy", OntologyPropertyKind.OBJECT);
    final OntologyProperty placedOn = dataProperty("placedOn", XSD + "dateTime");
    final OntologyProperty quantity = dataProperty("quantity", XSD + "integer");
    final OntologyColumnJoin inferred =
        new OntologyColumnJoin()
            .withTargetAssetId(customers.getId())
            .withStatus(OntologyJoinStatus.INFERRED)
            .withOn(
                List.of(
                    new OntologyJoinColumnPair()
                        .withChild(List.of("customer_id"))
                        .withParent(List.of("id"))));
    final BindingRow row =
        row(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(List.of("tenant"), List.of("order_id")),
            List.of(
                binding(placedOn, "placed"),
                binding(placedBy, "customer_id").withJoin(inferred),
                binding(quantity, "quantity")));

    final var entries =
        OntologyMappingHealthRules.check(
                List.of(new BoundTable(row, CUSTOMER, table)),
                new Context(
                    null,
                    Map.of(CUSTOMER.getId(), new Identity(row, table)),
                    Map.of(
                        placedBy.getId(),
                        placedBy,
                        placedOn.getId(),
                        placedOn,
                        quantity.getId(),
                        quantity),
                    Map.of(customers.getId(), customers)),
                Progress.start())
            .entries();

    assertEquals(
        List.of(
            "joinNotConfirmed [customer_id]",
            "sensitiveKeyColumn [tenant]",
            "sensitiveKeyColumn [order_id]",
            "columnTypeMismatch [placed]",
            "columnTypeMismatch [quantity]"),
        entries.stream()
            .map(entry -> entry.getType().value() + " " + entry.getColumnPath())
            .toList());
  }

  @Test
  void theEntriesCarryTheFieldsTheirTypesPromise() {
    final Table table =
        table(
            "customers",
            tagged(column("id", ColumnDataType.BIGINT), "PII.Sensitive"),
            column("age", ColumnDataType.VARCHAR));
    final OntologyProperty age = dataProperty("age", XSD + "integer");
    final BindingRow row =
        row(
            table,
            OntologyBindingRole.IDENTITY,
            List.of(List.of("id")),
            List.of(binding(age, "age")));

    final List<OntologyMappingHealthEntry> entries =
        OntologyMappingHealthRules.check(
                List.of(new BoundTable(row, CUSTOMER, table)),
                new Context(
                    null,
                    Map.of(CUSTOMER.getId(), new Identity(row, table)),
                    Map.of(age.getId(), age),
                    Map.of()),
                Progress.start())
            .entries();

    assertEquals(
        "{\"type\":\"sensitiveKeyColumn\",\"concept\":\"Customer\",\"asset\":\"customers\","
            + "\"columnPath\":[\"id\"]}",
        render(entries.get(0)));
    assertEquals(
        "{\"type\":\"columnTypeMismatch\",\"concept\":\"Customer\",\"asset\":\"customers\","
            + "\"property\":\"age\",\"columnPath\":[\"age\"],\"dataType\":\"VARCHAR\","
            + "\"propertyDatatype\":\"http://www.w3.org/2001/XMLSchema#integer\"}",
        render(entries.get(1)));
  }

  private static String render(final OntologyMappingHealthEntry entry) {
    final StringBuilder json = new StringBuilder("{\"type\":\"" + entry.getType().value() + "\"");
    json.append(",\"concept\":\"").append(entry.getConcept().getName()).append("\"");
    json.append(",\"asset\":\"").append(entry.getAsset().getName()).append("\"");
    if (entry.getProperty() != null) {
      json.append(",\"property\":\"").append(entry.getProperty().getName()).append("\"");
    }
    json.append(",\"columnPath\":[\"")
        .append(String.join("\",\"", entry.getColumnPath()))
        .append("\"]");
    if (entry.getDataType() != null) {
      json.append(",\"dataType\":\"").append(entry.getDataType()).append("\"");
    }
    if (entry.getPropertyDatatype() != null) {
      json.append(",\"propertyDatatype\":\"").append(entry.getPropertyDatatype()).append("\"");
    }
    return json.append("}").toString();
  }

  /**
   * The sensitive-key and type findings of one table bound to Customer, as the type, the column
   * path, and for a type finding the column type and the datatype. Properties listed in {@code
   * visible} are the ones the caller may view.
   */
  private static List<String> advice(
      final Table table,
      final OntologyBindingRole role,
      final List<List<String>> key,
      final List<OntologyColumnBinding> columns,
      final OntologyProperty... visible) {
    final BindingRow row = row(table, role, key, columns);
    final Map<UUID, OntologyProperty> properties = new java.util.HashMap<>();
    for (final OntologyProperty property : visible) {
      properties.put(property.getId(), property);
    }
    return OntologyMappingHealthRules.check(
            List.of(new BoundTable(row, CUSTOMER, table)),
            new Context(
                null, Map.of(CUSTOMER.getId(), new Identity(row, table)), properties, Map.of()),
            Progress.start())
        .entries()
        .stream()
        .filter(
            entry ->
                entry.getType().value().equals("sensitiveKeyColumn")
                    || entry.getType().value().equals("columnTypeMismatch"))
        .map(
            entry ->
                entry.getPropertyDatatype() == null
                    ? entry.getType().value() + " " + entry.getColumnPath()
                    : entry.getType().value()
                        + " "
                        + entry.getColumnPath()
                        + " "
                        + entry.getDataType()
                        + " "
                        + entry.getPropertyDatatype())
        .toList();
  }

  private static BindingRow row(
      final Table table,
      final OntologyBindingRole role,
      final List<List<String>> key,
      final List<OntologyColumnBinding> columns) {
    return new BindingRow(
        CUSTOMER.getId(),
        table.getId(),
        OntologyBindingAssetType.TABLE,
        "hash",
        columns,
        role,
        key,
        null);
  }

  private static OntologyColumnBinding binding(
      final OntologyProperty property, final String column) {
    return new OntologyColumnBinding()
        .withPropertyId(property.getId())
        .withColumnPath(List.of(column));
  }

  private static OntologyProperty dataProperty(final String name, final String... range) {
    return property(name, OntologyPropertyKind.DATA)
        .withRange(java.util.Arrays.stream(range).map(URI::create).toList());
  }

  private static OntologyProperty property(final String name, final OntologyPropertyKind kind) {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withName(name)
        .withKind(kind)
        .withFullyQualifiedName("ontology." + name);
  }

  private static Table table(final String name, final Column... columns) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("service.sales.public." + name)
        .withDatabase(SALES)
        .withColumns(List.of(columns))
        .withTags(List.of());
  }

  private static Table tagged(final Table table, final String tag) {
    return table.withTags(List.of(new TagLabel().withTagFQN(tag)));
  }

  private static Column tagged(final Column column, final String... tags) {
    return column.withTags(
        java.util.Arrays.stream(tags).map(tag -> new TagLabel().withTagFQN(tag)).toList());
  }

  private static Column column(final String name, final ColumnDataType type) {
    return new Column().withName(name).withDataType(type);
  }

  private static EntityReference reference(final String type, final String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(type).withName(name);
  }
}
