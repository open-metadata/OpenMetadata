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

package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;

class InheritedReferenceListPropagationTest {
  private static final String ALICE = "alice";
  private static final String BLANK = "  ";
  private static final String TEAM = "Data team";
  // Children that carry no owners or domains of their own to inherit: time-series records.
  private static final Set<String> TIME_SERIES =
      Set.of(Entity.TEST_CASE_RESULT, Entity.TEST_CASE_RESOLUTION_STATUS, Entity.MCP_EXECUTION);

  // Levels with children that are not a source of their owners or domains: the API reads a chart
  // from its service and a test case from its table, whatever their dashboard or test suite hold.
  private static final Set<String> NOT_A_SOURCE = Set.of(Entity.DASHBOARD, Entity.TEST_SUITE);

  /**
   * A move that leaves an entity's {@code updatedAt} is queued for the entity's own document when a
   * page of a level above writes it: the children of a reconciled level, and the levels themselves.
   */
  /**
   * A page writes the owner and domain lists a reindex writes: a display name that is set but
   * blank is kept, and an owner without a name adds none to {@code ownerName}.
   */
  @Test
  void aPageWritesTheOwnerNamesAReindexWrites() {
    final EntityReference blankDisplayName =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.USER)
            .withName(ALICE)
            .withDisplayName(BLANK);
    final EntityReference noName =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEAM).withDisplayName(TEAM);
    final Table table =
        new Table().withId(UUID.randomUUID()).withOwners(List.of(blankDisplayName, noName));

    final Map<String, List<?>> written =
        InheritedReferenceListPropagation.references(
            table, Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS));

    assertEquals(List.of(ALICE), written.get(InheritedReferenceListPropagation.OWNER_NAME));
    assertEquals(
        List.of(BLANK, TEAM), written.get(InheritedReferenceListPropagation.OWNER_DISPLAY_NAME));
    assertEquals(List.of(), written.get(Entity.FIELD_DOMAINS));
  }

  @Test
  void aTypeAPageOfALevelAboveWritesIsReconciled() {
    for (final String type :
        List.of(
            Entity.DATABASE,
            Entity.DATABASE_SCHEMA,
            Entity.TABLE,
            Entity.STORED_PROCEDURE,
            Entity.TEST_CASE,
            Entity.API_ENDPOINT,
            Entity.GLOSSARY_TERM,
            Entity.WORKSHEET)) {
      assertTrue(InheritedReferenceListPropagation.isReconciled(type), type);
    }
    for (final String type :
        List.of(Entity.DATABASE_SERVICE, Entity.TOPIC, Entity.DASHBOARD, Entity.CHART)) {
      assertEquals(false, InheritedReferenceListPropagation.isReconciled(type), type);
    }
  }

  /**
   * A level between a service and its leaves can hold an owner or a domain its children inherit
   * before the service's. Its change must be ordered behind a reconcile that is already reading the
   * levels above it, which only a reconcile of its own is. A level that is missing leaves a page
   * that read the children before the change free to write them back with the old value.
   */
  @Test
  void everyLevelThatHoldsASourceForItsChildrenIsReconciled() throws IOException {
    final Map<String, List<String>> children = childAliases();
    final Set<String> levels = new TreeSet<>();
    for (final List<String> aliases : children.values()) {
      for (final String alias : aliases) {
        if (hasInheritingChildren(children.get(alias))) {
          levels.add(alias);
        }
      }
    }
    levels.removeAll(NOT_A_SOURCE);

    final List<String> unreconciled = new ArrayList<>();
    for (final String level : levels) {
      if (!InheritedReferenceListPropagation.hasDescendants(level)) {
        unreconciled.add(level);
      }
    }

    assertTrue(
        levels.containsAll(
            Set.of(
                Entity.DATABASE_SCHEMA,
                Entity.TABLE,
                Entity.DIRECTORY,
                Entity.SPREADSHEET,
                Entity.API_COLLECTION)),
        "the index mapping no longer shows the levels this test relies on: " + levels);
    assertEquals(
        List.of(), unreconciled, "levels whose children inherit from them, not reconciled");
  }

  /**
   * A reconcile of a level above writes the owners and domains of every child alias of a reconciled
   * level, from a read it may have made before that level's change. The level's own write to such a
   * child must therefore be ordered behind that page, which its own reconcile is, or must not give
   * up on the version conflict the page causes. A child written in the background with
   * conflicts=proceed keeps the older value.
   */
  @Test
  void everyChildOfAReconciledLevelIsReconciledOrWrittenWithTheLevelWithoutGivingUpOnAConflict()
      throws IOException {
    final List<String> uncovered = new ArrayList<>();
    childAliases().forEach((level, aliases) -> uncovered.addAll(uncoveredChildren(level, aliases)));

    assertEquals(
        List.of(),
        uncovered,
        "children of a reconciled level written by neither its reconcile nor a conflict-safe write");
  }

  @Test
  void aReconciledLevelTakesOverTheOwnersAndDomainsOfItsChildren() {
    assertTrue(
        InheritedReferenceListPropagation.replacesCascade(
            Entity.API_COLLECTION, Entity.API_ENDPOINT, Entity.FIELD_DOMAINS));
    assertTrue(
        InheritedReferenceListPropagation.replacesCascade(
            Entity.TABLE, Entity.TEST_CASE, Entity.FIELD_OWNERS));
    assertTrue(
        InheritedReferenceListPropagation.replacesCascade(
            Entity.SPREADSHEET, Entity.WORKSHEET, Entity.FIELD_OWNERS));
  }

  private static List<String> uncoveredChildren(final String level, final List<String> aliases) {
    return InheritedReferenceListPropagation.hasDescendants(level)
        ? aliases.stream()
            .filter(alias -> !isCovered(level, alias))
            .map(alias -> level + " -> " + alias)
            .sorted()
            .toList()
        : List.of();
  }

  private static boolean isCovered(final String level, final String alias) {
    return TIME_SERIES.contains(alias)
        || InheritedReferenceListPropagation.replacesCascade(level, alias, Entity.FIELD_OWNERS)
        || InheritedReferenceListPropagation.isWrittenWithTheParent(level, alias);
  }

  private static boolean hasInheritingChildren(final List<String> aliases) {
    return aliases != null && aliases.stream().anyMatch(alias -> !TIME_SERIES.contains(alias));
  }

  private static Map<String, List<String>> childAliases() throws IOException {
    try (InputStream in =
        InheritedReferenceListPropagationTest.class.getResourceAsStream(
            "/elasticsearch/indexMapping.json")) {
      final JsonNode mapping = new ObjectMapper().readTree(in);
      final Map<String, List<String>> children = new HashMap<>();
      final Iterator<Map.Entry<String, JsonNode>> entries = mapping.fields();
      while (entries.hasNext()) {
        final Map.Entry<String, JsonNode> entry = entries.next();
        final List<String> aliases = new ArrayList<>();
        entry.getValue().path("childAliases").forEach(alias -> aliases.add(alias.asText()));
        children.put(entry.getValue().path("alias").asText(entry.getKey()), aliases);
      }
      return children;
    }
  }
}
