/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.TermReference;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.LabelType;
import org.openmetadata.schema.type.TagLabel.State;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.utils.JsonUtils;

class CsvEntityDiffTest {
  @Test
  void test_preserveEmptyAsExistingAvoidsNullToEmptyDiff() {
    assertNull(CsvEntityDiff.preserveEmptyAsExisting(null, ""));
    assertEquals("", CsvEntityDiff.preserveEmptyAsExisting("", ""));
    assertEquals("", CsvEntityDiff.preserveEmptyAsExisting("old description", ""));
    assertEquals("new description", CsvEntityDiff.preserveEmptyAsExisting(null, "new description"));
  }

  @Test
  void test_resolveTagsPreservesExistingWhenDirectTagsMatchIgnoringDerivedAndMetadata() {
    final List<TagLabel> stored =
        List.of(
            new TagLabel()
                .withTagFQN("PII.Sensitive")
                .withSource(TagSource.CLASSIFICATION)
                .withLabelType(LabelType.MANUAL)
                .withState(State.CONFIRMED)
                .withDescription("Read-only description"),
            new TagLabel()
                .withTagFQN("Derived.Tag")
                .withSource(TagSource.CLASSIFICATION)
                .withLabelType(LabelType.DERIVED));
    final List<TagLabel> incoming =
        List.of(new TagLabel().withTagFQN("PII.Sensitive").withSource(TagSource.CLASSIFICATION));

    assertSame(stored, CsvEntityDiff.resolveTags(stored, incoming));
  }

  @Test
  void test_resolveTagsReturnsIncomingWhenDirectTagsChange() {
    final List<TagLabel> stored =
        List.of(new TagLabel().withTagFQN("PII.Sensitive").withSource(TagSource.CLASSIFICATION));
    final List<TagLabel> incoming =
        List.of(new TagLabel().withTagFQN("PII.None").withSource(TagSource.CLASSIFICATION));

    assertSame(incoming, CsvEntityDiff.resolveTags(stored, incoming));
    assertNull(CsvEntityDiff.resolveTags(stored, List.of()));
  }

  @Test
  void test_resolveTagsReturnsIncomingWhenAPropagatedTagIsRemoved() {
    final List<TagLabel> stored =
        List.of(
            new TagLabel().withTagFQN("PII.Sensitive").withSource(TagSource.CLASSIFICATION),
            new TagLabel()
                .withTagFQN("Propagated.Tag")
                .withSource(TagSource.CLASSIFICATION)
                .withLabelType(LabelType.PROPAGATED));
    final List<TagLabel> incoming =
        List.of(new TagLabel().withTagFQN("PII.Sensitive").withSource(TagSource.CLASSIFICATION));

    assertSame(incoming, CsvEntityDiff.resolveTags(stored, incoming));
  }

  @Test
  void test_nextOrdinalPositionPlacesNewColumnAfterHighestSibling() {
    assertEquals(1, CsvEntityDiff.nextOrdinalPosition(List.of()));
    final List<Column> siblings =
        List.of(
            new Column().withName("a").withOrdinalPosition(1),
            new Column().withName("b").withOrdinalPosition(5));
    assertEquals(6, CsvEntityDiff.nextOrdinalPosition(siblings));
  }

