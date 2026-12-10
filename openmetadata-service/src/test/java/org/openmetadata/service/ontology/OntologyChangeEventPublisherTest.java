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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.utils.JsonUtils;

class OntologyChangeEventPublisherTest {

  @Test
  void publishesTypedOntologyEventsWithEntityContext() {
    final List<String> storedEvents = new ArrayList<>();
    final Clock clock = Clock.fixed(Instant.ofEpochMilli(1234), ZoneOffset.UTC);
    final Glossary glossary =
        new Glossary()
            .withId(UUID.randomUUID())
            .withName("governance")
            .withFullyQualifiedName("governance")
            .withVersion(0.3);

    new OntologyChangeEventPublisher(storedEvents::add, clock)
        .publish(EventType.ONTOLOGY_IMPORTED, glossary, "steward");

    final ChangeEvent event = JsonUtils.readValue(storedEvents.getFirst(), ChangeEvent.class);
    assertEquals(EventType.ONTOLOGY_IMPORTED, event.getEventType());
    assertEquals(glossary.getId(), event.getEntityId());
    assertEquals("glossary", event.getEntityType());
    assertEquals("steward", event.getUserName());
    assertEquals(1234, event.getTimestamp());
  }

  @Test
  void anAppliedChangeSetEventHoldsNoOperations() {
    final List<String> storedEvents = new ArrayList<>();
    final UUID tableId = UUID.randomUUID();
    final OntologyChangeSet changeSet =
        new OntologyChangeSet()
            .withId(UUID.randomUUID())
            .withName("draft")
            .withFullyQualifiedName("draft")
            .withVersion(0.2)
            .withOperations(
                List.of(
                    new OntologyChangeOperation()
                        .withId(UUID.randomUUID())
                        .withBinding(new OntologyBindingChange().withTableId(tableId))));

    new OntologyChangeEventPublisher(storedEvents::add, Clock.systemUTC())
        .publish(EventType.ONTOLOGY_CHANGE_SET_APPLIED, changeSet, "steward");

    final ChangeEvent event = JsonUtils.readValue(storedEvents.getFirst(), ChangeEvent.class);
    assertEquals(EventType.ONTOLOGY_CHANGE_SET_APPLIED, event.getEventType());
    assertEquals("ontologyChangeSet", event.getEntityType());
    assertFalse(storedEvents.getFirst().contains(tableId.toString()));
    assertFalse(storedEvents.getFirst().contains("operations"));
    assertEquals("draft", JsonUtils.readTree(storedEvents.getFirst()).at("/entity/name").asText());
  }
}
