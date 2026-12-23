package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.glossary;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.term;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.service.glossary.GlossaryTermPropertyScopes.Above;

class GlossaryTermPropertyWorkflowExemptionTest {
  private final Glossary scope =
      glossary(
          "G", List.of(property("owner", GlossaryTermPropertyDatatype.STRING).withRequired(true)));
  private final Above above = new Above(List.of(), scope);

  @Test
  void aPersonsWriteNeedsTheRequiredValue() {
    final GlossaryTerm term = term("G.T", null, null).withUpdatedBy("alice");

    assertThrows(
        IllegalArgumentException.class,
        () -> GlossaryTermPropertyGuard.requireValuesUnlessWorkflow(term, above));
  }

  @Test
  void aWriteMadeAsTheGovernanceBotDoesNot() {
    final GlossaryTerm term = term("G.T", null, null).withUpdatedBy(GOVERNANCE_BOT);

    assertDoesNotThrow(() -> GlossaryTermPropertyGuard.requireValuesUnlessWorkflow(term, above));
  }

  @Test
  void aWriteImpersonatingTheGovernanceBotDoesNot() {
    final GlossaryTerm term =
        term("G.T", null, null).withUpdatedBy("alice").withImpersonatedBy(GOVERNANCE_BOT);

    assertDoesNotThrow(() -> GlossaryTermPropertyGuard.requireValuesUnlessWorkflow(term, above));
  }
}