  @Test
  void test_baselineDetectsUnchangedAndChangedMetadata() {
    final UUID ownerId = UUID.randomUUID();
    final Table table =
        new Table()
            .withName("orders")
            .withDisplayName(null)
            .withDescription("Orders table")
            .withOwners(List.of(new EntityReference().withId(ownerId).withType("user")))
            .withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN("Tier.Tier1")
                        .withSource(TagSource.CLASSIFICATION)
                        .withLabelType(LabelType.MANUAL),
                    new TagLabel()
                        .withTagFQN("Derived.Tag")
                        .withSource(TagSource.CLASSIFICATION)
                        .withLabelType(LabelType.DERIVED)));

    final CsvEntityDiff.Baseline before = CsvEntityDiff.capture(table);

    // Same metadata written from CSV (empty string for null displayName, bare TagLabel without
    // labelType, no system-generated tag) -> unchanged!
    table
        .withDisplayName("")
        .withDescription("Orders table")
        .withOwners(List.of(new EntityReference().withId(ownerId).withType("user")))
        .withTags(
            List.of(new TagLabel().withTagFQN("Tier.Tier1").withSource(TagSource.CLASSIFICATION)));
    assertTrue(before.matches(table));

    // Actual description change -> detected!
    table.withDescription("Updated orders table");
    assertFalse(before.matches(table));
  }

  @Test
  void test_isUnchangedIgnoresAuditAndInheritedMetadataOnly() {
    final UUID glossaryId = UUID.randomUUID();
    final UUID ownerId = UUID.randomUUID();
    final UUID domainId = UUID.randomUUID();
    final UUID inheritedDomainId = UUID.randomUUID();

    final GlossaryTerm stored =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withVersion(1.4)
            .withUpdatedAt(1000L)
            .withUpdatedBy("alice")
            .withChangeDescription(new ChangeDescription().withPreviousVersion(1.3))
            .withName("Revenue")
            .withFullyQualifiedName("Finance.Revenue")
            .withGlossary(
                new EntityReference().withId(glossaryId).withType("glossary").withName("Finance"))
            .withDisplayName(null)
            .withDescription("Gross revenue")
            .withEntityStatus(EntityStatus.APPROVED)
            .withSynonyms(List.of("Sales"))
            .withReferences(
                List.of(
                    new TermReference()
                        .withName("Wiki")
                        .withEndpoint(URI.create("https://example.com"))))
            .withOwners(
                List.of(
                    new EntityReference()
                        .withId(ownerId)
                        .withType("user")
                        .withDisplayName("Alice")))
            .withDomains(
                List.of(
                    new EntityReference().withId(domainId).withType("domain"),
                    new EntityReference()
                        .withId(inheritedDomainId)
                        .withType("domain")
                        .withInherited(true)))
            .withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN("PII.None")
                        .withSource(TagSource.CLASSIFICATION)
                        .withLabelType(LabelType.MANUAL)
                        .withDescription("Read-only"),
                    new TagLabel()
                        .withTagFQN("Derived.Tag")
                        .withSource(TagSource.CLASSIFICATION)
                        .withLabelType(LabelType.DERIVED)))
            .withExtension(Map.of("tier", "gold", "costCenter", 42));

    final GlossaryTerm imported =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withVersion(0.1)
            .withUpdatedAt(2000L)
            .withUpdatedBy("bob")
            .withName("Revenue")
            .withFullyQualifiedName("Finance.Revenue")
            .withGlossary(new EntityReference().withId(glossaryId).withType("glossary"))
            .withDisplayName("")
            .withDescription("Gross revenue")
            .withEntityStatus(EntityStatus.APPROVED)
            .withSynonyms(List.of("Sales"))
            .withReferences(
                List.of(
                    new TermReference()
                        .withName("Wiki")
                        .withEndpoint(URI.create("https://example.com"))))
            .withOwners(List.of(new EntityReference().withId(ownerId).withType("user")))
            .withDomains(List.of(new EntityReference().withId(domainId).withType("domain")))
            .withTags(
                List.of(new TagLabel().withTagFQN("PII.None").withSource(TagSource.CLASSIFICATION)))
            .withExtension(Map.of("tier", "gold", "costCenter", 42));

    assertTrue(CsvEntityDiff.isUnchanged(stored, imported));

    // Certification timestamp differences are ignored, while tag FQN changes are detected
    final Table certStored =
        new Table()
            .withName("orders")
            .withCertification(
                new AssetCertification()
                    .withAppliedDate(100L)
                    .withTagLabel(new TagLabel().withTagFQN("Certification.Gold")));
    final Table certSameTag =
        new Table()
            .withName("orders")
            .withCertification(
                new AssetCertification()
                    .withAppliedDate(999L)
                    .withTagLabel(new TagLabel().withTagFQN("Certification.Gold")));
    final Table certDifferentTag =
        new Table()
            .withName("orders")
            .withCertification(
                new AssetCertification()
                    .withAppliedDate(999L)
                    .withTagLabel(new TagLabel().withTagFQN("Certification.Silver")));
    assertTrue(CsvEntityDiff.isUnchanged(certStored, certSameTag));
    assertFalse(CsvEntityDiff.isUnchanged(certStored, certDifferentTag));
  }

  @Test
  void test_isUnchangedDetectsEveryFieldAndCustomPropertyChange() {
    final UUID termA = UUID.randomUUID();
    final UUID ownerId = UUID.randomUUID();
    final GlossaryTerm base =
        new GlossaryTerm()
            .withName("Revenue")
            .withFullyQualifiedName("Finance.Revenue")
            .withDescription("Gross revenue")
            .withEntityStatus(EntityStatus.APPROVED)
            .withSynonyms(List.of("Sales"))
            .withRelatedTerms(
                List.of(
                    new TermRelation()
                        .withRelationType("relatedTo")
                        .withTerm(new EntityReference().withId(termA).withType("glossaryTerm"))))
            .withOwners(List.of(new EntityReference().withId(ownerId).withType("user")))
            .withExtension(Map.of("costCenter", "CC-100"));

    // Custom property value modified
    assertFalse(
        CsvEntityDiff.isUnchanged(
            base, copyTerm(base).withExtension(Map.of("costCenter", "CC-200"))));
    // Custom property added
    assertFalse(
        CsvEntityDiff.isUnchanged(
            base, copyTerm(base).withExtension(Map.of("costCenter", "CC-100", "region", "EMEA"))));
    // Custom property cleared (null or empty map)
    assertFalse(CsvEntityDiff.isUnchanged(base, copyTerm(base).withExtension(null)));
    assertFalse(CsvEntityDiff.isUnchanged(base, copyTerm(base).withExtension(Map.of())));
    // Description cleared
    assertFalse(CsvEntityDiff.isUnchanged(base, copyTerm(base).withDescription("")));
    // Entity status changed
    assertFalse(
        CsvEntityDiff.isUnchanged(base, copyTerm(base).withEntityStatus(EntityStatus.DRAFT)));
    // Synonym changed
    assertFalse(
        CsvEntityDiff.isUnchanged(base, copyTerm(base).withSynonyms(List.of("Sales", "Income"))));
    // Related term relationType changed
    assertFalse(
        CsvEntityDiff.isUnchanged(
            base,
            copyTerm(base)
                .withRelatedTerms(
                    List.of(
                        new TermRelation()
                            .withRelationType("synonym")
                            .withTerm(
                                new EntityReference().withId(termA).withType("glossaryTerm"))))));
    // Owner cleared
    assertFalse(CsvEntityDiff.isUnchanged(base, copyTerm(base).withOwners(List.of())));
    // Soft-deleted entity must never be skipped so restore runs
    assertFalse(CsvEntityDiff.isUnchanged(copyTerm(base).withDeleted(true), copyTerm(base)));
  }

  @Test
  void test_isUnchangedTreatsAnExportedInheritedOwnerAsUnchangedAndDetectsTeamBooleans() {
    final UUID ownerId = UUID.randomUUID();
    final Table inheritedOnly =
        new Table()
            .withName("orders")
            .withOwners(
                List.of(
                    new EntityReference().withId(ownerId).withType("user").withInherited(true)));
    final Table directOwner =
        new Table()
            .withName("orders")
            .withOwners(List.of(new EntityReference().withId(ownerId).withType("user")));
    assertTrue(CsvEntityDiff.isUnchanged(inheritedOnly, directOwner));

    final Team teamTrue = new Team().withName("eng").withIsJoinable(true);
    final Team teamFalse = new Team().withName("eng").withIsJoinable(false);
    assertFalse(CsvEntityDiff.isUnchanged(teamTrue, teamFalse));
  }

  @Test
  void test_isUnchangedDetectsAnInheritedDomainSetDirectly() {
    final EntityReference inherited =
        new EntityReference().withId(UUID.randomUUID()).withType("domain").withInherited(true);
    final EntityReference direct =
        new EntityReference().withId(inherited.getId()).withType("domain");
    final Table stored = new Table().withName("orders").withDomains(List.of(inherited));

    assertFalse(
        CsvEntityDiff.isUnchanged(
            stored, new Table().withName("orders").withDomains(List.of(direct))));
    assertTrue(CsvEntityDiff.isUnchanged(stored, new Table().withName("orders")));
  }

  @Test
  void test_isUnchangedDetectsAnInheritedReferenceAddedToAnotherField() {
    final EntityReference inheritedOwner =
        new EntityReference().withId(UUID.randomUUID()).withType("user").withInherited(true);
    final GlossaryTerm stored =
        new GlossaryTerm().withName("revenue").withOwners(List.of(inheritedOwner));
    final EntityReference direct =
        new EntityReference().withId(inheritedOwner.getId()).withType("user");
    final GlossaryTerm addedAsReviewer =
        new GlossaryTerm()
            .withName("revenue")
            .withOwners(List.of(direct))
            .withReviewers(List.of(direct));

    assertFalse(CsvEntityDiff.isUnchanged(stored, addedAsReviewer));
  }

  @Test
  void test_isUnchangedDetectsColumnCustomPropertyAndDescriptionChanges() {
    final Column colStored =
        new Column()
            .withName("id")
            .withDataType(ColumnDataType.BIGINT)
            .withOrdinalPosition(1)
            .withDescription("Primary key")
            .withExtension(Map.of("piiTier", "low"));
    final Column colSame =
        new Column()
            .withName("id")
            .withDataType(ColumnDataType.BIGINT)
            .withOrdinalPosition(1)
            .withDisplayName("")
            .withDescription("Primary key")
            .withExtension(Map.of("piiTier", "low"));
    final Column colEditedExt =
        new Column()
            .withName("id")
            .withDataType(ColumnDataType.BIGINT)
            .withOrdinalPosition(1)
            .withDescription("Primary key")
            .withExtension(Map.of("piiTier", "high"));

    final Table t1 = new Table().withName("orders").withColumns(List.of(colStored));
    final Table t2 = new Table().withName("orders").withColumns(List.of(colSame));
    final Table t3 = new Table().withName("orders").withColumns(List.of(colEditedExt));

    assertTrue(CsvEntityDiff.isUnchanged(t1, t2));
    assertFalse(CsvEntityDiff.isUnchanged(t1, t3));
  }

  @Test
  void test_isUnchangedDetectsRemovalOfAPropagatedTag() {
    final Table stored =
        new Table()
            .withName("orders")
            .withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN("Propagated.Tag")
                        .withSource(TagSource.CLASSIFICATION)
                        .withLabelType(LabelType.PROPAGATED)));
    final Table exported =
        new Table()
            .withName("orders")
            .withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN("Propagated.Tag")
                        .withSource(TagSource.CLASSIFICATION)));

    assertTrue(CsvEntityDiff.isUnchanged(stored, exported));
    assertFalse(CsvEntityDiff.isUnchanged(stored, new Table().withName("orders")));
  }

  @Test
  void test_isUnchangedComparesStoredAndCsvCustomPropertiesByValue() {
    final Table stored =
        new Table()
            .withName("orders")
            .withExtension(JsonUtils.valueToTree(Map.of("costCenter", "CC-100", "rank", 3)));
    final Table imported =
        new Table().withName("orders").withExtension(Map.of("rank", 3, "costCenter", "CC-100"));

    assertTrue(CsvEntityDiff.isUnchanged(stored, imported));
    assertFalse(
        CsvEntityDiff.isUnchanged(
            stored,
            new Table()
                .withName("orders")
                .withExtension(Map.of("rank", 4, "costCenter", "CC-100"))));
  }

  @Test
  void test_isUnchangedIgnoresHowACsvSpellsTheSameCustomPropertyValue() {
    final Map<String, Object> stored =
        Map.of(
            "rank", 3,
            "window", Map.of("start", 10, "end", 20),
            "grid", Map.of("columns", List.of("a", "b"), "rows", List.of(Map.of("a", "x"))));
    final Map<String, Object> imported =
        Map.of(
            "rank", 3L,
            "window", Map.of("start", 10L, "end", 20L),
            "grid",
                Map.of("columns", List.of("a", "b"), "rows", List.of(Map.of("a", "x", "b", ""))));

    assertTrue(
        CsvEntityDiff.isUnchanged(
            new Table().withName("orders").withExtension(JsonUtils.valueToTree(stored)),
            new Table().withName("orders").withExtension(imported)));
  }

  private static GlossaryTerm copyTerm(final GlossaryTerm source) {
    return new GlossaryTerm()
        .withName(source.getName())
        .withFullyQualifiedName(source.getFullyQualifiedName())
        .withDescription(source.getDescription())
        .withEntityStatus(source.getEntityStatus())
        .withSynonyms(source.getSynonyms())
        .withRelatedTerms(source.getRelatedTerms())
        .withOwners(source.getOwners())
        .withExtension(source.getExtension());
  }

  @ParameterizedTest
  @MethodSource("tableCustomPropertyEdits")
  void test_isUnchangedDetectsEveryEditToATableCustomProperty(
      final List<Map<String, String>> storedRows, final List<Map<String, String>> editedRows) {
    final Table stored = tableWithProperty(tableValue(storedRows));
    final Table columnStored = tableWithColumnProperty(tableValue(storedRows));

    assertTrue(CsvEntityDiff.isUnchanged(stored, tableWithProperty(tableValue(storedRows))));
    assertFalse(CsvEntityDiff.isUnchanged(stored, tableWithProperty(tableValue(editedRows))));
    assertFalse(
        CsvEntityDiff.isUnchanged(columnStored, tableWithColumnProperty(tableValue(editedRows))));
  }

  private static Stream<Arguments> tableCustomPropertyEdits() {
    final Map<String, String> first = Map.of("name", "first", "value", "1");
    final Map<String, String> second = Map.of("name", "second", "value", "2");
    return Stream.of(
        Arguments.of(
            List.of(Map.of("id", "1", "type", "x", "value", "old")),
            List.of(Map.of("id", "1", "type", "x", "value", "new"))),
        Arguments.of(
            List.of(Map.of("tagFQN", "a.b", "value", "old")),
            List.of(Map.of("tagFQN", "a.b", "value", "new"))),
        Arguments.of(List.of(first, second), List.of(second, first)));
  }

  @Test
  void test_isUnchangedComparesReferenceCustomPropertiesById() {
    final UUID first = UUID.randomUUID();
    final UUID second = UUID.randomUUID();
    final Table stored =
        tableWithProperty(
            List.of(userReference(first).withDisplayName("First"), userReference(second)));

    assertTrue(
        CsvEntityDiff.isUnchanged(
            stored, tableWithProperty(List.of(userReference(second), userReference(first)))));
    assertFalse(
        CsvEntityDiff.isUnchanged(stored, tableWithProperty(List.of(userReference(first)))));
    assertTrue(
        CsvEntityDiff.isUnchanged(
            tableWithProperty(userReference(first).withDisplayName("First")),
            tableWithProperty(userReference(first))));
    assertFalse(
        CsvEntityDiff.isUnchanged(
            tableWithProperty(userReference(first)), tableWithProperty(userReference(second))));
  }

  private static Map<String, Object> tableValue(final List<Map<String, String>> rows) {
    return Map.of("columns", rows.get(0).keySet().stream().sorted().toList(), "rows", rows);
  }

  private static Table tableWithProperty(final Object value) {
    return new Table().withName("orders").withExtension(Map.of("property", value));
  }

  private static Table tableWithColumnProperty(final Object value) {
    return new Table()
        .withName("orders")
        .withColumns(
            List.of(
                new Column()
                    .withName("id")
                    .withDataType(ColumnDataType.INT)
                    .withExtension(Map.of("property", value))));
  }

  private static EntityReference userReference(final UUID id) {
    return new EntityReference().withId(id).withType("user");
  }
}
