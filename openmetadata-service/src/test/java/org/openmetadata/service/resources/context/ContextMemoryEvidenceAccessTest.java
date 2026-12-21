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

package org.openmetadata.service.resources.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class ContextMemoryEvidenceAccessTest {

  private final EntityReference visibleQuery = query("Revenue by region");
  private final EntityReference hiddenQuery = query("Salaries of the executive team");
  private final EntityReference table =
      new EntityReference()
          .withId(UUID.randomUUID())
          .withType(Entity.TABLE)
          .withName("orders")
          .withFullyQualifiedName("svc.db.public.orders");
  private final ContextMemoryEvidenceAccess.QueryAccess access =
      query -> visibleQuery.getId().equals(query.getId());

  @Test
  void aQueryTheCallerMayNotViewKeepsOnlyItsIdAndTypeInPlace() {
    ContextMemory memory = memory(List.of(hiddenQuery, table, visibleQuery));

    ContextMemoryEvidenceAccess.redactUnviewableQueries(List.of(memory), access);

    List<EntityReference> related = memory.getRelatedEntities();
    assertEquals(
        List.of(hiddenQuery.getId(), table.getId(), visibleQuery.getId()),
        related.stream().map(EntityReference::getId).toList(),
        "the list keeps its order, so an edit sending it back still names every query");
    EntityReference redacted = related.getFirst();
    assertEquals(Entity.QUERY, redacted.getType());
    assertNull(redacted.getName());
    assertNull(redacted.getFullyQualifiedName());
    assertNull(redacted.getDisplayName());
    assertNull(redacted.getDescription());
    assertEquals(table, related.get(1), "only Query evidence is gated");
    assertEquals(visibleQuery, related.getLast());
  }

  @Test
  void searchEvidenceUsesOneDecisionForEachDistinctQueryAndKeepsReferenceOrder() {
    final ArrayNode first =
        (ArrayNode) JsonUtils.valueToTree(List.of(hiddenQuery, table, visibleQuery));
    final ArrayNode second = (ArrayNode) JsonUtils.valueToTree(List.of(hiddenQuery));
    final ObjectNode partial = second.addObject().put("name", "projected reference");
    final JsonNode allowed = JsonUtils.valueToTree(visibleQuery);

    assertTrue(
        ContextMemoryEvidenceAccess.redactSearchReferences(
            List.of(first, second),
            references -> {
              assertEquals(
                  List.of(hiddenQuery.getId(), visibleQuery.getId()),
                  references.stream().map(EntityReference::getId).toList());
              return Set.of(visibleQuery.getId());
            }));

    final ObjectNode minimal =
        JsonUtils.getObjectMapper()
            .createObjectNode()
            .put("id", hiddenQuery.getId().toString())
            .put("type", Entity.QUERY);
    assertEquals(minimal, first.get(0));
    assertEquals(JsonUtils.valueToTree(table), first.get(1));
    assertEquals(allowed, first.get(2));
    assertEquals(minimal, second.get(0));
    assertTrue(partial.isEmpty());
  }

  @Test
  void searchEvidenceBeyondThePageBudgetAuthorizesEveryDistinctQuery() {
    final List<EntityReference> batch =
        IntStream.rangeClosed(1, 500).mapToObj(index -> query("query " + index)).toList();
    final EntityReference overflow = query("query 501");
    final ArrayNode first = (ArrayNode) JsonUtils.valueToTree(batch);
    final ArrayNode second = (ArrayNode) JsonUtils.valueToTree(List.of(overflow, batch.getFirst()));
    final List<Integer> batchSizes = new ArrayList<>();

    assertTrue(
        ContextMemoryEvidenceAccess.redactSearchReferences(
            List.of(first, second),
            references -> {
              batchSizes.add(references.size());
              return references.stream()
                  .map(EntityReference::getId)
                  .filter(id -> !overflow.getId().equals(id))
                  .collect(Collectors.toSet());
            }));

    assertEquals(List.of(500, 1), batchSizes);
    assertEquals(JsonUtils.valueToTree(batch.getLast()), first.get(499));
    assertEquals(JsonUtils.valueToTree(batch.getFirst()), second.get(1));
    assertEquals(
        JsonUtils.getObjectMapper()
            .createObjectNode()
            .put("id", overflow.getId().toString())
            .put("type", Entity.QUERY),
        second.get(0));
  }

  /**
   * A domain or tag condition cannot be evaluated on a Query that is gone and fails open, so a
   * reader the Query was hidden from would see it in full once it is deleted.
   */
  @Test
  void aDeletedQueryReadsInFullOnlyToAnAdmin() {
    ContextMemoryEvidenceAccess.QueryAccess failsOpen = query -> true;
    ContextMemory memory = memory(List.of(hiddenQuery));
    memory.setChangeDescription(
        new ChangeDescription()
            .withFieldsDeleted(
                List.of(
                    new FieldChange()
                        .withName("relatedEntities")
                        .withOldValue(JsonUtils.pojoToJson(List.of(hiddenQuery))))));

    ContextMemoryEvidenceAccess.redactUnviewableQueries(
        List.of(memory),
        ContextMemoryEvidenceAccess.evidenceAccess(false, query -> false, failsOpen));

    assertNull(memory.getRelatedEntities().getFirst().getFullyQualifiedName());
    String change = JsonUtils.pojoToJson(memory.getChangeDescription());
    assertFalse(change.contains(hiddenQuery.getFullyQualifiedName()), change);
    assertTrue(change.contains(hiddenQuery.getId().toString()), change);
    assertTrue(
        ContextMemoryEvidenceAccess.evidenceAccess(true, query -> false, failsOpen)
            .canView(hiddenQuery));
  }

  @Test
  void anExistingQueryReadsAsTheCallersPolicySays() {
    ContextMemoryEvidenceAccess.QueryAccess existing =
        ContextMemoryEvidenceAccess.evidenceAccess(false, query -> true, access);

    assertTrue(existing.canView(visibleQuery));
    assertFalse(existing.canView(hiddenQuery));
  }

  @Test
  void aMemoryWithoutRelatedEntitiesIsUntouched() {
    ContextMemory memory = memory(null);

    ContextMemoryEvidenceAccess.redactUnviewableQueries(List.of(memory), access);

    assertNull(memory.getRelatedEntities());
  }

  @Test
  void everyVersionOfTheMemoryIsRedactedTheSameWay() {
    String version = JsonUtils.pojoToJson(memory(List.of(hiddenQuery, visibleQuery)));

    List<Object> redacted =
        ContextMemoryEvidenceAccess.redactVersions(List.of(version, version), access);

    for (Object json : redacted) {
      String text = (String) json;
      assertFalse(text.contains(hiddenQuery.getDisplayName()), text);
      assertTrue(text.contains(hiddenQuery.getId().toString()), text);
      assertTrue(text.contains(visibleQuery.getDisplayName()), text);
      ContextMemory read = JsonUtils.readValue(text, ContextMemory.class);
      assertEquals("amount_cents stores cents.", read.getAnswer());
    }
  }

  @Test
  void aChangeToTheLinksShowsAHiddenQueryOnlyByItsId() {
    ContextMemory memory =
        memory(List.of(table))
            .withChangeDescription(linkChange(List.of(hiddenQuery, visibleQuery)))
            .withIncrementalChangeDescription(linkChange(List.of(hiddenQuery)));

    ContextMemoryEvidenceAccess.redactUnviewableQueries(List.of(memory), access);

    for (ChangeDescription change :
        List.of(memory.getChangeDescription(), memory.getIncrementalChangeDescription())) {
      String removed = (String) change.getFieldsDeleted().getFirst().getOldValue();
      assertFalse(removed.contains(hiddenQuery.getDisplayName()), removed);
      assertFalse(removed.contains(hiddenQuery.getFullyQualifiedName()), removed);
      assertTrue(removed.contains(hiddenQuery.getId().toString()), removed);
    }
    String kept =
        (String) memory.getChangeDescription().getFieldsDeleted().getFirst().getOldValue();
    assertTrue(kept.contains(visibleQuery.getDisplayName()), kept);
    assertEquals(
        "Unprocessed",
        memory.getChangeDescription().getFieldsUpdated().getFirst().getOldValue(),
        "other field changes are untouched");
  }

  @Test
  void aVersionsChangeToTheLinksIsRedactedToo() {
    String version =
        JsonUtils.pojoToJson(
            memory(List.of()).withChangeDescription(linkChange(List.of(hiddenQuery))));

    String redacted =
        (String) ContextMemoryEvidenceAccess.redactVersions(List.of(version), access).getFirst();

    assertFalse(redacted.contains(hiddenQuery.getDisplayName()), redacted);
    assertTrue(redacted.contains(hiddenQuery.getId().toString()), redacted);
    ContextMemory read = JsonUtils.readValue(redacted, ContextMemory.class);
    assertEquals(1, read.getChangeDescription().getFieldsDeleted().size());
  }

  private static ChangeDescription linkChange(List<EntityReference> removed) {
    return new ChangeDescription()
        .withPreviousVersion(0.1)
        .withFieldsUpdated(
            List.of(
                new FieldChange()
                    .withName("entityStatus")
                    .withOldValue("Unprocessed")
                    .withNewValue("Draft")))
        .withFieldsDeleted(
            List.of(
                new FieldChange()
                    .withName("relatedEntities")
                    .withOldValue(JsonUtils.pojoToJson(removed))));
  }

  private static EntityReference query(String question) {
    UUID id = UUID.randomUUID();
    return new EntityReference()
        .withId(id)
        .withType(Entity.QUERY)
        .withName(id.toString())
        .withFullyQualifiedName("svc." + id)
        .withDisplayName(question)
        .withDescription(question);
  }

  private static ContextMemory memory(List<EntityReference> related) {
    UUID id = UUID.randomUUID();
    return new ContextMemory()
        .withId(id)
        .withName("memory-" + id)
        .withAnswer("amount_cents stores cents.")
        .withRelatedEntities(related == null ? null : List.copyOf(related));
  }
}
