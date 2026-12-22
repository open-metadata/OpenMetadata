package org.openmetadata.service.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.EntityResource.CustomPropertyFilter;

/**
 * A caller without ViewCustomFields reads an entity without its custom property values and without
 * the change entries that carry them
 * (ADR:2026-12-03-custom-property-values-need-view-custom-fields).
 */
class CustomPropertyFilterTest {

  @Test
  void leavesOutTheValuesAndTheirChangeEntriesAndKeepsTheRest() {
    Table table = tableWithValues();

    CustomPropertyFilter.remove(table);

    assertNull(table.getExtension());
    assertEquals(List.of("description"), names(table.getChangeDescription().getFieldsUpdated()));
    assertTrue(table.getChangeDescription().getFieldsAdded().isEmpty());
    assertEquals(
        List.of("tags"), names(table.getIncrementalChangeDescription().getFieldsDeleted()));
  }

  @Test
  void aStoredVersionIsLeftOutTheSameWay() {
    String version = JsonUtils.pojoToJson(tableWithValues());

    Table shown =
        JsonUtils.readValue(CustomPropertyFilter.remove(version, Table.class), Table.class);

    assertNull(shown.getExtension());
    assertFalse(CustomPropertyFilter.hasCustomProperties(shown));
    assertEquals("orders", shown.getName());
  }

  @Test
  void anEntityCarriesValuesThroughItsChangeEntriesAlone() {
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withChangeDescription(
                new ChangeDescription().withFieldsUpdated(List.of(change("extension.costCenter"))));

    assertTrue(CustomPropertyFilter.hasCustomProperties(table));
    assertFalse(CustomPropertyFilter.hasCustomProperties(new Table().withId(UUID.randomUUID())));
  }

  @Test
  void aFieldMerelyStartingWithExtensionIsKept() {
    Table table =
        new Table()
            .withChangeDescription(
                new ChangeDescription().withFieldsUpdated(List.of(change("extensionNotes"))));

    CustomPropertyFilter.remove(table);

    assertEquals(List.of("extensionNotes"), names(table.getChangeDescription().getFieldsUpdated()));
  }

  private static Table tableWithValues() {
    return new Table()
        .withId(UUID.randomUUID())
        .withName("orders")
        .withExtension(Map.of("costCenter", "FIN-042"))
        .withChangeDescription(
            new ChangeDescription()
                .withFieldsAdded(List.of(change("extension")))
                .withFieldsUpdated(List.of(change("extension.costCenter"), change("description"))))
        .withIncrementalChangeDescription(
            new ChangeDescription()
                .withFieldsDeleted(List.of(change("extension.costCenter"), change("tags"))));
  }

  private static FieldChange change(String name) {
    return new FieldChange().withName(name).withNewValue("FIN-042");
  }

  private static List<String> names(List<FieldChange> entries) {
    return entries.stream().map(FieldChange::getName).toList();
  }
}
