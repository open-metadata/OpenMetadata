package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.glossary;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * The operations a patch of a term needs, taken together: what the locations it names map to, and
 * what the change it makes to the term's properties needs.
 */
class GlossaryPropertyPatchOperationsTest {
  private static final MetadataOperation VIEW = MetadataOperation.VIEW_BASIC;
  private static final MetadataOperation EDIT_ALL = MetadataOperation.EDIT_ALL;
  private static final MetadataOperation EDIT_DESCRIPTION = MetadataOperation.EDIT_DESCRIPTION;
  private static final MetadataOperation CREATE_PROPERTY = MetadataOperation.CREATE_PROPERTY;
  private static final MetadataOperation EDIT_PROPERTY = MetadataOperation.EDIT_PROPERTY;
  private static final MetadataOperation DELETE_PROPERTY = MetadataOperation.DELETE_PROPERTY;
  private static final MetadataOperation EDIT_VALUES = MetadataOperation.EDIT_PROPERTY_VALUES;
  // A write of the document root also writes its custom property values
  // (ADR:2026-12-03-custom-property-values-need-view-custom-fields).
  private static final MetadataOperation VIEW_CUSTOM_FIELDS = MetadataOperation.VIEW_CUSTOM_FIELDS;

  private static final String TEST_OF_A_VALUE =
      """
      {"op": "test", "path": "/propertyValues/tier/0", "value": "Gold"}
      """;

  @BeforeAll
  static void registerThePropertyFieldsAsTheRepositoryDoes() {
    ResourceRegistry.authorizeFieldByChange(
        Entity.GLOSSARY_TERM, GlossaryPropertyPatchOperations.DEFINITIONS_FIELD);
    ResourceRegistry.authorizeFieldByChange(
        Entity.GLOSSARY_TERM, GlossaryPropertyPatchOperations.VALUES_FIELD);
  }

  @Test
  void aDefinitionEditBesideATestOfAValueNeedsEditProperty() {
    assertEquals(
        Set.of(VIEW, EDIT_PROPERTY),
        required(
            """
            [%s, {"op": "replace", "path": "/propertyDefinitions/0/description", "value": "x"}]
            """
                .formatted(TEST_OF_A_VALUE)));
  }

  @Test
  void aDefinitionDeleteBesideATestOfAValueNeedsDeleteProperty() {
    assertEquals(
        Set.of(VIEW, DELETE_PROPERTY),
        required(
            """
            [%s, {"op": "remove", "path": "/propertyDefinitions/0"}]
            """
                .formatted(TEST_OF_A_VALUE)));
  }

  @Test
  void addingAPropertyWithItsValueNeedsCreatePropertyAndEditPropertyValues() {
    assertEquals(
        Set.of(VIEW, CREATE_PROPERTY, EDIT_VALUES),
        required(
            """
            [{"op": "add", "path": "/propertyDefinitions/-",
              "value": {"name": "region", "datatype": "string"}},
             {"op": "add", "path": "/propertyValues/region", "value": ["EU"]}]
            """));
  }

  @Test
  void editingAPropertyWithItsValueNeedsEditPropertyAndEditPropertyValues() {
    assertEquals(
        Set.of(VIEW, EDIT_PROPERTY, EDIT_VALUES),
        required(
            """
            [{"op": "replace", "path": "/propertyDefinitions/0/description", "value": "x"},
             {"op": "add", "path": "/propertyValues/tier", "value": ["Silver"]}]
            """));
  }

  @Test
  void aValueEditBesideAnotherFieldNeedsEditPropertyValuesBesideEditAll() {
    assertEquals(
        Set.of(EDIT_ALL, EDIT_VALUES),
        required(
            """
            [{"op": "add", "path": "/synonyms/-", "value": "other"},
             {"op": "add", "path": "/propertyValues/tier", "value": ["Silver"]}]
            """));
  }

  @Test
  void aDefinitionEditBesideAnotherFieldNeedsItsOperationBesideEditAll() {
    assertEquals(
        Set.of(EDIT_ALL, DELETE_PROPERTY),
        required(
            """
            [{"op": "add", "path": "/synonyms/-", "value": "other"},
             {"op": "remove", "path": "/propertyDefinitions/0"}]
            """));
  }

  @Test
  void aCopyOutOfAPropertyNeedsOnlyTheOperationOfItsTarget() {
    assertEquals(
        Set.of(EDIT_DESCRIPTION),
        required(
            """
            [{"op": "copy", "from": "/propertyValues/tier/0", "path": "/description"}]
            """));
    assertEquals(
        Set.of(EDIT_ALL),
        required(
            """
            [{"op": "copy", "from": "/propertyDefinitions/0/name", "path": "/name"}]
            """));
  }

