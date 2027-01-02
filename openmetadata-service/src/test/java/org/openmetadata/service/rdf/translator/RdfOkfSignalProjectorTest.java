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

package org.openmetadata.service.rdf.translator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.update.UpdateAction;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.Histogram;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.rdf.RdfUtils;

class RdfOkfSignalProjectorTest {
  private static final String BASE_URI = "https://open-metadata.org/";
  private static final String OM_NS = "https://open-metadata.org/ontology/";
  private static final String OKF_GRAPH = "https://open-metadata.org/graph/okf-signals";
  private static final UUID TABLE_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
  private static final String TABLE_FQN = "pg.analytics.public.catalog_items";

  private final RdfOkfSignalProjector projector = new RdfOkfSignalProjector(BASE_URI);

  @Test
  void exhaustiveValuesRequireUnsampledFullTableProfileWithoutOthersBucket() {
    final Column status =
        new Column()
            .withName("status")
            .withFullyQualifiedName(TABLE_FQN + ".status")
            .withDataType(ColumnDataType.VARCHAR)
            .withProfile(
                new ColumnProfile()
                    .withName("status")
                    .withDistinctCount(3.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("OPEN", "CLOSED", "PENDING"))
                            .withCounts(List.of(50, 30, 20))));

    final Model fullModel =
        projector.project(baseTable(new TableProfile().withRowCount(100.0), List.of(status)), null);
    final Resource fullCol = columnResource(fullModel, "status");
    assertEquals("'OPEN', 'CLOSED', 'PENDING'", stringProp(fullModel, fullCol, "profileTopValues"));
    assertEquals(Boolean.TRUE, booleanProp(fullModel, fullCol, "isExhaustiveValues"));

    final Model explicitFull =
        projector.project(
            baseTable(
                new TableProfile()
                    .withRowCount(100.0)
                    .withProfileSample(100.0)
                    .withProfileSampleType(TableProfile.ProfileSampleType.PERCENTAGE),
                List.of(status)),
            null);
    assertEquals(
        Boolean.TRUE,
        booleanProp(explicitFull, columnResource(explicitFull, "status"), "isExhaustiveValues"));
    explicitFull.close();

    final Model pctSampled =
        projector.project(
            baseTable(
                new TableProfile().withRowCount(100.0).withProfileSample(5.0), List.of(status)),
            null);
    final Resource pctCol = columnResource(pctSampled, "status");
    assertEquals("'OPEN', 'CLOSED', 'PENDING'", stringProp(pctSampled, pctCol, "profileTopValues"));
    assertEquals(Boolean.FALSE, booleanProp(pctSampled, pctCol, "isExhaustiveValues"));

    final Model rowSampled =
        projector.project(
            baseTable(
                new TableProfile()
                    .withRowCount(100.0)
                    .withProfileSample(1000.0)
                    .withProfileSampleType(TableProfile.ProfileSampleType.ROWS),
                List.of(status)),
            null);
    assertEquals(
        Boolean.FALSE,
        booleanProp(rowSampled, columnResource(rowSampled, "status"), "isExhaustiveValues"));

