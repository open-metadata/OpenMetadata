package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.enumProperty;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.utils.JsonUtils;

class GlossaryTermPropertyChangeTest {
  private static final GlossaryTermPropertyDatatype INTEGER = GlossaryTermPropertyDatatype.INTEGER;
  private static final GlossaryTermPropertyDatatype STRING = GlossaryTermPropertyDatatype.STRING;

  @Test
  void aNonEnumPropertyWithNoEnumValuesIsComparedWithoutFailing() {
    GlossaryTermProperty before = property("retention", INTEGER);
    GlossaryTermProperty after = property("retention", INTEGER).withUnit("days");

    GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(List.of(before), List.of(after));

    assertTrue(change.shapeChanged().isEmpty());
    assertEquals(List.of(after), change.edited());
  }

  @Test
  void droppingAnEnumValueIsAShapeChange() {
    GlossaryTermProperty before = enumProperty("scope", false, true, "A", "B");
    GlossaryTermProperty after = enumProperty("scope", false, true, "A");

    GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(List.of(before), List.of(after));

    assertEquals(List.of(after), change.shapeChanged());
  }

  @Test
  void nullAndDefaultFlagRepresentationsAreNotEdits() {
    // inheritable: null means true; multiValued/required: null means false
    final GlossaryTermProperty explicit =
        property("p", STRING).withInheritable(true).withMultiValued(false).withRequired(false);
    final GlossaryTermProperty absent =
        property("p", STRING).withInheritable(null).withMultiValued(null).withRequired(null);

    final GlossaryTermPropertyChange explicitToAbsent =
        GlossaryTermPropertyChange.between(List.of(explicit), List.of(absent));
    final GlossaryTermPropertyChange absentToExplicit =
        GlossaryTermPropertyChange.between(List.of(absent), List.of(explicit));

    assertTrue(explicitToAbsent.edited().isEmpty());
    assertTrue(absentToExplicit.edited().isEmpty());
    assertTrue(explicitToAbsent.isEmpty());
    assertTrue(absentToExplicit.isEmpty());
  }

  @Test
  void aJsonRoundTripDoesNotCountAsAnEdit() {
    final GlossaryTermProperty stored = property("p", STRING).withInheritable(true);
    final String json = JsonUtils.pojoToJson(stored);
    // @JsonInclude(NON_NULL) drops null fields, and the POJO initializes multiValued=false and
    // required=false, so the wire form carries explicit defaults while inheritable stays true.
    final GlossaryTermProperty reSent = JsonUtils.readValue(json, GlossaryTermProperty.class);

    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(List.of(stored), List.of(reSent));

    assertTrue(change.isEmpty(), "A JSON round-trip must not be treated as a definition edit");
  }

  @Test
  void explicitNullFlagsFromAClientDoNotCountAsAnEdit() {
    // A swagger client serializes unset flags as explicit null; the stored form holds the defaults.
    final GlossaryTermProperty stored = property("p", STRING).withInheritable(true);
    final GlossaryTermProperty sentWithNulls =
        JsonUtils.readValue(
            "{\"name\":\"p\",\"datatype\":\"string\",\"inheritable\":true,"
                + "\"multiValued\":null,\"required\":null}",
            GlossaryTermProperty.class);

    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(List.of(stored), List.of(sentWithNulls));

    assertTrue(change.isEmpty(), "Explicit null flags must match their default values");
  }

  @Test
  void aRealEditIsStillDetectedWhenFlagsDifferInRepresentationOnly() {
    final GlossaryTermProperty before = property("p", STRING).withInheritable(true);
    final GlossaryTermProperty after = property("p", STRING).withInheritable(null).withUnit("u");

    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(List.of(before), List.of(after));

    assertEquals(List.of(after), change.edited());
    assertFalse(change.isEmpty());
  }

  @Test
  void realSemanticFlagChangesAreStillDetected() {
    final GlossaryTermProperty before =
        property("p", STRING).withInheritable(true).withMultiValued(null).withRequired(null);
    final GlossaryTermProperty after =
        property("p", STRING).withInheritable(false).withMultiValued(true).withRequired(true);

    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(List.of(before), List.of(after));

    assertEquals(List.of(before), change.lostInheritance());
    assertEquals(List.of(after), change.shapeChanged());
    assertFalse(change.edited().isEmpty(), "Turning inheritable off is a real edit");
  }

  @Test
  void diffingDoesNotMutateTheSuppliedDefinitions() {
    // A glossary definition carries no `inheritable` flag (it always applies to every term), so a
    // PUT resends it without one. `between()` must not normalize the flag onto the supplied
    // object — a later checkEdit rejects a glossary definition that carries `inheritable`.
    final GlossaryTermProperty stored = property("retention", INTEGER);
    final GlossaryTermProperty reSent = property("retention", INTEGER);

    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(List.of(stored), List.of(reSent));

    assertTrue(change.isEmpty());
    assertNull(stored.getInheritable(), "the stored definition must be left unchanged");
    assertNull(reSent.getInheritable(), "the re-sent definition must be left unchanged");
  }
}
