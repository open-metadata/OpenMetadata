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

package org.openmetadata.service.migration.utils.v212;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.configuration.GlossaryTermRelationSettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationType;
import org.openmetadata.schema.configuration.RelationCategory;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.RelationshipCharacteristic;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.ontology.LegacyRelationshipTypeMapper;
import org.openmetadata.service.ontology.RelationshipTypeValidator;

class RelationshipTypeRepairTest {
  private static final LegacyRelationshipTypeMapper MAPPER =
      new LegacyRelationshipTypeMapper(
          Clock.fixed(Instant.parse("2026-07-18T00:00:00Z"), ZoneOffset.UTC));
  private static final URI EXACT_MATCH =
      URI.create("http://www.w3.org/2004/02/skos/core#exactMatch");
  private static final URI SUB_CLASS_OF =
      URI.create("http://www.w3.org/2000/01/rdf-schema#subClassOf");
  private static final URI SHARED = URI.create("https://example.org/feeds");
  private static final Map<String, String> SEEDS = RelationshipTypeRepair.SEED_PREDICATES;

  @Test
  void everyStoredTypeCanBeSavedAgainAndHoldsAPredicateOfItsOwn() {
    final List<RelationshipType> types = pojos(planned(storedBy210()));

    types.forEach(RelationshipTypeValidator::validate);
    final List<String> predicates =
        types.stream().map(type -> type.getRdfPredicate().toString()).toList();
    assertEquals(predicates.size(), Set.copyOf(predicates).size(), "no predicate is shared");
    types.forEach(
        type ->
            assertTrue(
                !SEEDS.containsKey(type.getRdfPredicate().toString())
                    || SEEDS.get(type.getRdfPredicate().toString()).equals(type.getName()),
                type.getName() + " holds no other seed's predicate"));
  }

  @Test
  void eachShapeIsRepairedTheWayItsPartnerAndSeedExpect() {
    final Map<String, RelationshipType> repaired = byName(pojos(planned(storedBy210())));

    assertEquals("peerOf", repaired.get("peerOf").getInverse().getName());
    assertEquals(ontology("dependsOnRel"), repaired.get("dependsOnRel").getRdfPredicate());
    assertEquals(EXACT_MATCH, repaired.get("synonym").getRdfPredicate(), "the seed keeps its own");
    assertEquals(ontology("sameAs"), repaired.get("sameAs").getRdfPredicate());
    assertEquals(SHARED, repaired.get("feedsA").getRdfPredicate(), "the first by name keeps it");
    assertEquals(ontology("feedsB"), repaired.get("feedsB").getRdfPredicate());
    assertEquals(ontology("isA"), repaired.get("isA").getRdfPredicate(), "subClassOf can seed");
    assertFalse(has(repaired.get("oddFlags"), RelationshipCharacteristic.SYMMETRIC));
    assertFalse(has(repaired.get("oddFlags"), RelationshipCharacteristic.ASYMMETRIC));
    assertFalse(has(repaired.get("ownInverse"), RelationshipCharacteristic.ASYMMETRIC));
    assertEquals(1, repaired.get("owns").getCardinality().getSourceMax());
    assertEquals("\"part.of\"", repaired.get("part.of").getFullyQualifiedName());
  }

  @Test
  void linksStoredUnderNoTypePointAtOneAndABlankOneReadsAsRelatedTo() {
    final RelationshipTypeRepair.Plan plan =
        RelationshipTypeRepair.plan(
            storedBy210(), Set.of("controls", "Holder Of", "holder of", "", "CONTROLS"), Set.of());

    final RelationshipType holderOf = byName(pojos(plan.created())).get("holderOf");
    assertEquals("Holder Of", holderOf.getDisplayName());
    RelationshipTypeValidator.validate(holderOf);
    assertEquals(
        1, plan.created().size(), "a type named in another case, or created for one, is reused");
    assertEquals(
        Set.of(
            new RelationshipTypeRepair.LinkRename("", "relatedTo"),
            new RelationshipTypeRepair.LinkRename("CONTROLS", "controls"),
            new RelationshipTypeRepair.LinkRename("Holder Of", "holderOf"),
            new RelationshipTypeRepair.LinkRename("holder of", "holderOf")),
        Set.copyOf(plan.renames()));
  }

  @Test
  void aLinkTextMatchingOnlyAnotherTypesDisplayNameGetsItsOwnType() {
    final RelationshipTypeRepair.Plan plan =
        RelationshipTypeRepair.plan(storedBy210(), Set.of("Controls Of"), Set.of());

    final RelationshipType controlsOf = byName(pojos(plan.created())).get("controlsOf");
    assertEquals("Controls Of", controlsOf.getDisplayName());
    RelationshipTypeValidator.validate(controlsOf);
    assertEquals(
        List.of(new RelationshipTypeRepair.LinkRename("Controls Of", "controlsOf")),
        plan.renames());
  }

  @Test
  void aTypeWithNoInverseIsPairedWithTheOneTypeNamingIt() {
    final List<ObjectNode> types = oneWayPairs();

    final RelationshipTypeRepair.Plan plan = RelationshipTypeRepair.plan(types, Set.of(), Set.of());

    final Map<String, RelationshipType> repaired = byName(pojos(types));
    assertEquals("controlledBy", repaired.get("controls").getInverse().getName());
    assertEquals("controls", repaired.get("controlledBy").getInverse().getName());
    assertNull(repaired.get("feeds").getInverse(), "two types name it, so neither is chosen");
    assertEquals(
        Set.of("controls"),
        pojos(plan.changed()).stream().map(RelationshipType::getName).collect(Collectors.toSet()));
  }