    final Column withOthers =
        new Column()
            .withName("status")
            .withFullyQualifiedName(TABLE_FQN + ".status")
            .withDataType(ColumnDataType.VARCHAR)
            .withProfile(
                new ColumnProfile()
                    .withName("status")
                    .withDistinctCount(4.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("OPEN", "CLOSED", "Others"))
                            .withCounts(List.of(50, 30, 20))));
    final Model othersModel =
        projector.project(
            baseTable(new TableProfile().withRowCount(100.0), List.of(withOthers)), null);
    assertEquals(
        Boolean.FALSE,
        booleanProp(othersModel, columnResource(othersModel, "status"), "isExhaustiveValues"));
    fullModel.close();
    pctSampled.close();
    rowSampled.close();
    othersModel.close();
  }

  @Test
  void uniquenessRequiresUnsampledFullTableProfileWithZeroNullsAndFullDistinctness() {
    final Column idCol =
        new Column()
            .withName("item_id")
            .withFullyQualifiedName(TABLE_FQN + ".item_id")
            .withDataType(ColumnDataType.BIGINT)
            .withConstraint(ColumnConstraint.PRIMARY_KEY)
            .withProfile(
                new ColumnProfile()
                    .withName("item_id")
                    .withValuesCount(100.0)
                    .withNullCount(0.0)
                    .withDistinctCount(100.0));
    final Column dupCol =
        new Column()
            .withName("sku")
            .withFullyQualifiedName(TABLE_FQN + ".sku")
            .withDataType(ColumnDataType.VARCHAR)
            .withConstraint(ColumnConstraint.UNIQUE)
            .withProfile(
                new ColumnProfile()
                    .withName("sku")
                    .withValuesCount(100.0)
                    .withNullCount(0.0)
                    .withDistinctCount(99.0));

    final Model fullModel =
        projector.project(
            baseTable(new TableProfile().withRowCount(100.0), List.of(idCol, dupCol)), null);
    assertEquals(
        Boolean.TRUE, booleanProp(fullModel, columnResource(fullModel, "item_id"), "isUnique"));
    assertFalse(hasProp(fullModel, columnResource(fullModel, "sku"), "isUnique"));

    final Model sampledModel =
        projector.project(
            baseTable(
                new TableProfile()
                    .withRowCount(100.0)
                    .withProfileSample(25.0)
                    .withProfileSampleType(TableProfile.ProfileSampleType.PERCENTAGE),
                List.of(idCol)),
            null);
    assertFalse(hasProp(sampledModel, columnResource(sampledModel, "item_id"), "isUnique"));
    fullModel.close();
    sampledModel.close();
  }

  @Test
  void emitsSampleValuesSentinelsDelimitedListsAngleTagsAndCaseDrift() {
    final Column note =
        new Column()
            .withName("note")
            .withFullyQualifiedName(TABLE_FQN + ".note")
            .withDataType(ColumnDataType.VARCHAR);
    final Column polarity =
        new Column()
            .withName("polarity")
            .withFullyQualifiedName(TABLE_FQN + ".polarity")
            .withDataType(ColumnDataType.VARCHAR);
    final Column colors =
        new Column()
            .withName("colors")
            .withFullyQualifiedName(TABLE_FQN + ".colors")
            .withDataType(ColumnDataType.VARCHAR);
    final Column tags =
        new Column()
            .withName("tags")
            .withFullyQualifiedName(TABLE_FQN + ".tags")
            .withDataType(ColumnDataType.VARCHAR);
    final TableData samples =
        new TableData()
            .withColumns(List.of("note", "polarity", "colors", "tags"))
            .withRows(
                List.of(
                    List.of("N/A", "+", "Red, Blue", "<java><sql>"),
                    List.of("   ", "-", "red, Green", "<python><spark>"),
                    List.of("valid", "+", "Blue, Green", "<sql>")));

    final Model model =
        projector.project(
            baseTable(new TableProfile().withRowCount(3.0), List.of(note, polarity, colors, tags)),
            samples);

    final Resource noteRes = columnResource(model, "note");
    assertEquals("N/A | valid", stringProp(model, noteRes, "profileSampleValues"));
    assertEquals("N/A, (empty/blank string)", stringProp(model, noteRes, "sentinelValues"));
    assertFalse(
        hasProp(model, columnResource(model, "polarity"), "sentinelValues"),
        "polarity '-' alongside '+' must not be flagged as missing sentinel");

    final Resource colorsRes = columnResource(model, "colors");
    assertEquals(", ", stringProp(model, colorsRes, "delimitedSeparator"));
    assertEquals("Red, Blue", stringProp(model, colorsRes, "delimitedExample"));
    assertTrue(
        stringProp(model, colorsRes, "splitTokenCaseDrift").contains("'Red' vs 'red'"),
        "case variants across comma-delimited tokens must emit splitTokenCaseDrift");

    final Resource tagsRes = columnResource(model, "tags");
    assertTrue(stringProp(model, tagsRes, "delimitedSeparator").startsWith("<tag>"));
    assertEquals("<java><sql>", stringProp(model, tagsRes, "delimitedExample"));
    model.close();
  }

  @Test
  void zeroRiskAndNonPositiveAnomalyHonorOnePercentPrevalenceThreshold() {
    final Column amountAboveThreshold =
        new Column()
            .withName("amount")
            .withFullyQualifiedName(TABLE_FQN + ".amount")
            .withDataType(ColumnDataType.DECIMAL)
            .withProfile(
                new ColumnProfile()
                    .withName("amount")
                    .withDistinctCount(4.0)
                    .withMin(-10.0)
                    .withMax(500.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("-10", "0", "50", "500"))
                            .withCounts(List.of(2, 1, 97, 100))));
    final Column amountBelowThreshold =
        new Column()
            .withName("revenue")
            .withFullyQualifiedName(TABLE_FQN + ".revenue")
            .withDataType(ColumnDataType.DECIMAL)
            .withProfile(
                new ColumnProfile()
                    .withName("revenue")
                    .withDistinctCount(3.0)
                    .withMin(-1.0)
                    .withMax(100.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("-1", "10", "100"))
                            .withCounts(List.of(1, 100, 99))));
    final Column heightFromHistogram =
        new Column()
            .withName("height")
            .withFullyQualifiedName(TABLE_FQN + ".height")
            .withDataType(ColumnDataType.DOUBLE)
            .withProfile(
                new ColumnProfile()
                    .withName("height")
                    .withDistinctCount(10.0)
                    .withMin(0.0)
                    .withMax(210.0)
                    .withHistogram(
                        new Histogram()
                            .withBoundaries(List.of("0.00 to 0.00", "150.00 to 210.00"))
                            .withFrequencies(List.of(30, 70))));
    final Column signedScore =
        new Column()
            .withName("score")
            .withFullyQualifiedName(TABLE_FQN + ".score")
            .withDataType(ColumnDataType.INT)
            .withProfile(
                new ColumnProfile()
                    .withName("score")
                    .withDistinctCount(4.0)
                    .withMin(-5.0)
                    .withMax(50.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("-5", "10", "20", "50"))
                            .withCounts(List.of(5, 30, 35, 30))));

    final Model model =
        projector.project(
            baseTable(
                new TableProfile().withRowCount(200.0),
                List.of(
                    amountAboveThreshold, amountBelowThreshold, heightFromHistogram, signedScore)),
            null);

    assertEquals(
        Boolean.TRUE, booleanProp(model, columnResource(model, "amount"), "profileZeroRisk"));
    assertTrue(
        stringProp(model, columnResource(model, "amount"), "nonPositiveAnomaly")
            .contains("2 negative and 1 zero values out of 200 rows"));
    assertFalse(
        hasProp(model, columnResource(model, "revenue"), "nonPositiveAnomaly"),
        "0.5% non-positive prevalence is below the 1.0% threshold");
    assertTrue(
        stringProp(model, columnResource(model, "height"), "nonPositiveAnomaly")
            .contains("30 zero sentinel values out of 100 non-null rows"));
    assertFalse(
        hasProp(model, columnResource(model, "score"), "nonPositiveAnomaly"),
        "signed non-measure columns must be excluded");
    model.close();
  }

  @Test
  void emitsNoisyDomainDocEnumDriftMixedNumericTextStructuredMapAndPairedDisplay() {
    final Column category =
        new Column()
            .withName("tier")
            .withFullyQualifiedName(TABLE_FQN + ".tier")
            .withDataType(ColumnDataType.VARCHAR)
            .withDescription("Valid tier values: 'Gold', 'Silver'")
            .withProfile(
                new ColumnProfile()
                    .withName("tier")
                    .withDistinctCount(5.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("Gold", "Silver", "Bronze", "err_1", "bad#2"))
                            .withCounts(List.of(60, 40, 15, 1, 1))));
    final Column docWithExamples =
        new Column()
            .withName("region")
            .withFullyQualifiedName(TABLE_FQN + ".region")
            .withDataType(ColumnDataType.VARCHAR)
            .withDescription("Region code, e.g. 'US', 'EU'")
            .withProfile(
                new ColumnProfile()
                    .withName("region")
                    .withDistinctCount(3.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("US", "EU", "APAC"))
                            .withCounts(List.of(50, 40, 20))));
    final Column frameVersion =
        new Column()
            .withName("frame_version")
            .withFullyQualifiedName(TABLE_FQN + ".frame_version")
            .withDataType(ColumnDataType.VARCHAR)
            .withProfile(
                new ColumnProfile()
                    .withName("frame_version")
                    .withDistinctCount(3.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("2003", "2015", "future"))
                            .withCounts(List.of(50, 40, 20))));
    final Column legalities =
        new Column()
            .withName("legalities")
            .withFullyQualifiedName(TABLE_FQN + ".legalities")
            .withDataType(ColumnDataType.VARCHAR)
            .withProfile(
                new ColumnProfile()
                    .withName("legalities")
                    .withDistinctCount(2.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(
                                List.of(
                                    "{'brawl': True, 'commander': False}",
                                    "{'brawl': False, 'commander': True}"))
                            .withCounts(List.of(60, 50))));
    final Column millis =
        new Column()
            .withName("milliseconds")
            .withFullyQualifiedName(TABLE_FQN + ".milliseconds")
            .withDataType(ColumnDataType.INT);
    final Column duration =
        new Column()
            .withName("duration")
            .withFullyQualifiedName(TABLE_FQN + ".duration")
            .withDataType(ColumnDataType.VARCHAR);
    final TableData samples =
        new TableData()
            .withColumns(List.of("milliseconds", "duration"))
            .withRows(
                List.of(
                    List.of(90500, "1:30.500"),
                    List.of(125000, "2:05.000"),
                    List.of(61250, "1:01.250")));

    final Model model =
        projector.project(
            baseTable(
                new TableProfile().withRowCount(117.0),
                List.of(category, docWithExamples, frameVersion, legalities, millis, duration)),
            samples);

    final Resource tierRes = columnResource(model, "tier");
    assertEquals("'Gold', 'Silver', 'Bronze'", stringProp(model, tierRes, "validDomainValues"));
    assertEquals("'err_1', 'bad#2'", stringProp(model, tierRes, "noisyTailValues"));
    assertTrue(stringProp(model, tierRes, "docEnumDrift").contains("'Bronze'"));
    assertFalse(
        hasProp(model, columnResource(model, "region"), "docEnumDrift"),
        "descriptions containing 'e.g.' are non-exhaustive examples");
    assertTrue(
        stringProp(model, columnResource(model, "frame_version"), "mixedNumericTextOrder")
            .contains("'future' above '2015'"));
    assertTrue(
        stringProp(model, columnResource(model, "legalities"), "structuredMapColumn")
            .contains("[brawl, commander]"));
    assertEquals(
        "sort/compare numerically by milliseconds, project formatted display column duration when units are unspecified",
        stringProp(model, columnResource(model, "milliseconds"), "pairedDisplayColumn"));
    model.close();
  }

  @Test
  void emitsTableRowCountTemporalSpanAndTightenedDualGrainBand() {
    final Column id =
        new Column()
            .withName("id")
            .withFullyQualifiedName(TABLE_FQN + ".id")
            .withDataType(ColumnDataType.BIGINT)
            .withConstraint(ColumnConstraint.PRIMARY_KEY)
            .withProfile(new ColumnProfile().withName("id").withDistinctCount(150.0));
    final Column name =
        new Column()
            .withName("name")
            .withFullyQualifiedName(TABLE_FQN + ".name")
            .withDataType(ColumnDataType.VARCHAR)
            .withProfile(
                new ColumnProfile()
                    .withName("name")
                    .withValuesCount(150.0)
                    .withDistinctCount(100.0));
    final Column birthDate =
        new Column()
            .withName("birth_date")
            .withFullyQualifiedName(TABLE_FQN + ".birth_date")
            .withDataType(ColumnDataType.DATE)
            .withProfile(
                new ColumnProfile()
                    .withName("birth_date")
                    .withMin("1970-01-01")
                    .withMax("2000-01-01"));
    final Column createdAt =
        new Column()
            .withName("created_at")
            .withFullyQualifiedName(TABLE_FQN + ".created_at")
            .withDataType(ColumnDataType.TIMESTAMP)
            .withProfile(
                new ColumnProfile()
                    .withName("created_at")
                    .withMin("2024-01-15T00:00:00Z")
                    .withMax("2025-06-30T00:00:00Z"));

    final Model inBand =
        projector.project(
            baseTable(
                new TableProfile().withRowCount(150.0), List.of(id, name, birthDate, createdAt)),
            null);
    final Resource tableRes = inBand.createResource(BASE_URI + "entity/table/" + TABLE_ID);
    final Literal rowCountLit =
        tableRes.getRequiredProperty(inBand.createProperty(OM_NS, "rowCount")).getLiteral();
    assertEquals(150L, rowCountLit.getLong());
    assertEquals(XSDDatatype.XSDlong.getURI(), rowCountLit.getDatatypeURI());
    assertEquals("created_at", stringProp(inBand, tableRes, "temporalDateColumn"));
    assertEquals("2024-01-15", stringProp(inBand, tableRes, "temporalMin"));
    assertEquals("2025-06-30", stringProp(inBand, tableRes, "temporalMax"));
    assertTrue(
        stringProp(inBand, tableRes, "dualGrainEntity")
            .contains("row_grain=id (150 rows) vs natural_entity=name (100 distinct)"));

    // High duplication ratio (>= 2.0x) must NOT emit om:dualGrainEntity
    final Column highDupName =
        new Column()
            .withName("name")
            .withFullyQualifiedName(TABLE_FQN + ".name")
            .withDataType(ColumnDataType.VARCHAR)
            .withProfile(
                new ColumnProfile()
                    .withName("name")
                    .withValuesCount(150.0)
                    .withDistinctCount(75.0));
    final Model highDup =
        projector.project(
            baseTable(new TableProfile().withRowCount(150.0), List.of(id, highDupName)), null);
    assertFalse(
        hasProp(
            highDup,
            highDup.createResource(BASE_URI + "entity/table/" + TABLE_ID),
            "dualGrainEntity"),
        "ratio >= 2.0x must not emit dualGrainEntity");

    // Sampled profile must NOT emit om:dualGrainEntity
    final Model sampled =
        projector.project(
            baseTable(
                new TableProfile().withRowCount(150.0).withProfileSample(10.0), List.of(id, name)),
            null);
    assertFalse(
        hasProp(
            sampled,
            sampled.createResource(BASE_URI + "entity/table/" + TABLE_ID),
            "dualGrainEntity"));
    inBand.close();
    highDup.close();
    sampled.close();
  }

  @Test
  void piiSensitiveColumnsNeverEmitValueSignals() {
    final TagLabel piiTag = new TagLabel().withTagFQN("PII.Sensitive");
    final Column ssn =
        new Column()
            .withName("ssn")
            .withFullyQualifiedName(TABLE_FQN + ".ssn")
            .withDataType(ColumnDataType.VARCHAR)
            .withTags(List.of(piiTag))
            .withProfile(
                new ColumnProfile()
                    .withName("ssn")
                    .withDistinctCount(2.0)
                    .withCardinalityDistribution(
                        new CardinalityDistribution()
                            .withCategories(List.of("111-11-1111", "222-22-2222"))
                            .withCounts(List.of(10, 10))));
    final TableData samples =
        new TableData().withColumns(List.of("ssn")).withRows(List.of(List.of("111-11-1111")));

    final Model model =
        projector.project(baseTable(new TableProfile().withRowCount(20.0), List.of(ssn)), samples);

    final Resource ssnRes = columnResource(model, "ssn");
    assertFalse(hasProp(model, ssnRes, "profileTopValues"));
    assertFalse(hasProp(model, ssnRes, "profileSampleValues"));
    model.close();
  }

  @Test
  void atomicUpsertReplacesStaleOwnedSignalsPreservesExternalSignalsAndDeleteClearsAll() {
    final Dataset dataset = DatasetFactory.create();
    try {
      final Column oldCol =
          new Column()
              .withName("old_status")
              .withFullyQualifiedName(TABLE_FQN + ".old_status")
              .withDataType(ColumnDataType.VARCHAR)
              .withProfile(
                  new ColumnProfile()
                      .withName("old_status")
                      .withDistinctCount(2.0)
                      .withCardinalityDistribution(
                          new CardinalityDistribution().withCategories(List.of("A", "B"))));
      final Table v1 = baseTable(new TableProfile().withRowCount(10.0), List.of(oldCol));
      final Model m1 = projector.project(v1, null);
      UpdateAction.parseExecute(projector.buildUpsertUpdate(v1, m1), dataset);
      m1.close();

      // External SQL-parity enricher adds om:derivedColumnDrift to graph/okf-signals
      final Model okfGraph = dataset.getNamedModel(OKF_GRAPH);
      final Resource oldColRes =
          okfGraph.createResource(RdfUtils.columnUri(BASE_URI, TABLE_FQN + ".old_status"));
      final Property externalDrift = okfGraph.createProperty(OM_NS, "derivedColumnDrift");
      okfGraph.add(oldColRes, externalDrift, "Recompute exact ratio");

      // Re-project with updated schema (old_status dropped, new_status added, rowCount updated)
      final Column newCol =
          new Column()
              .withName("new_status")
              .withFullyQualifiedName(TABLE_FQN + ".new_status")
              .withDataType(ColumnDataType.VARCHAR)
              .withProfile(
                  new ColumnProfile()
                      .withName("new_status")
                      .withDistinctCount(2.0)
                      .withCardinalityDistribution(
                          new CardinalityDistribution().withCategories(List.of("X", "Y"))));
      final Table v2 = baseTable(new TableProfile().withRowCount(25.0), List.of(newCol));
      final Model m2 = projector.project(v2, null);
      UpdateAction.parseExecute(projector.buildUpsertUpdate(v2, m2), dataset);
      m2.close();

      final Resource tableRes = okfGraph.createResource(BASE_URI + "entity/table/" + TABLE_ID);
      assertEquals(
          25L, tableRes.getRequiredProperty(okfGraph.createProperty(OM_NS, "rowCount")).getLong());
      assertFalse(
          hasProp(okfGraph, oldColRes, "profileTopValues"),
          "dropped column's owned OKF signal must be removed on re-projection");
      assertEquals(
          "'X', 'Y'",
          stringProp(okfGraph, columnResource(okfGraph, "new_status"), "profileTopValues"));
      assertTrue(
          okfGraph.contains(oldColRes, externalDrift, "Recompute exact ratio"),
          "external SQL-parity predicates must survive catalog re-projection");

      // Deleting the table removes ALL OKF triples for the table and its columns
      UpdateAction.parseExecute(projector.buildDeleteUpdate(TABLE_ID, null), dataset);
      assertTrue(
          okfGraph.isEmpty(), "deleting a table clears all its triples from graph/okf-signals");
    } finally {
      dataset.close();
    }
  }

  private static Table baseTable(final TableProfile profile, final List<Column> columns) {
    return new Table()
        .withId(TABLE_ID)
        .withName("catalog_items")
        .withFullyQualifiedName(TABLE_FQN)
        .withProfile(profile)
        .withColumns(columns);
  }

  private static Resource columnResource(final Model model, final String colName) {
    return model.createResource(RdfUtils.columnUri(BASE_URI, TABLE_FQN + "." + colName));
  }

  private static boolean hasProp(
      final Model model, final Resource subject, final String localName) {
    return model.contains(subject, model.createProperty(OM_NS, localName));
  }

  private static String stringProp(
      final Model model, final Resource subject, final String localName) {
    return subject.getRequiredProperty(model.createProperty(OM_NS, localName)).getString();
  }

  private static Boolean booleanProp(
      final Model model, final Resource subject, final String localName) {
    return subject.getRequiredProperty(model.createProperty(OM_NS, localName)).getBoolean();
  }
}
