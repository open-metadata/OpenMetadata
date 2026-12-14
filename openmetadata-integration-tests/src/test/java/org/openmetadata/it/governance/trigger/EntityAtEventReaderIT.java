package org.openmetadata.it.governance.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.trigger.EntityAtEvent;
import org.openmetadata.service.governance.workflows.trigger.EntityAtEventReader;
import org.openmetadata.service.governance.workflows.trigger.EntityAtEventReader.Wanted;

/** A batch of events costs one read of its entities per entity type, however many entities. */
@ExtendWith(TestNamespaceExtension.class)
class EntityAtEventReaderIT {
  private static final String TERMS = "glossary_term_entity";
  private static final String TERM_ROWS = "SELECT id, json FROM glossary_term_entity";

  @Test
  void aBatchReadsItsEntitiesOncePerTypeWhateverItsSize(TestNamespace ns) {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    List<Wanted> five = wanted(terms(ns, glossary, 5));
    List<Wanted> twenty = wanted(terms(ns, glossary, 20));
    EntityAtEventReader reader = new EntityAtEventReader();

    Reads forFive = readsOf(reader, five);
    Reads forTwenty = readsOf(reader, twenty);

    assertEquals(1, forFive.rows(), "one read of the terms' rows");
    assertEquals(1, forTwenty.rows(), "one read of the terms' rows, whatever the batch");
    // The glossary term repository counts each term's nested terms on its own while it loads
    // every field; nothing else the read does may grow with the batch.
    assertEquals(
        forFive.all() - five.size(),
        forTwenty.all() - twenty.size(),
        "reads beyond each term's children count do not grow with the batch");
  }

  private record Reads(int rows, int all) {}

  @Test
  void everyEntityOfTheBatchComesBackWithItsChangeAndADeletedOneDoesNot(TestNamespace ns) {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    List<GlossaryTerm> terms = terms(ns, glossary, 3);
    List<Wanted> wanted = new ArrayList<>(wanted(terms));
    Wanted gone = new Wanted(Entity.GLOSSARY_TERM, UUID.randomUUID(), 0.1, "entityCreated", null);
    wanted.add(gone);

    Map<Wanted, EntityAtEvent> read = new EntityAtEventReader().read(wanted);

    UUID first = terms.get(0).getId();
    UUID second = terms.get(1).getId();
    UUID third = terms.get(2).getId();
    assertEquals(
        Map.of(
            first, new Seen(first, "entityCreated", true),
            second, new Seen(second, "entityCreated", true),
            third, new Seen(third, "entityCreated", true)),
        seen(read),
        "each wanted term with its own entity and change, and nothing for the deleted one");
  }

  /** What came back for one wanted event: whose entity, which event, and the entity's change. */
  private record Seen(UUID entityId, String eventType, boolean carriesTheEntitysChange) {}

  private static Map<UUID, Seen> seen(Map<Wanted, EntityAtEvent> read) {
    return read.entrySet().stream()
        .collect(
            Collectors.toMap(
                entry -> entry.getKey().entityId(),
                entry ->
                    new Seen(
                        entry.getValue().entity().getId(),
                        entry.getValue().eventType(),
                        Objects.equals(
                            entry.getValue().entity().getChangeDescription(),
                            entry.getValue().change()))));
  }

  private static Reads readsOf(EntityAtEventReader reader, List<Wanted> wanted) {
    try (SqlQueryCounter all = new SqlQueryCounter(Entity.getJdbi(), TERMS)) {
      try (SqlQueryCounter rows = new SqlQueryCounter(Entity.getJdbi(), TERM_ROWS)) {
        assertEquals(wanted.size(), reader.read(wanted).size());
        return new Reads(rows.count(), all.count());
      }
    }
  }

  private static List<GlossaryTerm> terms(TestNamespace ns, Glossary glossary, int count) {
    List<GlossaryTerm> terms = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      terms.add(GlossaryTermTestFactory.createWithName(ns, glossary, "batch" + count + "_" + i));
    }
    return terms;
  }

  private static List<Wanted> wanted(List<GlossaryTerm> terms) {
    return terms.stream()
        .map(
            term ->
                new Wanted(
                    Entity.GLOSSARY_TERM, term.getId(), term.getVersion(), "entityCreated", null))
        .toList();
  }
}
