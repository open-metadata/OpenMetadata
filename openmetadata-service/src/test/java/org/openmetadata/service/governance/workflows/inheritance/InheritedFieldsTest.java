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

package org.openmetadata.service.governance.workflows.inheritance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class InheritedFieldsTest {
  private static final UUID ALICE = UUID.randomUUID();
  private static final UUID BOB = UUID.randomUUID();

  @Test
  void aDatabaseOwnerChangeReachesSchemasTablesAndStoredProceduresButNotTheDatabase() {
    Map<String, Set<String>> reached =
        InheritedFields.reachableFrom(Entity.DATABASE, Set.of(Entity.FIELD_OWNERS));

    assertEquals(
        Set.of(Entity.DATABASE_SCHEMA, Entity.TABLE, Entity.STORED_PROCEDURE), reached.keySet());
    reached.values().forEach(fields -> assertEquals(Set.of(Entity.FIELD_OWNERS), fields));
  }

  @Test
  void aServiceOwnerChangeReachesNothingSinceDatabasesDoNotInheritOwners() {
    assertTrue(
        InheritedFields.reachableFrom(Entity.DATABASE_SERVICE, Set.of(Entity.FIELD_OWNERS))
            .isEmpty());
  }

  @Test
  void aServiceDomainChangeReachesEveryLevelBelowIt() {
    Map<String, Set<String>> reached =
        InheritedFields.reachableFrom(Entity.DATABASE_SERVICE, Set.of(Entity.FIELD_DOMAINS));

    assertTrue(
        reached
            .keySet()
            .containsAll(Set.of(Entity.DATABASE, Entity.DATABASE_SCHEMA, Entity.TABLE)));
  }

  @Test
  void aGlossaryReviewerChangeReachesNestedTerms() {
    assertEquals(
        Map.of(Entity.GLOSSARY_TERM, Set.of(Entity.FIELD_REVIEWERS)),
        InheritedFields.reachableFrom(Entity.GLOSSARY, Set.of(Entity.FIELD_REVIEWERS)));
  }

  @Test
  void aChildFollowsAFieldFilledWhileEmptyOnlyWhileItHoldsTheParentsInheritedReferences() {
    JsonNode parent = references(false, ALICE);

    assertTrue(InheritedFields.follows(Entity.FIELD_OWNERS, references(true, ALICE), parent));
    assertFalse(InheritedFields.follows(Entity.FIELD_OWNERS, references(false, ALICE), parent));
    assertFalse(InheritedFields.follows(Entity.FIELD_OWNERS, references(true, BOB), parent));
  }

  @Test
  void aChildWithNothingFollowsAParentThatClearedTheField() {
    assertTrue(InheritedFields.follows(Entity.FIELD_DOMAINS, references(true), references(false)));
    assertTrue(InheritedFields.follows(Entity.FIELD_DOMAINS, null, null));
  }

  @Test
  void aMergedFieldAlwaysCarriesTheParentsPart() {
    assertTrue(
        InheritedFields.follows(
            Entity.FIELD_REVIEWERS, references(false, BOB), references(false, ALICE)));
  }

  @Test
  void aPlainValueIsFollowedWhileItEqualsTheParents() {
    assertTrue(
        InheritedFields.follows(
            "retentionPeriod", JsonUtils.valueToTree("P30D"), JsonUtils.valueToTree("P30D")));
    assertFalse(
        InheritedFields.follows(
            "retentionPeriod", JsonUtils.valueToTree("P7D"), JsonUtils.valueToTree("P30D")));
  }

  private static JsonNode references(boolean inherited, UUID... ids) {
    List<EntityReference> references =
        Arrays.stream(ids)
            .map(
                id ->
                    new EntityReference().withId(id).withType(Entity.USER).withInherited(inherited))
            .toList();
    return JsonUtils.valueToTree(references);
  }
}
