package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;

class GlossaryTermPropertyReferencesTest {
  @Test
  void aStoredIdWhoseTargetWasHardDeletedLeavesNoEmptyList() {
    final GlossaryTermProperty steward =
        new GlossaryTermProperty()
            .withName("steward")
            .withDatatype(GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
            .withMultiValued(true);
    final GlossaryTerm term =
        GlossaryTermPropertyTestFixtures.term(
            "g.t", List.of(steward), new LinkedHashMap<>(Map.of("steward", List.of("gone"))));
    final EntityReference declaredBy = term.getEntityReference();

    new GlossaryTermPropertyReferences(null)
        .validateAndDropDangling(
            term,
            List.of(new GlossaryTermPropertyResolver.DeclaredProperty(declaredBy, steward)),
            Map.of("steward", List.of("gone")),
            Map.of());

    assertFalse(term.getPropertyValues().containsKey("steward"));
  }
}