  @Test
  void aTypeWithLinksAuthoredFromTheHigherTermKeepsNoInverse() {
    final List<ObjectNode> types = oneWayPairs();

    final RelationshipTypeRepair.Plan plan =
        RelationshipTypeRepair.plan(types, Set.of(), Set.of("controls"));

    assertNull(byName(pojos(types)).get("controls").getInverse(), "a paired type reads them back");
    assertTrue(plan.changed().isEmpty());
  }

  @Test
  void aTypeTheRepairDoesNotNeedIsLeftAsStored() {
    final RelationshipTypeRepair.Plan plan =
        RelationshipTypeRepair.plan(storedBy210(), Set.of(), Set.of());

    final Set<String> changed =
        pojos(plan.changed()).stream().map(RelationshipType::getName).collect(Collectors.toSet());
    assertEquals(
        Set.of(
            "peerOf",
            "dependsOnRel",
            "sameAs",
            "feedsB",
            "isA",
            "oddFlags",
            "ownInverse",
            "owns",
            "part.of"),
        changed);
  }

  @Test
  void aSecondRunFindsNothingToRepair() {
    final List<ObjectNode> types = new ArrayList<>(planned(storedBy210()));
    final RelationshipTypeRepair.Plan first =
        RelationshipTypeRepair.plan(types, Set.of("Holder Of"), Set.of());
    types.addAll(first.created());

    final RelationshipTypeRepair.Plan second =
        RelationshipTypeRepair.plan(reloaded(types), Set.of("holderOf"), Set.of());

    assertTrue(second.changed().isEmpty());
    assertTrue(second.created().isEmpty());
    assertTrue(second.renames().isEmpty());
  }

  /** The types as the released 2.1.0 conversion stored each shape 2.0 accepted. */
  private static List<ObjectNode> storedBy210() {
    final List<RelationshipType> types =
        new ArrayList<>(
            MAPPER.map(
                new GlossaryTermRelationSettings()
                    .withRelationTypes(
                        List.of(
                            system("relatedTo").withIsSymmetric(true),
                            system("synonym").withIsSymmetric(true).withRdfPredicate(EXACT_MATCH),
                            custom("controls").withInverseRelation("controlledBy"),
                            custom("controlledBy")
                                .withDisplayName("Controls Of")
                                .withInverseRelation("controls"),
                            custom("peerOf").withIsSymmetric(true).withInverseRelation("relatedTo"),
                            custom("dependsOnRel").withRdfPredicate(URI.create("dependsOn")),
                            custom("sameAs").withRdfPredicate(EXACT_MATCH),
                            custom("feedsA").withRdfPredicate(SHARED),
                            custom("feedsB").withRdfPredicate(SHARED),
                            custom("isA").withRdfPredicate(SUB_CLASS_OF),
                            custom("oddFlags").withIsSymmetric(true).withIsAsymmetric(true),
                            custom("ownInverse")
                                .withIsAsymmetric(true)
                                .withInverseRelation("ownInverse"),
                            custom("owns").withIsFunctional(true),
                            custom("part.of"))),
                "migration-test"));
    // 2.1.0 stored the bare name as the FQN; a functional type with no limit is any other writer's.
    byName(types).get("part.of").setFullyQualifiedName("part.of");
    byName(types).get("owns").setCardinality(null);
    return types.stream().map(type -> (ObjectNode) JsonUtils.valueToTree(type)).toList();
  }

  /** As a stock 2.1.0 upgrade left a name 2.0 defined twice: the copy kept has no inverse. */
  private static List<ObjectNode> oneWayPairs() {
    return MAPPER
        .map(
            new GlossaryTermRelationSettings()
                .withRelationTypes(
                    List.of(
                        custom("controls"),
                        custom("controlledBy").withInverseRelation("controls"),
                        custom("feeds"),
                        custom("fedBy").withInverseRelation("feeds"),
                        custom("suppliedBy").withInverseRelation("feeds"))),
            "migration-test")
        .stream()
        .map(type -> (ObjectNode) JsonUtils.valueToTree(type))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private static List<ObjectNode> planned(final List<ObjectNode> types) {
    final List<ObjectNode> rows = new ArrayList<>(types);
    RelationshipTypeRepair.plan(rows, Set.of(), Set.of());
    return rows;
  }

  /** The rows as the next run reads them back from the table. */
  private static List<ObjectNode> reloaded(final List<ObjectNode> types) {
    return types.stream()
        .map(type -> (ObjectNode) JsonUtils.readTree(type.toString()))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private static List<RelationshipType> pojos(final List<ObjectNode> rows) {
    return rows.stream()
        .map(row -> JsonUtils.readValue(row.toString(), RelationshipType.class))
        .toList();
  }

  private static GlossaryTermRelationType system(final String name) {
    return custom(name).withIsSystemDefined(true);
  }

  private static GlossaryTermRelationType custom(final String name) {
    return new GlossaryTermRelationType()
        .withName(name)
        .withDisplayName(name)
        .withDescription(name)
        .withCategory(RelationCategory.ASSOCIATIVE)
        .withIsCrossGlossaryAllowed(true)
        .withIsSystemDefined(false);
  }

  private static Map<String, RelationshipType> byName(final List<RelationshipType> types) {
    final Map<String, RelationshipType> byName = new HashMap<>();
    Stream.of(types).flatMap(List::stream).forEach(type -> byName.put(type.getName(), type));
    return byName;
  }

  private static boolean has(
      final RelationshipType type, final RelationshipCharacteristic characteristic) {
    return type.getCharacteristics().contains(characteristic);
  }

  private static URI ontology(final String name) {
    return URI.create("https://open-metadata.org/ontology/" + name);
  }
}
