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

package org.openmetadata.service.migration.utils.v210;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.configuration.GlossaryTermRelationSettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationType;
import org.openmetadata.schema.configuration.RelationCardinality;
import org.openmetadata.schema.configuration.RelationCategory;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.RelationshipCharacteristic;
import org.openmetadata.schema.type.RelationshipTypeCategory;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.ontology.LegacyRelationshipTypeMapper;
import org.openmetadata.service.ontology.RelationshipTypeIds;
import org.openmetadata.service.ontology.RelationshipTypeValidator;

class OntologyMigrationTest {
  private static final LegacyRelationshipTypeMapper MAPPER =
      new LegacyRelationshipTypeMapper(
          Clock.fixed(Instant.parse("2026-07-18T00:00:00Z"), ZoneOffset.UTC));

  @Test
  void convertsLegacyDefinitionWithoutLosingOwlSemantics() {
    GlossaryTermRelationType configuredType =
        baseType()
            .withRdfPredicate(URI.create("https://example.org/prescribes"))
            .withDomain(List.of("Medical.Concept", "https://example.org/ExternalClass"))
            .withIsFunctional(true)
            .withIsAsymmetric(true)
            .withCardinality(RelationCardinality.CUSTOM);

    RelationshipType relationshipType = MAPPER.map(configuredType, "migration-test");

    assertEquals(RelationshipTypeIds.stableId("prescribes"), relationshipType.getId());
    assertEquals(RelationshipTypeCategory.CUSTOM, relationshipType.getCategory());
    assertEquals(URI.create("https://example.org/prescribes"), relationshipType.getRdfPredicate());
    assertEquals(2, relationshipType.getDomain().size());
    assertTrue(relationshipType.getDomain().iterator().next().getIri().isAbsolute());
    assertTrue(
        relationshipType.getCharacteristics().contains(RelationshipCharacteristic.FUNCTIONAL));
    assertTrue(
        relationshipType.getCharacteristics().contains(RelationshipCharacteristic.ASYMMETRIC));
    assertEquals(1, relationshipType.getCardinality().getSourceMax());
    assertNull(relationshipType.getCardinality().getTargetMax());
  }

  @Test
  void mapsPresetCardinalityToExplicitLimits() {
    GlossaryTermRelationType configuredType =
        baseType().withCardinality(RelationCardinality.ONE_TO_MANY);

    RelationshipType relationshipType = MAPPER.map(configuredType, "migration-test");

    assertNull(relationshipType.getCardinality().getSourceMax());
    assertEquals(1, relationshipType.getCardinality().getTargetMax());
  }

  @Test
  void leavesUnconfiguredCardinalityAbsent() {
    RelationshipType relationshipType = MAPPER.map(baseType(), "migration-test");

    assertNull(relationshipType.getCardinality());
  }

  @Test
  void createsTheInverseTypeAFreeTextInverseNamed() {
    ObjectNode settings =
        settingsOf(baseType().withName("dependsOn").withInverseRelation("Dependency Of"));

    List<OntologyMigration.InverseRename> renames =
        OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationSettings repaired = toSettings(settings);
    GlossaryTermRelationType created = typeNamed(repaired, "dependencyOf");
    assertEquals("Dependency Of", created.getDisplayName());
    assertEquals("dependsOn", created.getInverseRelation());
    assertEquals(RelationCategory.ASSOCIATIVE, created.getCategory());
    assertEquals(Boolean.FALSE, created.getIsSystemDefined());
    assertEquals("dependencyOf", typeNamed(repaired, "dependsOn").getInverseRelation());
    assertEquals(
        List.of(new OntologyMigration.InverseRename("Dependency Of", "dependencyOf")), renames);
    List<RelationshipType> mapped = MAPPER.map(repaired, "migration-test");
    assertEquals("dependencyOf", typeIn(mapped, "dependsOn").getInverse().getName());
    assertEquals("dependsOn", typeIn(mapped, "dependencyOf").getInverse().getName());
  }

