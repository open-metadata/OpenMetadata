package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.service.search.vector.client.EmbeddingClient;

class VectorDocBuilderNestedColumnsTest {

  private static final EmbeddingClient MOCK_CLIENT =
      new EmbeddingClientTest.MockEmbeddingClient(384);

  static {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", "table");
  }

  private static final String NESTED_COLUMNS =
      "shipping_address (Where the order ships), shipping_address.type,"
          + " shipping_address.provider (Carrier ids), id";

  @Test
  void tableChunk_carriesNestedColumnsAsDottedPathsInEmbedAndLlmContext() {
    Map<String, Object> chunk =
        VectorDocBuilder.fromEntity(shipmentsTable(), MOCK_CLIENT).getFirst();

    assertEquals(
        "table shipments. Customer shipments. Columns include " + NESTED_COLUMNS,
        chunk.get("textToEmbed"));
    String llmContext = (String) chunk.get("textToLLMContext");
    assertTrue(
        llmContext.endsWith(
            "| description: Customer shipments; columns: " + NESTED_COLUMNS + " | chunk 1/1"),
        llmContext);
  }

  @Test
  void nestedColumnDescriptions_followTheTopLevelBareNameRule() {
    Column parent =
        column("payload", "Event payload")
            .withChildren(
                List.of(
                    column("blank", "  "),
                    column("none", null),
                    column("literal", "null"),
                    column("ratio", "Split ratio")));

    assertEquals(
        "payload (Event payload), payload.blank, payload.none, payload.literal,"
            + " payload.ratio (Split ratio)",
        VectorDocBuilder.columnsToString(List.of(parent)));
  }

  @Test
  void deepNesting_isFlattenedDepthFirstInDeclarationOrder() {
    Column leaf = column("zip", "Postal code");
    Column address =
        column("address", null)
            .withChildren(
                List.of(
                    column("geo", null).withChildren(List.of(leaf, column("lat", null))),
                    column("city", null)));
    Column root = column("customer", "Buyer").withChildren(List.of(address, column("email", null)));

    assertEquals(
        "customer (Buyer), customer.address, customer.address.geo, customer.address.geo.zip"
            + " (Postal code), customer.address.geo.lat, customer.address.city, customer.email,"
            + " tail",
        VectorDocBuilder.columnsToString(List.of(root, column("tail", null))));
  }

  @Test
  void emptyChildren_areIgnoredSoFlatTablesKeepTheirTextAndFingerprint() {
    Table flat = table(List.of(column("order_id", "Order key"), column("status", null)));
    Table withEmptyChildren =
        table(
            List.of(
                column("order_id", "Order key").withChildren(new ArrayList<>()),
                column("status", null).withChildren(null)));

    assertEquals(
        "order_id (Order key), status", VectorDocBuilder.columnsToString(flat.getColumns()));
    assertEquals(
        VectorDocBuilder.buildBodyText(flat, "table"),
        VectorDocBuilder.buildBodyText(withEmptyChildren, "table"));
    assertEquals(
        VectorDocBuilder.computeFingerprintForEntity(flat),
        VectorDocBuilder.computeFingerprintForEntity(withEmptyChildren));
  }

  @Test
  void fingerprint_changesWhenANestedColumnIsAddedOrDescribed() {
    Table table = shipmentsTable();
    String before = VectorDocBuilder.computeFingerprintForEntity(table);

    table.getColumns().getFirst().getChildren().get(1).setDescription("Carrier identifiers");

    assertNotEquals(before, VectorDocBuilder.computeFingerprintForEntity(table));
  }

  @Test
  void nullAndEmptyColumns_stayAnEmptyList() {
    assertEquals("[]", VectorDocBuilder.columnsToString(null));
    assertEquals("[]", VectorDocBuilder.columnsToString(List.of()));
  }

  private static Table shipmentsTable() {
    Column shippingAddress =
        column("shipping_address", "Where the order ships")
            .withDataType(ColumnDataType.ARRAY)
            .withChildren(
                List.of(
                    column("type", null),
                    column("provider", "Carrier ids").withDataType(ColumnDataType.ARRAY)));
    return table(List.of(shippingAddress, column("id", null)));
  }

  private static Table table(List<Column> columns) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName("shipments")
        .withFullyQualifiedName("svc.db.sch.shipments")
        .withDescription("Customer shipments")
        .withColumns(columns);
  }

  private static Column column(String name, String description) {
    return new Column()
        .withName(name)
        .withDataType(ColumnDataType.STRING)
        .withDescription(description);
  }
}
