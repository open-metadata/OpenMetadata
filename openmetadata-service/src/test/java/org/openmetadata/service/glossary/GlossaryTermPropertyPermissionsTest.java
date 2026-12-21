package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.security.policyevaluator.OperationContext;

class GlossaryTermPropertyPermissionsTest {
  private static final GlossaryTermPropertyDatatype STRING = GlossaryTermPropertyDatatype.STRING;

  @Test
  void eachAddedEditedAndRemovedDefinitionNeedsItsOwnOperation() {
    final GlossaryTermProperty kept = property("kept", STRING);
    final GlossaryTermProperty before = property("changed", STRING);
    final GlossaryTermProperty after = property("changed", STRING).withUnit("u");

    assertEquals(
        Set.of(
            MetadataOperation.CREATE_PROPERTY,
            MetadataOperation.EDIT_PROPERTY,
            MetadataOperation.DELETE_PROPERTY),
        GlossaryTermPropertyPermissions.definitionOperations(
            List.of(kept, before, property("gone", STRING)),
            List.of(kept, after, property("fresh", STRING))));
  }

  @Test
  void unchangedDefinitionsNeedNoOperation() {
    final List<GlossaryTermProperty> same = List.of(property("a", STRING));
    assertTrue(GlossaryTermPropertyPermissions.definitionOperations(same, same).isEmpty());
  }

  @Test
  void flagRepresentationDifferencesDoNotDemandEditProperty() {
    // A stored definition with explicit inheritable=true, re-sent with the flag absent (null means
    // true).
    assertTrue(
        GlossaryTermPropertyPermissions.definitionOperations(
                List.of(property("a", STRING).withInheritable(true)),
                List.of(property("a", STRING).withInheritable(null)))
            .isEmpty());

    // A stored definition with default multiValued=false, re-sent with explicit null.
    assertTrue(
        GlossaryTermPropertyPermissions.definitionOperations(
                List.of(property("a", STRING).withMultiValued(false)),
                List.of(property("a", STRING).withMultiValued(null)))
            .isEmpty());

    // A stored definition with default required=false, re-sent with explicit null.
    assertTrue(
        GlossaryTermPropertyPermissions.definitionOperations(
                List.of(property("a", STRING).withRequired(false)),
                List.of(property("a", STRING).withRequired(null)))
            .isEmpty());
  }

  @Test
  void aRealEditStillDemandsEditProperty() {
    final Set<MetadataOperation> operations =
        GlossaryTermPropertyPermissions.definitionOperations(
            List.of(property("a", STRING).withInheritable(true)),
            List.of(property("a", STRING).withInheritable(true).withUnit("u")));

    assertEquals(Set.of(MetadataOperation.EDIT_PROPERTY), operations);
  }

  @Test
  void aBotPutKeepsStoredDefinitionsAndOnlyAddsNewOnes() {
    final GlossaryTermProperty stored = property("stored", STRING);
    final GlossaryTermProperty sent = property("sent", STRING);

    final List<GlossaryTermProperty> result =
        GlossaryTermPropertyPermissions.afterPut(List.of(stored), List.of(sent), true);

    assertEquals(
        List.of("stored", "sent"), result.stream().map(GlossaryTermProperty::getName).toList());
  }

  @Test
  void aUserPutReplacesAndAnOmittedFieldKeepsTheStoredOnes() {
    final List<GlossaryTermProperty> stored = List.of(property("stored", STRING));

    assertEquals(
        List.of("sent"),
        GlossaryTermPropertyPermissions.afterPut(stored, List.of(property("sent", STRING)), false)
            .stream()
            .map(GlossaryTermProperty::getName)
            .toList());
    assertEquals(stored, GlossaryTermPropertyPermissions.afterPut(stored, null, false));
  }

  @Test
  void valuesFollowTheSameProtocol() {
    final Map<String, List<String>> stored = Map.of("a", List.of("1"));

    assertEquals(stored, GlossaryTermPropertyPermissions.valuesAfterPut(stored, null, false));
    assertEquals(
        Map.of("b", List.of("2")),
        GlossaryTermPropertyPermissions.valuesAfterPut(stored, Map.of("b", List.of("2")), false));
    assertEquals(
        Map.of("a", List.of("1"), "b", List.of("2")),
        GlossaryTermPropertyPermissions.valuesAfterPut(stored, Map.of("b", List.of("2")), true));
    assertTrue(GlossaryTermPropertyPermissions.changesValues(stored, Map.of("a", List.of("9"))));
    assertFalse(GlossaryTermPropertyPermissions.changesValues(stored, stored));
  }

  @Test
  void aBotPutThatSendsAnEmptyListKeepsTheStoredValueAndChangesNothing() {
    final Map<String, List<String>> stored = Map.of("a", List.of("1"));
    final Map<String, List<String>> sent = Map.of("a", List.of());

    final Map<String, List<String>> after =
        GlossaryTermPropertyPermissions.valuesAfterPut(stored, sent, true);

    assertEquals(stored, after);
    assertFalse(GlossaryTermPropertyPermissions.changesValues(stored, after));
    assertEquals(Map.of(), GlossaryTermPropertyPermissions.valuesAfterPut(stored, sent, false));
  }

  @Test
  void editAllCoversAllFourPropertyOperations() {
    assertTrue(OperationContext.isEditOperation(MetadataOperation.CREATE_PROPERTY));
    assertTrue(OperationContext.isEditOperation(MetadataOperation.EDIT_PROPERTY));
    assertTrue(OperationContext.isEditOperation(MetadataOperation.DELETE_PROPERTY));
    assertTrue(OperationContext.isEditOperation(MetadataOperation.EDIT_PROPERTY_VALUES));
    assertFalse(OperationContext.isEditOperation(MetadataOperation.VIEW_BASIC));
  }
}