  @Test
  void createdInverseMirrorsTheDirectionalConstraints() {
    ObjectNode settings =
        settingsOf(
            baseType()
                .withName("dependsOn")
                .withInverseRelation("Dependency Of")
                .withCardinality(RelationCardinality.ONE_TO_MANY)
                .withIsFunctional(true)
                .withIsTransitive(true)
                .withDomain(List.of("Source.Class"))
                .withRange(List.of("Target.Class")));

    OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationType created = typeNamed(toSettings(settings), "dependencyOf");
    assertEquals(RelationCardinality.MANY_TO_ONE, created.getCardinality());
    assertEquals(Boolean.TRUE, created.getIsInverseFunctional());
    assertEquals(Boolean.FALSE, created.getIsFunctional());
    assertEquals(Boolean.TRUE, created.getIsTransitive());
    assertEquals(List.of("Target.Class"), created.getDomain());
    assertEquals(List.of("Source.Class"), created.getRange());
  }

  @Test
  void resolvesAnInverseThatNamesAnExistingTypeInAnotherCase() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("parentOf").withInverseRelation("ChildOf"),
            baseType().withName("childOf").withInverseRelation("parentOf"));

    List<OntologyMigration.InverseRename> renames =
        OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationSettings repaired = toSettings(settings);
    assertEquals(2, repaired.getRelationTypes().size(), "no type is created for a known type");
    assertEquals("childOf", typeNamed(repaired, "parentOf").getInverseRelation());
    assertEquals(List.of(new OntologyMigration.InverseRename("ChildOf", "childOf")), renames);
  }

  @Test
  void anInverseMatchingOnlyAnotherTypesDisplayNameGetsItsOwnType() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("controls").withInverseRelation("controlledBy"),
            baseType()
                .withName("controlledBy")
                .withDisplayName("Controlled By")
                .withInverseRelation("controls"),
            baseType().withName("regulates").withInverseRelation("Controlled By"));

    List<OntologyMigration.InverseRename> renames =
        OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationSettings repaired = toSettings(settings);
    GlossaryTermRelationType created = typeNamed(repaired, "controlledBy2");
    assertEquals("Controlled By", created.getDisplayName());
    assertEquals("regulates", created.getInverseRelation());
    assertEquals("controlledBy2", typeNamed(repaired, "regulates").getInverseRelation());
    assertEquals("controls", typeNamed(repaired, "controlledBy").getInverseRelation());
    assertEquals(
        List.of(new OntologyMigration.InverseRename("Controlled By", "controlledBy2")), renames);
    assertEquals(4, MAPPER.map(repaired, "migration-test").size());
  }

  @Test
  void typesThatNameTheSameMissingInverseShareOneCreatedType() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("feeds").withInverseRelation("Fed By"),
            baseType().withName("supplies").withInverseRelation("Fed By"));

    List<OntologyMigration.InverseRename> renames =
        OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationSettings repaired = toSettings(settings);
    assertEquals(3, repaired.getRelationTypes().size());
    assertEquals("fedBy", typeNamed(repaired, "supplies").getInverseRelation());
    assertEquals("feeds", typeNamed(repaired, "fedBy").getInverseRelation());
    assertEquals(List.of(new OntologyMigration.InverseRename("Fed By", "fedBy")), renames);
    assertEquals(3, MAPPER.map(repaired, "migration-test").size());
  }

  @Test
  void generatedNameNeverCollidesWithAnExistingType() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("fedBy").withDisplayName("Supplied From"),
            baseType().withName("feeds").withInverseRelation("Fed-By!"),
            baseType().withName("reports").withInverseRelation("2nd Line"));

    OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationSettings repaired = toSettings(settings);
    assertEquals("fedBy2", typeNamed(repaired, "feeds").getInverseRelation());
    assertEquals("Fed-By!", typeNamed(repaired, "fedBy2").getDisplayName());
    assertEquals("inverseOfReports", typeNamed(repaired, "reports").getInverseRelation());
  }

  @Test
  void leavesResolvedInversesAloneAndDropsABlankOne() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("broader").withInverseRelation("narrower"),
            baseType().withName("narrower").withInverseRelation("broader"),
            baseType().withName("mentions").withInverseRelation(" "));

    List<OntologyMigration.InverseRename> renames =
        OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationSettings repaired = toSettings(settings);
    assertTrue(renames.isEmpty());
    assertEquals(3, repaired.getRelationTypes().size());
    assertEquals("narrower", typeNamed(repaired, "broader").getInverseRelation());
    assertNull(typeNamed(repaired, "mentions").getInverseRelation());
  }

  @Test
  void aSymmetricTypesFreeTextInverseIsTheTypeItself() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("peerOf").withIsSymmetric(true).withInverseRelation("Peer Of"));

    List<OntologyMigration.InverseRename> renames =
        OntologyMigration.resolveUnresolvedInverses(settings);

    GlossaryTermRelationSettings repaired = toSettings(settings);
    assertEquals(1, repaired.getRelationTypes().size(), "no second type is created");
    assertEquals("peerOf", typeNamed(repaired, "peerOf").getInverseRelation());
    assertEquals(List.of(new OntologyMigration.InverseRename("Peer Of", "peerOf")), renames);
    MAPPER.map(repaired, "migration-test").forEach(RelationshipTypeValidator::validate);
  }

  @Test
  void aNameDefinedTwiceKeepsTheSystemDefinitionElseTheFirst() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("relatedTo").withDescription("custom copy"),
            baseType().withName("owns").withDescription("first"),
            baseType().withName("relatedTo").withIsSystemDefined(true).withDescription("system"),
            baseType().withName("owns").withDescription("second"));

    List<String> duplicates = OntologyMigration.dropDuplicateNames(settings);

    GlossaryTermRelationSettings deduplicated = toSettings(settings);
    assertEquals(List.of("relatedTo", "owns"), duplicates);
    assertEquals(
        List.of("relatedTo", "owns"),
        deduplicated.getRelationTypes().stream().map(GlossaryTermRelationType::getName).toList());
    assertEquals("system", typeNamed(deduplicated, "relatedTo").getDescription());
    assertEquals("first", typeNamed(deduplicated, "owns").getDescription());
  }

  @Test
  void everyTypeTheRepairCreatesPassesTheChecksA21SaveRuns() {
    ObjectNode settings =
        settingsOf(
            baseType().withName("dependsOn").withInverseRelation("Dependency Of"),
            baseType()
                .withName("owns")
                .withIsAsymmetric(true)
                .withIsFunctional(true)
                .withInverseRelation("Owned By"));

    OntologyMigration.resolveUnresolvedInverses(settings);

    MAPPER.map(toSettings(settings), "migration-test").forEach(RelationshipTypeValidator::validate);
  }

  @Test
  void aSecondRunFindsNothingToRepair() {
    ObjectNode settings =
        settingsOf(baseType().withName("dependsOn").withInverseRelation("Dependency Of"));
    OntologyMigration.resolveUnresolvedInverses(settings);
    String afterFirstRun = settings.toString();

    List<OntologyMigration.InverseRename> renames =
        OntologyMigration.resolveUnresolvedInverses(settings);

    assertTrue(renames.isEmpty());
    assertEquals(afterFirstRun, settings.toString());
  }

  private static ObjectNode settingsOf(GlossaryTermRelationType... relationTypes) {
    return (ObjectNode)
        JsonUtils.valueToTree(
            new GlossaryTermRelationSettings().withRelationTypes(List.of(relationTypes)));
  }

  private static GlossaryTermRelationSettings toSettings(ObjectNode settings) {
    return JsonUtils.convertValue(settings, GlossaryTermRelationSettings.class);
  }

  private static GlossaryTermRelationType typeNamed(
      GlossaryTermRelationSettings settings, String name) {
    return settings.getRelationTypes().stream()
        .filter(type -> name.equals(type.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static RelationshipType typeIn(List<RelationshipType> types, String name) {
    return types.stream().filter(type -> name.equals(type.getName())).findFirst().orElseThrow();
  }

  private static GlossaryTermRelationType baseType() {
    return new GlossaryTermRelationType()
        .withName("prescribes")
        .withDisplayName("Prescribes")
        .withDescription("A prescription relation")
        .withCategory(RelationCategory.ASSOCIATIVE)
        .withIsCrossGlossaryAllowed(true)
        .withIsSystemDefined(false);
  }
}
