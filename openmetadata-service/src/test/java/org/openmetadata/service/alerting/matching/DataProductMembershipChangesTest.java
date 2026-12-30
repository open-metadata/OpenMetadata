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

package org.openmetadata.service.alerting.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.BadRequestException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.definition.AlertCatalog;
import org.openmetadata.service.alerting.definition.AlertConditions;
import org.openmetadata.service.alerting.definition.EventsSubscriptionRegistry;

class DataProductMembershipChangesTest {
  private static final String PRODUCT_A = "99bd5e65-8e02-4ed8-b602-64edfc3bd151";
  private static final String PRODUCT_B = "0249bdc8-ab92-4935-9d8b-5501669a2c39";
  private static final String PRODUCT_C = "4097ac77-f9de-4071-a820-ad92763710b3";
  private static final String ALL_FILTER = "filterByAnyDataProductMembershipChange";
  private static final String SELECTED_FILTER = "filterBySelectedDataProductMembershipChange";
  private static final String ALL_UPDATES = "filterByAnyDataProductAssetUpdate";
  private static final String SELECTED_UPDATES = "filterBySelectedDataProductAssetUpdate";

  @BeforeAll
  static void loadCatalog() {
    EventsSubscriptionRegistry.initialize(AlertCatalog.load());
  }

  @Test
  void allProductsMatchesAnAssetAdditionAndASchemaRemoval() {
    FilteringRules filter = compile(ALL_FILTER, List.of());
    assertTrue(matches(filter, added(Entity.TABLE, PRODUCT_A)));
    assertTrue(
        matches(
            filter,
            updated(
                Entity.DATABASE_SCHEMA,
                new ChangeDescription()
                    .withFieldsDeleted(List.of(delta().withOldValue(refs(PRODUCT_B)))))));
  }

  @Test
  void selectedProductsMatchesChangedIdsNotTheRestOfTheAsset() {
    FilteringRules filter = compile(SELECTED_FILTER, List.of(PRODUCT_A, PRODUCT_B));
    assertTrue(matches(filter, added(Entity.TOPIC, PRODUCT_B)));
    assertFalse(matches(filter, added(Entity.TABLE, PRODUCT_C)));
  }

  @Test
  void aReplacementMatchesBothSidesButNotUnchangedMemberships() {
    ChangeEvent event =
        updated(
            Entity.TABLE,
            new ChangeDescription()
                .withFieldsUpdated(
                    List.of(
                        delta()
                            .withOldValue(refs(PRODUCT_A, PRODUCT_C))
                            .withNewValue(refs(PRODUCT_B, PRODUCT_C)))));
    assertTrue(matches(compile(SELECTED_FILTER, List.of(PRODUCT_A)), event));
    assertTrue(matches(compile(SELECTED_FILTER, List.of(PRODUCT_B)), event));
    assertFalse(matches(compile(SELECTED_FILTER, List.of(PRODUCT_C)), event));
  }

  @Test
  void ignoresReordersAndChangesToRelatedReferenceNames() {
    ChangeEvent event =
        updated(
            Entity.TABLE,
            new ChangeDescription()
                .withFieldsUpdated(
                    List.of(
                        delta()
                            .withOldValue(refs(PRODUCT_A, PRODUCT_B))
                            .withNewValue(
                                List.of(
                                    Map.of("id", PRODUCT_B, "name", "renamed"),
                                    Map.of("id", PRODUCT_A))))));
    assertFalse(matches(compile(ALL_FILTER, List.of()), event));
  }

  @Test
  void ignoresUnrelatedFieldsUnassignedLifecycleEventsAndTaskEvents() {
    FilteringRules filter = compile(ALL_FILTER, List.of());
    assertFalse(
        matches(
            filter,
            updated(
                Entity.TABLE,
                new ChangeDescription()
                    .withFieldsAdded(
                        List.of(
                            new FieldChange().withName("description").withNewValue("updated"))))));
    assertFalse(
        matches(filter, added(Entity.TABLE, PRODUCT_A).withEventType(EventType.ENTITY_CREATED)));
    assertFalse(matches(filter, added(Entity.DATA_PRODUCT, PRODUCT_A)));
    assertFalse(
        matches(filter, added(Entity.THREAD, PRODUCT_A).withEventType(EventType.THREAD_CREATED)));
  }

