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
package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class RdfLiveWriteLaneTest {

  @ParameterizedTest(name = "{0}")
  @MethodSource("writes")
  void aWriteThatCanChangeATeamsGraphMembersTakesTheMembershipLane(
      final String description, final RdfLiveWrite write, final RdfLiveWriteLane expected) {
    assertEquals(expected, RdfLiveWriteLane.of(write));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("payloads")
  void aQueuedPayloadTakesTheLaneOfTheWriteItHolds(
      final String description, final String payload, final RdfLiveWriteLane expected) {
    assertEquals(expected, RdfLiveWriteLane.ofPayload(payload));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("heads")
  void aDueMembershipWriteGoesFirstUnlessAnUnknownLaneWritePrecedesItElseTheOldestOnceDue(
      final String description,
      final Long membership,
      final Long oldest,
      final Long oldestUnknown,
      final Set<Long> due,
      final Long expected) {
    assertEquals(
        expected,
        RdfLiveWriteLane.next(membership, oldest, oldestUnknown, Long::longValue, due::contains));
  }

  static Stream<Arguments> heads() {
    return Stream.of(
        Arguments.of("membership before an older write", 5L, 1L, null, Set.of(1L, 5L), 5L),
        Arguments.of("membership past an older write awaiting retry", 5L, 1L, null, Set.of(5L), 5L),
        Arguments.of("older write while membership awaits retry", 5L, 1L, null, Set.of(1L), 1L),
        Arguments.of(
            "membership awaiting retry holds back later writes", 1L, 1L, null, Set.of(), null),
        Arguments.of("older unknown-lane write first", 5L, 1L, 3L, Set.of(1L, 3L, 5L), 1L),
        Arguments.of(
            "membership before a later unknown-lane write", 5L, 1L, 7L, Set.of(1L, 5L), 5L),
        Arguments.of("unknown-lane write awaiting retry holds back", 5L, 3L, 3L, Set.of(5L), null),
        Arguments.of("oldest write with no membership write", null, 1L, null, Set.of(1L), 1L),
        Arguments.of("empty queue", null, null, null, Set.of(), null));
  }

  static Stream<Arguments> payloads() {
    return Stream.of(
        Arguments.of(
            "membership edge",
            JsonUtils.pojoToJson(edge(Entity.TEAM, Entity.USER, Relationship.HAS, false)),
            RdfLiveWriteLane.MEMBERSHIP),
        Arguments.of("empty", "", RdfLiveWriteLane.ORDERED),
        Arguments.of("unknown operation", "{\"operation\":\"sparql\"}", RdfLiveWriteLane.ORDERED),
        Arguments.of(
            "relationship that does not parse",
            JsonUtils.pojoToJson(new RdfLiveWrite.RelationshipChange("not json", false)),
            RdfLiveWriteLane.ORDERED));
  }

  static Stream<Arguments> writes() {
    return Stream.of(
        lane("team has user, added", edge(Entity.TEAM, Entity.USER, Relationship.HAS, false), true),
        lane(
            "relationship without its JSON",
            new RdfLiveWrite.RelationshipChange(null, false),
            false),
        lane(
            "team has user, removed", edge(Entity.TEAM, Entity.USER, Relationship.HAS, true), true),
        lane("team deleted", new RdfLiveWrite.EntityDelete(Entity.TEAM, UUID.randomUUID()), true),
        lane("user deleted", new RdfLiveWrite.EntityDelete(Entity.USER, UUID.randomUUID()), true),
        lane(
            "test suite contains test case",
            edge(Entity.TEST_SUITE, Entity.TEST_CASE, Relationship.CONTAINS, false),
            false),
        lane(
            "team parent of team",
            edge(Entity.TEAM, Entity.TEAM, Relationship.PARENT_OF, false),
            false),
        lane("team owns user", edge(Entity.TEAM, Entity.USER, Relationship.OWNS, false), false),
        lane("user has team", edge(Entity.USER, Entity.TEAM, Relationship.HAS, false), false),
        lane(
            "table deleted", new RdfLiveWrite.EntityDelete(Entity.TABLE, UUID.randomUUID()), false),
        lane("team updated", new RdfLiveWrite.EntityUpdate(Entity.TEAM, UUID.randomUUID()), false),
        lane("user updated", new RdfLiveWrite.EntityUpdate(Entity.USER, UUID.randomUUID()), false),
        lane(
            "glossary relation",
            new RdfLiveWrite.GlossaryRelationChange(
                UUID.randomUUID(), UUID.randomUUID(), "synonym", false),
            false));
  }

  private static Arguments lane(
      final String description, final RdfLiveWrite write, final boolean membership) {
    return Arguments.of(
        description, write, membership ? RdfLiveWriteLane.MEMBERSHIP : RdfLiveWriteLane.ORDERED);
  }

  private static RdfLiveWrite edge(
      final String from, final String to, final Relationship type, final boolean remove) {
    return RdfLiveWrite.RelationshipChange.capture(
        new EntityRelationship()
            .withFromEntity(from)
            .withFromId(UUID.randomUUID())
            .withToEntity(to)
            .withToId(UUID.randomUUID())
            .withRelationshipType(type),
        remove);
  }
}
