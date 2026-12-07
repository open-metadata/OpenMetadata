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

package org.openmetadata.service.alerting.matching;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEventMasking;

/** An alert reads the stored event, so a masked field must still match by name once stored. */
class AlertsRuleEvaluatorMaskedFieldChangeTest {

  @BeforeAll
  static void knowTheEntityTypes() {
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.putIfAbsent(Entity.USER, User.class);
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.putIfAbsent(
        Entity.ONTOLOGY_CHANGE_SET.toLowerCase(Locale.ROOT), OntologyChangeSet.class);
  }

  @Test
  void aStoredDraftUpdateMatchesAnAlertOnItsOperations() {
    final ChangeEvent stored =
        stored(
            new ChangeEvent()
                .withEntityType(Entity.ONTOLOGY_CHANGE_SET)
                .withEntity(new OntologyChangeSet().withId(UUID.randomUUID()).withName("draft")),
            "operations");

    assertTrue(new AlertsRuleEvaluator(stored).matchAnyFieldChange(List.of("operations")));
    assertFalse(new AlertsRuleEvaluator(stored).matchAnyFieldChange(List.of("description")));
  }

  @Test
  void aStoredUserUpdateMatchesAnAlertOnItsAuthenticationMechanism() {
    final User bot =
        new User()
            .withId(UUID.randomUUID())
            .withName("ingestion-bot")
            .withEmail("ingestion-bot@open-metadata.org")
            .withAuthenticationMechanism(
                new AuthenticationMechanism()
                    .withAuthType(AuthenticationMechanism.AuthType.JWT)
                    .withConfig(new JWTAuthMechanism().withJWTToken("eyJ.secret.token")));
    final ChangeEvent stored =
        stored(
            new ChangeEvent().withEntityType(Entity.USER).withEntity(bot),
            "authenticationMechanism");

    assertTrue(
        new AlertsRuleEvaluator(stored).matchAnyFieldChange(List.of("authenticationMechanism")));
  }

  private static ChangeEvent stored(final ChangeEvent event, final String field) {
    final ChangeEvent recorded =
        event
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_UPDATED)
            .withTimestamp(System.currentTimeMillis())
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName(field)
                                .withOldValue("old-secret")
                                .withNewValue("new-secret"))));
    final String json = ChangeEventMasking.masked(JsonUtils.pojoToJson(recorded));
    assertFalse(json.contains("secret"));
    return JsonUtils.readValue(json, ChangeEvent.class);
  }
}