  @ParameterizedTest
  @EnumSource(
      value = EventType.class,
      names = {"ENTITY_CREATED", "ENTITY_SOFT_DELETED", "ENTITY_DELETED", "ENTITY_RESTORED"})
  void lifecycleEventsMatchProductIdsFromTheirSnapshots(EventType type) {
    var all = compile(ALL_FILTER, List.of());
    var selected = compile(SELECTED_FILTER, List.of(PRODUCT_A));
    var other = compile(SELECTED_FILTER, List.of(PRODUCT_C));
    var event =
        new ChangeEvent()
            .withEntityType(Entity.TABLE)
            .withEventType(type)
            .withEntity(
                JsonUtils.pojoToJson(
                    Map.of(
                        "dataProducts",
                        List.of(Map.of("id", PRODUCT_A), Map.of("id", PRODUCT_B)))));
    assertTrue(matches(all, event));
    assertTrue(matches(selected, event));
    assertFalse(matches(other, event));
    assertFalse(
        matches(
            all,
            event.withEntity(
                Map.of("dataProducts", List.of(Map.of("id", PRODUCT_A, "inherited", true))))));
    assertFalse(matches(selected, event));
    event.withEntity(
        Map.of(
            "dataProducts",
            List.of(
                Map.of("id", PRODUCT_A, "inherited", true),
                Map.of("id", PRODUCT_B, "inherited", false))));
    assertTrue(matches(all, event));
    assertFalse(matches(selected, event));
    assertTrue(matches(compile(SELECTED_FILTER, List.of(PRODUCT_B)), event));
    assertFalse(matches(all, event.withEntity(Map.of("dataProducts", List.of()))));
    var invalidRefs = List.of(Map.of("id", 1), Map.of("id", " "), Map.of());
    assertFalse(matches(all, event.withEntity(Map.of("dataProducts", invalidRefs))));
    assertFalse(matches(all, event.withEntity(Map.of("dataProducts", Map.of("id", PRODUCT_A)))));
    assertFalse(matches(all, event.withEntity("{")));
    assertFalse(matches(all, event.withEntity(null)));
  }

  @Test
  void membershipUpdateAlsoMatchesTheCurrentProductsAssetUpdateFilter() {
    var update =
        added(Entity.TABLE, PRODUCT_A)
            .withEntity(Map.of("dataProducts", List.of(Map.of("id", PRODUCT_A))));
    assertTrue(matches(compile(SELECTED_FILTER, List.of(PRODUCT_A)), update));
    assertTrue(matches(compile(SELECTED_UPDATES, List.of(PRODUCT_A)), update));
    assertFalse(matches(compile(SELECTED_UPDATES, List.of(PRODUCT_B)), update));
  }

  @Test
  void assetUpdateFiltersAreSeparateFromMembershipDeltaFilters() {
    var update =
        updated(
                Entity.TABLE,
                new ChangeDescription()
                    .withFieldsAdded(
                        List.of(new FieldChange().withName("columns").withNewValue("new column"))))
            .withEntity(Map.of("dataProducts", List.of(Map.of("id", PRODUCT_A)), "deleted", false));
    assertFalse(matches(compile(ALL_FILTER, List.of()), update));
    assertTrue(matches(compile(ALL_UPDATES, List.of()), update));
    assertTrue(matches(compile(SELECTED_UPDATES, List.of(PRODUCT_A)), update));
    assertFalse(matches(compile(SELECTED_UPDATES, List.of(PRODUCT_B)), update));
    assertFalse(
        matches(compile(ALL_UPDATES, List.of()), update.withEventType(EventType.ENTITY_CREATED)));
    update.withEventType(EventType.ENTITY_UPDATED);
    assertFalse(
        matches(
            compile(ALL_UPDATES, List.of()),
            update.withEntity(
                Map.of("dataProducts", List.of(Map.of("id", PRODUCT_A)), "deleted", true))));
    assertFalse(
        matches(
            compile(ALL_UPDATES, List.of()), update.withEntity(Map.of("dataProducts", List.of()))));
    assertFalse(matches(compile(ALL_UPDATES, List.of()), update.withEntity("{")));
  }

  @Test
  void inheritedProductReferencesDoNotMatchAssetUpdatesOrMembershipDeltas() {
    var inherited = List.of(Map.of("id", PRODUCT_A, "inherited", true));
    var update =
        updated(Entity.TEST_CASE, new ChangeDescription())
            .withEntity(Map.of("dataProducts", inherited));
    assertFalse(matches(compile(ALL_UPDATES, List.of()), update));
    assertFalse(matches(compile(SELECTED_UPDATES, List.of(PRODUCT_A)), update));
    update.withChangeDescription(
        new ChangeDescription().withFieldsAdded(List.of(delta().withNewValue(inherited))));
    assertFalse(matches(compile(ALL_FILTER, List.of()), update));
  }