  @Test
  void aMoveOutOfAPropertyAlsoNeedsTheOperationOfTheChangeItLeavesBehind() {
    assertEquals(
        Set.of(EDIT_DESCRIPTION, EDIT_VALUES),
        required(
            """
            [{"op": "move", "from": "/propertyValues/tier/0", "path": "/description"}]
            """));
    assertEquals(
        Set.of(EDIT_DESCRIPTION, EDIT_PROPERTY),
        required(
            """
            [{"op": "move", "from": "/propertyDefinitions/0/description", "path": "/description"}]
            """));
    assertEquals(
        Set.of(EDIT_ALL, EDIT_PROPERTY),
        required(
            """
            [{"op": "move", "from": "/propertyDefinitions/0/displayName", "path": "/name"}]
            """));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        """
        [{"op": "test", "path": "/propertyValues/tier/0", "value": "Gold"}]
        """,
        """
        [{"op": "test", "path": "/propertyDefinitions/0/name", "value": "tier"}]
        """,
        """
        [{"op": "replace", "path": "/propertyValues/tier", "value": ["Gold"]}]
        """
      })
  void aPatchThatLeavesThePropertiesAsStoredNeedsNoOperationForThem(final String patch) {
    assertEquals(Set.of(VIEW), required(patch));
  }

  @Test
  void anOperationWithoutAPathNeedsEditAllAndViewCustomFieldsBesideTheChangeThePatchMakes() {
    assertEquals(
        Set.of(EDIT_ALL, EDIT_VALUES, VIEW_CUSTOM_FIELDS),
        required(
            """
            [{"op": "add", "value": "x"},
             {"op": "add", "path": "/propertyValues/tier", "value": ["Silver"]}]
            """));
  }

  @Test
  void aReplaceOfTheDocumentNeedsEditAllAndViewCustomFieldsBesideTheChangeItMakes() {
    final GlossaryTerm replacement = stored();
    replacement.getPropertyValues().put("tier", List.of("Silver"));

    assertEquals(
        Set.of(EDIT_ALL, EDIT_VALUES, VIEW_CUSTOM_FIELDS),
        required(
            """
            [{"op": "replace", "path": "", "value": %s}]
            """
                .formatted(JsonUtils.pojoToJson(replacement))));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        """
        [{"op": "remove", "path": "/propertyDefinitions/5"}]
        """,
        """
        [{"op": "test", "path": "/propertyValues/tier/0", "value": "Silver"}]
        """,
        """
        [{"op": "add", "path": "/", "value": "x"},
         {"op": "remove", "path": "/propertyDefinitions/0"}]
        """
      })
  void aPatchThatCannotBeAppliedIsRefusedInsteadOfAuthorizedOnWhatItNames(final String patch) {
    assertThrows(RuntimeException.class, () -> required(patch));
  }

  @Test
  void anEscapedKeyIsAValueOfThatKey() {
    assertEquals(
        Set.of(VIEW, EDIT_VALUES),
        required(
            """
            [{"op": "add", "path": "/propertyValues/a~1b", "value": ["x"]}]
            """));
  }

  @Test
  void anAppendIsDecidedByWhatItAdds() {
    assertEquals(
        Set.of(VIEW, CREATE_PROPERTY),
        required(
            """
            [{"op": "add", "path": "/propertyDefinitions/-",
              "value": {"name": "region", "datatype": "string"}}]
            """));
    assertEquals(
        Set.of(VIEW, EDIT_VALUES),
        required(
            """
            [{"op": "add", "path": "/propertyValues/tier/-", "value": "Silver"}]
            """));
  }

  @Test
  void aDefinitionReplacedAtItsIndexIsOneDeletedAndOneCreated() {
    assertEquals(
        Set.of(VIEW, CREATE_PROPERTY, DELETE_PROPERTY),
        required(
            """
            [{"op": "replace", "path": "/propertyDefinitions/0",
              "value": {"name": "region", "datatype": "string"}}]
            """));
  }

  @Test
  void aPatchOfAGlossaryNeedsTheOperationsOfItsDefinitionChange() {
    final Glossary stored =
        glossary(
            "g", new ArrayList<>(List.of(property("tier", GlossaryTermPropertyDatatype.STRING))));

    assertEquals(
        Set.of(DELETE_PROPERTY, CREATE_PROPERTY),
        GlossaryPropertyPatchOperations.of(
            stored,
            patch(
                """
                [{"op": "test", "path": "/name", "value": "g"},
                 {"op": "replace", "path": "/propertyDefinitions/0",
                  "value": {"name": "region", "datatype": "string"}}]
                """)));
    assertTrue(
        GlossaryPropertyPatchOperations.of(
                stored,
                patch(
                    """
                    [{"op": "add", "path": "/description", "value": "d"}]
                    """))
            .isEmpty());
  }

  private static GlossaryTerm stored() {
    return new GlossaryTerm()
        .withId(UUID.nameUUIDFromBytes("term".getBytes()))
        .withName("term")
        .withDescription("A term")
        .withSynonyms(new ArrayList<>(List.of("alias")))
        .withPropertyDefinitions(
            new ArrayList<>(
                List.of(
                    new GlossaryTermProperty()
                        .withName("tier")
                        .withDisplayName("Tier")
                        .withDescription("The tier")
                        .withDatatype(GlossaryTermPropertyDatatype.STRING))))
        .withPropertyValues(new LinkedHashMap<>(Map.of("tier", new ArrayList<>(List.of("Gold")))));
  }

  private static JsonPatch patch(final String json) {
    return Json.createPatch(Json.createReader(new StringReader(json)).readArray());
  }

  private static Set<MetadataOperation> required(final String json) {
    final GlossaryTerm stored = stored();
    final ResourceContextInterface context = Mockito.mock(ResourceContextInterface.class);
    Mockito.<EntityInterface<?>>when(context.getEntity()).thenReturn(stored);
    Mockito.when(context.getResource()).thenReturn(Entity.GLOSSARY_TERM);
    final Set<MetadataOperation> operations =
        new HashSet<>(JsonPatchUtils.getMetadataOperations(context, patch(json)));
    operations.addAll(GlossaryPropertyPatchOperations.of(stored, patch(json)));
    return operations;
  }
}
