package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.service.Entity;

class GlossaryPropertyScopeLockTest {
  private static final UUID SALES = UUID.fromString("5f1c0c1e-0000-4000-8000-00000000000a");
  private static final UUID FINANCE = UUID.fromString("5f1c0c1e-0000-4000-8000-00000000000b");
  private static final UUID CUSTOMER = UUID.fromString("5f1c0c1e-0000-4000-8000-0000000000c1");
  private static final UUID ACCOUNT = UUID.fromString("5f1c0c1e-0000-4000-8000-0000000000c2");

  @Test
  void aTermWriteThatLeavesDefinitionsAndPlaceAloneSharesItsGlossary() {
    final GlossaryTerm original = term(SALES, CUSTOMER, List.of(property("scope")));
    final GlossaryTerm updated =
        term(SALES, CUSTOMER, List.of(property("scope"))).withDescription("edited");

    final GlossaryPropertyScopeLock lock =
        GlossaryPropertyScopeLock.ofTermWrite(original, updated, updated.getPropertyDefinitions());

    assertEquals(List.of(SALES), lock.glossaryIds());
    assertFalse(lock.exclusive());
  }

  @Test
  void aTermWriteThatChangesItsDefinitionsHoldsItsGlossaryAlone() {
    final GlossaryTerm original = term(SALES, CUSTOMER, List.of(property("scope")));
    final GlossaryTerm updated = term(SALES, CUSTOMER, null);

    final GlossaryPropertyScopeLock lock =
        GlossaryPropertyScopeLock.ofTermWrite(original, updated, updated.getPropertyDefinitions());

    assertEquals(List.of(SALES), lock.glossaryIds());
    assertTrue(lock.exclusive());
  }

  @Test
  void theDefinitionsThePutProtocolKeepsDecideNotTheOnesSent() {
    final GlossaryTerm original = term(SALES, CUSTOMER, List.of(property("scope")));
    final GlossaryTerm sentWithoutDefinitions = term(SALES, CUSTOMER, null);

    final GlossaryPropertyScopeLock lock =
        GlossaryPropertyScopeLock.ofTermWrite(
            original, sentWithoutDefinitions, original.getPropertyDefinitions());

    assertFalse(lock.exclusive());
  }

  @Test
  void aMoveUnderAnotherParentHoldsTheGlossaryAlone() {
    final GlossaryTerm original = term(SALES, CUSTOMER, null);
    final GlossaryTerm updated = term(SALES, ACCOUNT, null);

    final GlossaryPropertyScopeLock lock =
        GlossaryPropertyScopeLock.ofTermWrite(original, updated, null);

    assertEquals(List.of(SALES), lock.glossaryIds());
    assertTrue(lock.exclusive());
  }

  @Test
  void aMoveToAnotherGlossaryHoldsBothAlone() {
    final GlossaryTerm original = term(SALES, null, null);
    final GlossaryTerm updated = term(FINANCE, null, null);

    final GlossaryPropertyScopeLock lock =
        GlossaryPropertyScopeLock.ofTermWrite(original, updated, null);

    assertEquals(List.of(SALES, FINANCE), lock.glossaryIds());
    assertTrue(lock.exclusive());
  }

  @Test
  void aNewTermSharesTheGlossaryItIsCreatedIn() {
    final GlossaryPropertyScopeLock lock =
        GlossaryPropertyScopeLock.ofNewTerm(term(SALES, CUSTOMER, List.of(property("scope"))));

    assertEquals(List.of(SALES), lock.glossaryIds());
    assertFalse(lock.exclusive());
  }

  @Test
  void aGlossaryWriteHoldsItsRowAloneOnlyWhenItChangesTheDefinitions() {
    final Glossary glossary =
        new Glossary().withId(SALES).withPropertyDefinitions(List.of(property("scope")));

    final GlossaryPropertyScopeLock unchanged =
        GlossaryPropertyScopeLock.ofGlossaryWrite(glossary, List.of(property("scope")));
    final GlossaryPropertyScopeLock changed =
        GlossaryPropertyScopeLock.ofGlossaryWrite(
            glossary, List.of(property("scope"), property("region")));

    assertTrue(unchanged.glossaryIds().isEmpty());
    assertEquals(List.of(SALES), changed.glossaryIds());
    assertTrue(changed.exclusive());
  }

  @Test
  void aGlossaryWithNoDefinitionsThatIsSentAnEmptyListChangesNone() {
    final GlossaryPropertyScopeLock lock =
        GlossaryPropertyScopeLock.ofGlossaryWrite(new Glossary().withId(SALES), List.of());

    assertTrue(lock.glossaryIds().isEmpty());
  }

  private static GlossaryTermProperty property(final String name) {
    return new GlossaryTermProperty()
        .withName(name)
        .withDatatype(GlossaryTermPropertyDatatype.STRING)
        .withInheritable(true);
  }

  private static GlossaryTerm term(
      final UUID glossaryId, final UUID parentId, final List<GlossaryTermProperty> definitions) {
    return new GlossaryTerm()
        .withId(UUID.fromString("5f1c0c1e-0000-4000-8000-0000000000d1"))
        .withGlossary(new EntityReference().withId(glossaryId).withType(Entity.GLOSSARY))
        .withParent(
            parentId == null
                ? null
                : new EntityReference().withId(parentId).withType(Entity.GLOSSARY_TERM))
        .withPropertyDefinitions(definitions);
  }
}