  @Test
  void restoringByUpdateMatchesTheDirectProductAndNotUnrelatedOrInheritedProducts() {
    var update =
        updated(
                Entity.TABLE,
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName(Entity.FIELD_DELETED)
                                .withOldValue(true)
                                .withNewValue(false))))
            .withEntity(
                Map.of(
                    "deleted",
                    false,
                    "dataProducts",
                    List.of(Map.of("id", PRODUCT_A), Map.of("id", PRODUCT_B, "inherited", true))));
    assertTrue(matches(compile(ALL_FILTER, List.of()), update));
    assertTrue(matches(compile(SELECTED_FILTER, List.of(PRODUCT_A)), update));
    assertFalse(matches(compile(SELECTED_FILTER, List.of(PRODUCT_B)), update));
    assertFalse(matches(compile(SELECTED_FILTER, List.of(PRODUCT_C)), update));
    assertTrue(matches(compile(SELECTED_UPDATES, List.of(PRODUCT_A)), update));
    assertFalse(
        matches(
            compile(ALL_FILTER, List.of()),
            update.withEntity(
                Map.of("deleted", true, "dataProducts", List.of(Map.of("id", PRODUCT_A))))));
    update.withEntity(Map.of("deleted", false, "dataProducts", List.of(Map.of("id", PRODUCT_A))));
    assertFalse(
        matches(
            compile(ALL_FILTER, List.of()),
            update.withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName(Entity.FIELD_DELETED)
                                .withOldValue(false)
                                .withNewValue(false))))));
    assertFalse(
        matches(
            compile(ALL_FILTER, List.of()),
            update.withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName(Entity.FIELD_DELETED)
                                .withOldValue(true)
                                .withNewValue(true))))));
    assertFalse(
        matches(
            compile(ALL_FILTER, List.of()),
            update.withChangeDescription(
                new ChangeDescription().withFieldsUpdated(Arrays.asList((FieldChange) null)))));
  }

  @Test
  void unrelatedEventTypesAndIncompleteSnapshotsDoNotInventMembershipChanges() {
    var filter = compile(ALL_FILTER, List.of());
    var snapshot = Map.of("dataProducts", List.of(Map.of("id", PRODUCT_A)));
    var event = new ChangeEvent().withEntityType(Entity.TABLE).withEntity(snapshot);
    assertFalse(matches(filter, event));
    assertFalse(matches(filter, event.withEventType(EventType.ENTITY_UPDATED)));
    assertTrue(matches(compile(ALL_UPDATES, List.of()), event));
    assertFalse(matches(filter, event.withEventType(EventType.ENTITY_LINEAGE_ADDED)));
    assertFalse(
        matches(filter, event.withEventType(EventType.ENTITY_CREATED).withEntityType(null)));
    assertFalse(matches(filter, event.withEntityType(Entity.TABLE).withEntity(List.of(snapshot))));
  }

  @Test
  void malformedChangeDoesNotInventARemoval() {
    ChangeEvent event =
        updated(
            Entity.TABLE,
            new ChangeDescription()
                .withFieldsUpdated(
                    List.of(delta().withOldValue(refs(PRODUCT_A)).withNewValue("{"))));
    assertFalse(matches(compile(ALL_FILTER, List.of()), event));
  }

  @Test
  void selectedFilterCannotBeSavedWithoutASelection() {
    assertThrows(BadRequestException.class, () -> compile(SELECTED_FILTER, List.of()));
  }

  @Test
  void selectedFilterRejectsAnArgumentWithoutInput() {
    var error =
        assertThrows(
            BadRequestException.class,
            () -> compileArguments(SELECTED_FILTER, List.of(productIdsArgument(null))));
    assertEquals("Input for argument dataProductIdList is missing", error.getMessage());
  }

  @Test
  void selectedFilterRejectsDuplicateArgumentNames() {
    var arguments =
        List.of(productIdsArgument(List.of(PRODUCT_A)), productIdsArgument(List.of(PRODUCT_B)));
    var error =
        assertThrows(BadRequestException.class, () -> compileArguments(SELECTED_FILTER, arguments));
    assertEquals("Duplicate filter argument dataProductIdList", error.getMessage());
  }

  private static FilteringRules compile(String name, List<String> ids) {
    return compileArguments(name, ids.isEmpty() ? null : List.of(productIdsArgument(ids)));
  }

  private static Argument productIdsArgument(List<String> ids) {
    return new Argument().withName("dataProductIdList").withInput(ids);
  }

  private static FilteringRules compileArguments(String name, List<Argument> arguments) {
    var filter =
        new ArgumentsInput().withName(name).withEffect(Effect.INCLUDE).withArguments(arguments);
    return AlertConditions.validateAndBuildFilteringConditions(
        List.of("all"),
        AlertType.NOTIFICATION,
        new AlertFilteringInput().withFilters(List.of(filter)));
  }

  private static boolean matches(FilteringRules filter, ChangeEvent event) {
    return AlertMatching.shouldTriggerAlert(event, filter)
        && AlertMatching.evaluateAlertConditions(event, filter.getRules());
  }

  private static ChangeEvent added(String type, String id) {
    return updated(
        type, new ChangeDescription().withFieldsAdded(List.of(delta().withNewValue(refs(id)))));
  }

  private static ChangeEvent updated(String type, ChangeDescription change) {
    return new ChangeEvent()
        .withEntityType(type)
        .withEventType(EventType.ENTITY_UPDATED)
        .withChangeDescription(change);
  }

  private static FieldChange delta() {
    return new FieldChange().withName(Entity.FIELD_DATA_PRODUCTS);
  }

  private static String refs(String... ids) {
    return JsonUtils.pojoToJson(
        Arrays.stream(ids).map(id -> Map.of("id", id, "type", "dataProduct")).toList());
  }
}
