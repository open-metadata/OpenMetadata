package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.term;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.glossary.GlossaryTermPropertyGuard.PropertyWrite;
import org.openmetadata.service.jdbi3.CollectionDAO;

class GlossaryTermPropertyGuardExemptionTest {
  private static final GlossaryTerm STORED =
      term(
          "G.T",
          List.of(property("days", GlossaryTermPropertyDatatype.INTEGER)),
          Map.of("days", List.of("30")));

  private static GlossaryTerm copy(final boolean deleted) {
    return JsonUtils.deepCopy(STORED, GlossaryTerm.class).withDeleted(deleted);
  }

  @Test
  void aDeleteOrRestoreThatLeavesThePropertiesAsStoredIsExempt() {
    assertTrue(GlossaryTermPropertyGuard.isExempt(STORED, copy(true)));
    assertTrue(GlossaryTermPropertyGuard.isExempt(copy(true), copy(false)));
  }

  @Test
  void aRestoreThatChangesAValueADefinitionOrTheParentIsChecked() {
    final GlossaryTerm newValue = copy(false).withPropertyValues(Map.of("days", List.of("abc")));
    final GlossaryTerm newDefinition =
        copy(false)
            .withPropertyDefinitions(
                List.of(property("days", GlossaryTermPropertyDatatype.STRING)));
    final GlossaryTerm newParent =
        copy(false)
            .withParent(new EntityReference().withId(UUID.randomUUID()).withType("glossaryTerm"));

    assertFalse(GlossaryTermPropertyGuard.isExempt(copy(true), newValue));
    assertFalse(GlossaryTermPropertyGuard.isExempt(copy(true), newDefinition));
    assertFalse(GlossaryTermPropertyGuard.isExempt(copy(true), newParent));
  }

  @Test
  void aRestoreWhoseOnlyDefinitionDeltaIsFlagRepresentationIsExempt() {
    // A term whose stored definition carries inheritable=true; the restore PUT re-sends the flag
    // absent. The stored definition is required, and the term holds no value for it — the restore
    // must still be exempt and skip the required-value check.
    final GlossaryTerm stored =
        term(
            "G.T",
            List.of(
                property("days", GlossaryTermPropertyDatatype.INTEGER)
                    .withInheritable(true)
                    .withRequired(true)),
            null);
    final GlossaryTerm restored =
        JsonUtils.deepCopy(stored, GlossaryTerm.class)
            .withDeleted(false)
            .withPropertyDefinitions(
                List.of(
                    property("days", GlossaryTermPropertyDatatype.INTEGER)
                        .withInheritable(null)
                        .withRequired(true)));

    assertTrue(GlossaryTermPropertyGuard.isExempt(stored.withDeleted(true), restored));
  }

  @Test
  void anEditOfALiveTermIsNeverExempt() {
    assertFalse(
        GlossaryTermPropertyGuard.isExempt(
            STORED, copy(false).withPropertyValues(Map.of("days", List.of("31")))));
  }

  @Test
  void anEditThatLeavesATermWithoutValuesAsStoredReadsNothing() {
    final CollectionDAO dao = mock(CollectionDAO.class);
    final GlossaryTermPropertyGuard guard = new GlossaryTermPropertyGuard(dao);
    clearInvocations(dao);
    final GlossaryTerm stored = term("G.Plain", null, null).withDescription("before");
    final GlossaryTerm described =
        JsonUtils.deepCopy(stored, GlossaryTerm.class).withDescription("after");

    assertSame(PropertyWrite.EXEMPT, guard.checkEdit(stored, described));
    guard.checkOnPrepare(described, true);

    verifyNoInteractions(dao);
  }
}
