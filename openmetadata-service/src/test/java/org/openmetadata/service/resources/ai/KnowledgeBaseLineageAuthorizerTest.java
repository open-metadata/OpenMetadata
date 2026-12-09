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

package org.openmetadata.service.resources.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.json.JsonReader;
import java.io.StringReader;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.type.EntityReference;

class KnowledgeBaseLineageAuthorizerTest {

  private static final EntityReference POLICIES = table();
  private static final EntityReference SOPS = table();

  @Test
  void onlyAKnowledgeBaseTheWriteAddsIsAnAddition() {
    assertEquals(
        List.of(SOPS),
        KnowledgeBaseLineageAuthorizer.notListedIn(
            List.of(POLICIES), List.of(copyOf(POLICIES), SOPS)));
  }

  /** The application end of a removed knowledge base's edge is checked, so removals are found. */
  @Test
  void aKnowledgeBaseTakenOffTheListIsARemoval() {
    assertEquals(
        List.of(POLICIES),
        KnowledgeBaseLineageAuthorizer.notListedIn(List.of(SOPS), List.of(POLICIES, SOPS)));
  }

  /** Giving a listed ID another type points the edge at another asset, so it is an addition. */
  @Test
  void aListedKnowledgeBaseGivenAnotherTypeIsAnAddition() {
    EntityReference retyped = new EntityReference().withId(POLICIES.getId()).withType("container");
    assertEquals(
        List.of(retyped),
        KnowledgeBaseLineageAuthorizer.notListedIn(List.of(POLICIES), List.of(retyped)));
  }

  @Test
  void everyKnowledgeBaseOfANewApplicationIsAnAddition() {
    assertEquals(
        List.of(POLICIES, SOPS),
        KnowledgeBaseLineageAuthorizer.notListedIn(null, List.of(POLICIES, SOPS)));
  }

  /** A PATCH skips the schema check, so an added reference without an ID or type is refused. */
  @Test
  void anAddedReferenceWithoutAnIdOrTypeIsRefused() {
    AIApplication written = new AIApplication().withName("assistant");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            KnowledgeBaseLineageAuthorizer.requireComplete(
                written, List.of(new EntityReference().withId(UUID.randomUUID()))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            KnowledgeBaseLineageAuthorizer.requireComplete(
                written, List.of(new EntityReference().withType("table"))));
  }

  /** An entry stored before the check existed is not an addition, so the application stays editable. */
  @Test
  void anIncompleteEntryAlreadyListedIsNotAnAddition() {
    EntityReference incomplete =
        new EntityReference().withType("table").withFullyQualifiedName("t");
    EntityReference same = new EntityReference().withType("table").withFullyQualifiedName("t");
    assertEquals(
        List.of(), KnowledgeBaseLineageAuthorizer.notListedIn(List.of(incomplete), List.of(same)));
  }

  @Test
  void aPatchThatNamesKnowledgeBasesCanChangeThem() {
    assertTrue(
        KnowledgeBaseLineageAuthorizer.patchMayChangeKnowledgeBases(
            patch(
                "[{\"op\":\"add\",\"path\":\"/knowledgeBases/-\",\"value\":{\"id\":\""
                    + SOPS.getId()
                    + "\",\"type\":\"table\"}}]")));
  }

  /** A copy puts an entry into knowledgeBases even though only its {@code path} names it. */
  @Test
  void aCopyIntoKnowledgeBasesCanChangeThem() {
    assertTrue(
        KnowledgeBaseLineageAuthorizer.patchMayChangeKnowledgeBases(
            patch(
                "[{\"op\":\"copy\",\"from\":\"/dataSources/0\",\"path\":\"/knowledgeBases/0\"}]")));
  }

  @Test
  void aRootReplaceCanChangeThem() {
    assertTrue(
        KnowledgeBaseLineageAuthorizer.patchMayChangeKnowledgeBases(
            patch("[{\"op\":\"replace\",\"path\":\"\",\"value\":{\"knowledgeBases\":[]}}]")));
  }

  @Test
  void aDescriptionEditCannotChangeThem() {
    assertFalse(
        KnowledgeBaseLineageAuthorizer.patchMayChangeKnowledgeBases(
            patch("[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"tidy up\"}]")));
  }

  private static EntityReference table() {
    return new EntityReference().withId(UUID.randomUUID()).withType("table");
  }

  private static EntityReference copyOf(EntityReference reference) {
    return new EntityReference().withId(reference.getId()).withType(reference.getType());
  }

  private static JsonPatch patch(String json) {
    try (JsonReader reader = Json.createReader(new StringReader(json))) {
      return Json.createPatch(reader.readArray());
    }
  }
}
