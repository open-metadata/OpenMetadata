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
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.data.NativeOntologyCount;
import org.openmetadata.schema.api.data.NativeOntologyCount.State;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.PartitionColumnDetails;
import org.openmetadata.schema.type.PartitionProfilerConfig;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TablePartition;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TableProfilerConfig;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyCountRules.ClassRows;
import org.openmetadata.service.ontology.OntologyCountRules.Facts;
import org.openmetadata.service.ontology.OntologyCountRules.Relation;

/**
 * Each case builds a class of orders whose identity table joins to a class of customers, hands the
 * rules the catalog and the stored profiles, and reads the state and the number back.
 */
class OntologyCountRulesTest {
  private static final long PROFILED_AT = 1_700_000_000_000L;
  private static final UUID ORDER = new UUID(0, 1);
  private static final UUID CUSTOMER = new UUID(0, 2);
  private static final UUID PLACED_BY = new UUID(0, 3);
  private static final UUID ORDERS_TABLE = new UUID(1, 1);
  private static final UUID CUSTOMERS_TABLE = new UUID(1, 2);
  private static final UUID LINKS_TABLE = new UUID(1, 3);
  private static final String ORDERS_FQN = "shop.db.public.orders";
  private static final String CUSTOMERS_FQN = "shop.db.public.customers";

  @Test
  void aOneColumnKeyThatCoveredTheWholeTableCountsItsDistinctValues() {
    final var world = new World();
    assertExact(100, world.records(ORDER));
    assertEquals(PROFILED_AT, world.records(ORDER).getProfiledAt());
  }

  @Test
  void theTableRowCountIsNeverReadWhetherItIsAboveOrBelowTheDistinctValues() {
    for (final double rowCount : new double[] {103, 97}) {
      final var world = new World();
      world.tableProfile.withRowCount(rowCount);
      assertExact(100, world.records(ORDER));
    }
  }

  @Test
  void aKeyWithDuplicatesStillCountsItsDistinctValuesButGivesNoLinks() {
    final var world = new World();
    world.metrics("id", 100, 0, 90);
    assertExact(90, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aSingleKeyColumnWithNullsCountsItsDistinctValuesButGivesNoLinks() {
    final var world = new World();
    world.metrics("id", 95, 5, 95);
    assertExact(95, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aTwoColumnDeclaredPrimaryKeyWithNoNullsCountsOnAnEnforcingEngine() {
    final var world = World.twoColumnKey("Postgres");
    assertExact(100, world.records(ORDER));
    assertExact(100, world.links());
  }

  @Test
  void aTwoColumnKeyWithNullsInOneColumnCountsTheValuesOfThatColumn() {
    final var world = World.twoColumnKey("Postgres");
    world.metrics("tenant", 90, 10, 3);
    assertExact(90, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aTwoColumnKeyWithNullsInTwoColumnsCountsNothing() {
    final var world = World.twoColumnKey("Postgres");
    world.metrics("id", 90, 10, 90);
    world.metrics("tenant", 90, 10, 3);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @ParameterizedTest
  @ValueSource(strings = {"Snowflake", "BigQuery", "Redshift", "Databricks"})
  void aDeclaredKeyOnAnEngineThatDoesNotCheckItCountsNothing(final String engine) {
    final var world = World.twoColumnKey(engine);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aDeclaredPrimaryKeyWithADuplicateInTheMetricsCountsDistinctValuesAndGivesNoLinks() {
    final var world = new World();
    world.columnConstraint("id", ColumnConstraint.PRIMARY_KEY);
    world.metrics("id", 100, 0, 90);
    assertExact(90, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aDeclaredKeyWithNoMetricsGivesLinksOnAnEnforcingEngineAndNoRecords() {
    final var world = new World();
    world.columnConstraint("id", ColumnConstraint.PRIMARY_KEY);
    world.noMetrics("id");
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertExact(100, world.links());
  }

  @Test
  void aDeclaredKeyWithNoMetricsGivesNoLinksOnAnEngineThatDoesNotCheckIt() {
    final var world = new World().engine("Snowflake");
    world.columnConstraint("id", ColumnConstraint.PRIMARY_KEY);
    world.noMetrics("id");
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aTwoColumnKeyWithNoDeclaredConstraintCountsNothing() {
    final var world = World.twoColumnKey("Postgres");
    world.tableConstraints.clear();
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aUniqueConstraintOnOneOfTheTwoKeyColumnsMakesTheKeyUnique() {
    final var world = World.twoColumnKey("Postgres");
    world.tableConstraints.clear();
    world.tableConstraint(TableConstraint.ConstraintType.UNIQUE, "id");
    assertExact(100, world.records(ORDER));
    assertExact(100, world.links());
  }

  @Test
  void aSampledProfileByPercentageCountsNothing() {
    final var world = new World();
    world
        .tableProfile
        .withProfileSample(50d)
        .withProfileSampleType(TableProfile.ProfileSampleType.PERCENTAGE);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aProfileSampledAtOneHundredPercentCountsTheWholeTable() {
    final var world = new World();
    world
        .tableProfile
        .withProfileSample(100d)
        .withProfileSampleType(TableProfile.ProfileSampleType.PERCENTAGE);
    assertExact(100, world.records(ORDER));
    assertExact(100, world.links());
  }

  @Test
  void aFilledRowCapCountsNothing() {
    final var world = new World();
    world
        .tableProfile
        .withProfileSample(100d)
        .withProfileSampleType(TableProfile.ProfileSampleType.ROWS);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aRowCapThatTheColumnRowsStayBelowCountsTheWholeTable() {
    final var world = new World();
    world
        .tableProfile
        .withProfileSample(1000d)
        .withProfileSampleType(TableProfile.ProfileSampleType.ROWS);
    assertExact(100, world.records(ORDER));
    assertExact(100, world.links());
  }

  @Test
  void aTableWithAPartitionCountsNothing() {
    final var world = new World();
    world.table.withTablePartition(
        new TablePartition()
            .withColumns(List.of(new PartitionColumnDetails().withColumnName("day"))));
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aProfilerConfigWithPartitioningOnCountsNothing() {
    final var world = new World();
    world.table.withTableProfilerConfig(
        new TableProfilerConfig()
            .withPartitioning(new PartitionProfilerConfig().withEnablePartitioning(true)));
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aProfilerConfigWithPartitioningOffCountsTheWholeTable() {
    final var world = new World();
    world.table.withTableProfilerConfig(
        new TableProfilerConfig()
            .withPartitioning(new PartitionProfilerConfig().withEnablePartitioning(false)));
    assertExact(100, world.records(ORDER));
    assertExact(100, world.links());
  }

  @Test
  void aProfilerConfigWithAProfileQueryCountsNothing() {
    final var world = new World();
    world.table.withTableProfilerConfig(
        new TableProfilerConfig().withProfileQuery("SELECT * FROM orders WHERE open"));
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aColumnProfileOlderThanTheTableProfileCountsNothing() {
    final var world = new World();
    world.columnProfiles.get(ORDERS_FQN + ".id").withTimestamp(PROFILED_AT - 1);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aColumnProfileWrittenShortlyAfterTheTableProfileStillCountsExact() {
    final var world = new World();
    world.columnProfiles.get(ORDERS_FQN + ".id").withTimestamp(PROFILED_AT + 3_000L);
    world
        .columnProfiles
        .get(ORDERS_FQN + ".customer_id")
        .withTimestamp(PROFILED_AT + OntologyCountRules.MAX_PROFILE_RUN_GAP_MS);
    assertExact(100, world.records(ORDER));
    assertExact(100, world.links());
  }

  @Test
  void aColumnProfileBeyondTheSameRunWindowCountsNothing() {
    final var world = new World();
    world
        .columnProfiles
        .get(ORDERS_FQN + ".id")
        .withTimestamp(PROFILED_AT + OntologyCountRules.MAX_PROFILE_RUN_GAP_MS + 1);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aColumnProfileWithoutATimestampCountsNothing() {
    final var world = new World();
    world.columnProfiles.get(ORDERS_FQN + ".id").withTimestamp(null);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aRowFilterOnTheClassCountsNothing() {
    final var world = new World();
    world.subjectFilter = filter();
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aRowFilterOnTheTargetOnlyKeepsTheRecordsOfTheSubjectAndDropsTheLinks() {
    final var world = new World();
    world.objectFilter = filter();
    assertExact(100, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.records(CUSTOMER));
    assertState(State.NOT_DERIVABLE, world.links());
    final var unfiltered = new World();
    assertExact(50, unfiltered.records(CUSTOMER));
  }

  @Test
  void aClassWithOnlyAContributingTableHasNoIdentityTable() {
    final var world = new World();
    world.subjectRole = OntologyBindingRole.CONTRIBUTING;
    assertState(State.NO_IDENTITY_TABLE, world.records(ORDER));
    assertState(State.NO_IDENTITY_TABLE, world.links());
  }

  @Test
  void aClassThatBindsNoTableHasNoRecordsAndNoLinks() {
    final var world = new World();
    world.subjectRows = List.of();
    assertNull(world.records(ORDER));
    assertNull(world.links());
  }

  @Test
  void anIdentityTableTheCallerMayNotViewIsHidden() {
    final var world = new World();
    world.tables.remove(ORDERS_TABLE);
    assertState(State.IDENTITY_TABLE_HIDDEN, world.records(ORDER));
    assertState(State.IDENTITY_TABLE_HIDDEN, world.links());
  }

  @Test
  void anIdentityTableThatWasDeletedIsHiddenInTheSameWay() {
    final var world = new World();
    world.tables.remove(ORDERS_TABLE);
    world.profileViewable.remove(ORDERS_TABLE);
    world.tableProfiles.remove(ORDERS_TABLE);
    assertState(State.IDENTITY_TABLE_HIDDEN, world.records(ORDER));
  }

  @Test
  void aTargetIdentityTableTheCallerMayNotViewHidesTheLinks() {
    final var world = new World();
    world.tables.remove(CUSTOMERS_TABLE);
    assertExact(100, world.records(ORDER));
    assertState(State.IDENTITY_TABLE_HIDDEN, world.links());
  }

  @Test
  void aTableWhoseDataProfileTheCallerMayNotViewHasNoProfile() {
    final var world = new World();
    world.profileViewable.remove(ORDERS_TABLE);
    assertState(State.NO_PROFILE, world.records(ORDER));
    assertState(State.NO_PROFILE, world.links());
  }

  @Test
  void aTableWithNoStoredProfileHasNoProfile() {
    final var world = new World();
    world.tableProfiles.remove(ORDERS_TABLE);
    assertState(State.NO_PROFILE, world.records(ORDER));
    assertState(State.NO_PROFILE, world.links());
  }

  @Test
  void aJoinThatIsOnlyInferredIsNotConfirmed() {
    final var world = new World();
    world.joinStatus = OntologyJoinStatus.INFERRED;
    assertExact(100, world.records(ORDER));
    assertState(State.JOIN_NOT_CONFIRMED, world.links());
  }

  @Test
  void aRelationWithNoJoinOntoTheTargetHasNoJoin() {
    final var world = new World();
    world.joinChildren = List.of();
    assertState(State.NO_JOIN, world.links());
  }

  @Test
  void aTargetWithNoIdentityTableHasNoJoinOntoIt() {
    final var world = new World();
    world.objectRole = OntologyBindingRole.CONTRIBUTING;
    assertState(State.NO_JOIN, world.links());
  }

  @Test
  void aJoinHeldByAContributingTableGivesNoLinks() {
    final var world = new World();
    world.joinOnContributingTable = true;
    assertExact(100, world.records(ORDER));
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aJoinWhoseParentColumnsAreInAnotherOrderThanTheTargetKeyGivesNoLinks() {
    final var world = new World();
    world.objectKey = List.of(List.of("id"), List.of("tenant"));
    world.joinChildren = List.of("customer_id", "region");
    world.joinParents = List.of("tenant", "id");
    world.metrics("region", 100, 0, 5);
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aJoinOnTwoColumnsInTheOrderOfTheTargetKeyCounts() {
    final var world = new World();
    world.objectKey = List.of(List.of("id"), List.of("tenant"));
    world.joinChildren = List.of("customer_id", "region");
    world.joinParents = List.of("id", "tenant");
    world.metrics("region", 100, 0, 5);
    assertExact(100, world.links());
  }

  @Test
  void aJoinWithOneNullableChildColumnCountsTheValuesOfThatColumn() {
    final var world = new World();
    world.objectKey = List.of(List.of("id"), List.of("tenant"));
    world.joinChildren = List.of("customer_id", "region");
    world.joinParents = List.of("id", "tenant");
    world.metrics("region", 90, 10, 5);
    assertExact(90, world.links());
  }

  @Test
  void aJoinWithTwoNullableChildColumnsGivesNoLinks() {
    final var world = new World();
    world.objectKey = List.of(List.of("id"), List.of("tenant"));
    world.joinChildren = List.of("customer_id", "region");
    world.joinParents = List.of("id", "tenant");
    world.metrics("customer_id", 95, 5, 40);
    world.metrics("region", 90, 10, 5);
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aJoinColumnWithoutMetricsGivesNoLinks() {
    final var world = new World();
    world.noMetrics("customer_id");
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void anEdgeWhoseTargetIsNotInThePageGivesNoLinks() {
    final var world = new World();
    assertState(State.NOT_DERIVABLE, world.linksAmong(Map.of(ORDER, world.classes().get(ORDER))));
  }

  @Test
  void anEdgeWhoseSubjectIsNotInThePageHasNoLinks() {
    final var world = new World();
    assertNull(world.linksAmong(Map.of(CUSTOMER, world.classes().get(CUSTOMER))));
  }

  @Test
  void aRelationThatNoViewablePropertyNamesGivesNoLinks() {
    final var world = new World();
    assertState(
        State.NOT_DERIVABLE,
        OntologyCountRules.links(
            new Relation(ORDER, CUSTOMER, null), world.classes(), world.facts()));
  }

  @Test
  void aClassThatBindsMoreContributingTablesThanAStatementAcceptsGivesNoJoinState() {
    final var world = new World();
    world.joinChildren = List.of();
    world.truncated = true;
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 4, 10, 16, 31})
  void aClassWithOtherTablesAndAnInferredJoinOnItsIdentityTableIsNotConfirmed(final int others) {
    final var world = new World();
    world.joinStatus = OntologyJoinStatus.INFERRED;
    world.otherTables = others;
    assertState(State.JOIN_NOT_CONFIRMED, world.links());
    assertExact(100, world.records(ORDER));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 4, 10, 16, 31})
  void aClassWithOtherTablesAndNoJoinHasNoJoin(final int others) {
    final var world = new World();
    world.joinChildren = List.of();
    world.otherTables = others;
    assertState(State.NO_JOIN, world.links());
  }

  @ParameterizedTest
  @ValueSource(ints = {4, 10, 16, 31})
  void aClassWithOtherTablesAndAConfirmedJoinOnAContributingTableGivesNoLinks(final int others) {
    final var world = new World();
    world.joinOnContributingTable = true;
    world.otherTables = others;
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aJoinOnADeletedContributingTableHoldsNoJoin() {
    final var world = new World();
    world.joinOnContributingTable = true;
    world.deleted.add(LINKS_TABLE);
    assertState(State.NO_JOIN, world.links());
  }

  @Test
  void aConfirmedJoinOnADeletedContributingTableLeavesTheInferredJoinOfTheIdentityTable() {
    final var world = new World();
    world.joinOnContributingTable = true;
    world.identityJoinStatus = OntologyJoinStatus.INFERRED;
    assertState(State.NOT_DERIVABLE, world.links());
    world.deleted.add(LINKS_TABLE);
    assertState(State.JOIN_NOT_CONFIRMED, world.links());
  }

  @Test
  void aCutClassWithNoConfirmedJoinNeedsAFullRead() {
    final var world = new World();
    world.joinChildren = List.of();
    world.truncated = true;
    assertEquals(
        true, OntologyCountRules.needsAFullRead(world.relation(), world.classes(), world.facts()));
  }

  @Test
  void aCutClassWhoseRowsHoldAConfirmedJoinNeedsNoFullRead() {
    final var world = new World();
    world.truncated = true;
    assertEquals(
        false, OntologyCountRules.needsAFullRead(world.relation(), world.classes(), world.facts()));
  }

  @Test
  void aClassThatWasNotCutNeedsNoFullRead() {
    final var world = new World();
    world.joinChildren = List.of();
    assertEquals(
        false, OntologyCountRules.needsAFullRead(world.relation(), world.classes(), world.facts()));
  }

  @Test
  void aCutClassWhoseIdentityTableGivesNoCountNeedsNoFullRead() {
    final var world = new World();
    world.joinChildren = List.of();
    world.truncated = true;
    world.tableProfiles.remove(ORDERS_TABLE);
    assertEquals(
        false, OntologyCountRules.needsAFullRead(world.relation(), world.classes(), world.facts()));
  }

  static Stream<Arguments> transformedPairs() {
    final var sqlServer =
        List.of(
            ColumnDataType.TEXT,
            ColumnDataType.MEDIUMTEXT,
            ColumnDataType.NTEXT,
            ColumnDataType.IMAGE);
    final var oracle =
        List.of(
            ColumnDataType.BYTES,
            ColumnDataType.BYTEA,
            ColumnDataType.BINARY,
            ColumnDataType.VARBINARY,
            ColumnDataType.BLOB);
    return Stream.concat(
        Stream.of("Mssql", "AzureSQL", "Synapse", "MicrosoftFabric")
            .flatMap(engine -> sqlServer.stream().map(type -> Arguments.of(engine, type))),
        oracle.stream().map(type -> Arguments.of("Oracle", type)));
  }

  @ParameterizedTest
  @MethodSource("transformedPairs")
  void aOneColumnKeyOfATypeTheProfilerTransformsBeforeCountingGivesNoRecords(
      final String engine, final ColumnDataType type) {
    final var world = new World().engine(engine);
    world.columnType("id", type);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Mssql", "AzureSQL", "Synapse", "MicrosoftFabric", "Oracle"})
  void theSameKeyAsAVarcharOnTheSameEngineCountsItsDistinctValues(final String engine) {
    final var world = new World().engine(engine);
    world.columnType("id", ColumnDataType.VARCHAR);
    assertExact(100, world.records(ORDER));
  }

  @ParameterizedTest
  @CsvSource({
    "Postgres,TEXT",
    "Mysql,TEXT",
    "Mssql,BYTES",
    "Mssql,VARBINARY",
    "Mssql,BLOB",
    "Oracle,TEXT",
    "Oracle,IMAGE",
    "Oracle,LONGBLOB",
    "Snowflake,BYTES"
  })
  void aTypeTheProfilerDoesNotTransformOnThatEngineStillCountsItsDistinctValues(
      final String engine, final ColumnDataType type) {
    final var world = new World().engine(engine);
    world.columnType("id", type);
    assertExact(100, world.records(ORDER));
  }

  @Test
  void aTransformedKeyStillGivesLinksBecauseTheyReadOnlyValuesAndNulls() {
    final var world = new World().engine("Mssql");
    world.columnType("id", ColumnDataType.TEXT);
    assertExact(100, world.links());
    world.metrics("id", 100, 0, 99);
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void aTransformedColumnOfAKeyOfSeveralColumnsStillCountsItsValues() {
    final var world = World.twoColumnKey("Oracle");
    world.columnType("tenant", ColumnDataType.BLOB);
    assertExact(100, world.records(ORDER));
  }

  // Dataframe profilers (Datalake, BurstIQ) cast every chunk before counting, statistics
  // profilers (Trino, StarRocks) can estimate, and the SAS connector writes the catalog's
  // statistics as the profile, so a table of these service types gives no exact count.

  @ParameterizedTest
  @ValueSource(strings = {"Datalake", "BurstIQ", "Trino", "StarRocks", "SAS"})
  void aOneColumnKeyOnAServiceTypeThatGivesNoExactCountHasNoRecords(final String engine) {
    final var world = new World().engine(engine);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Datalake", "BurstIQ", "Trino", "StarRocks", "SAS"})
  void aRelationWhoseChildColumnIsOnAServiceTypeThatGivesNoExactCountHasNoLinks(
      final String engine) {
    final var world = new World().engine(engine);
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @ParameterizedTest
  @ValueSource(strings = {"Datalake", "BurstIQ", "Trino", "StarRocks", "SAS"})
  void aDeclaredKeyOfSeveralNotNullColumnsOnAServiceTypeThatGivesNoExactCountHasNoRecords(
      final String engine) {
    final var world = World.twoColumnKey(engine);
    world.columnConstraint("id", ColumnConstraint.NOT_NULL);
    world.columnConstraint("tenant", ColumnConstraint.NOT_NULL);
    assertState(State.NOT_DERIVABLE, world.records(ORDER));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Datalake", "BurstIQ", "Trino", "StarRocks", "SAS"})
  void aDeclaredPrimaryKeyOnAServiceTypeThatGivesNoExactCountHasNoLinks(final String engine) {
    final var world = new World().engine(engine);
    world.tableConstraint(TableConstraint.ConstraintType.PRIMARY_KEY, "id");
    world.columnConstraint("id", ColumnConstraint.NOT_NULL);
    assertState(State.NOT_DERIVABLE, world.links());
  }

  // The SAS connector stores the table's row count as valuesCount, so a column of 9 rows with 2
  // missing has valuesCount 9, nullCount 2 and distinctCount 4, and the nulls are counted.

  @Test
  void aSasProfileThatCountsTheNullRowsGivesNoLinks() {
    final var world = new World().engine("SAS");
    world.metrics("customer_id", 9, 2, 4);
    assertState(State.NOT_DERIVABLE, world.links());
  }

  @Test
  void theSameProfileOnPostgresGivesTheValuesCountAsLinks() {
    final var world = new World().engine("Postgres");
    world.metrics("customer_id", 9, 2, 4);
    assertExact(9, world.links());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"Postgres", "Mysql", "Snowflake", "BigQuery", "Redshift", "Databricks", "Hive"})
  void aServiceTypeThatCountsOverTheRowsGivesRecordsAndLinks(final String engine) {
    final var world = new World().engine(engine).targetEngine(engine);
    assertExact(100, world.records(ORDER));
    assertExact(100, world.links());
  }

  private static OntologyRowFilter filter() {
    return new OntologyRowFilter()
        .withColumn(List.of("status"))
        .withOperator(OntologyRowFilterOperator.EQUALS)
        .withValue("open");
  }

  private static void assertExact(final long value, final NativeOntologyCount count) {
    assertEquals(State.EXACT, count.getState());
    assertEquals(value, count.getValue());
  }

  private static void assertState(final State state, final NativeOntologyCount count) {
    assertEquals(state, count.getState());
    assertNull(count.getValue());
    assertNull(count.getProfiledAt());
  }

  /**
   * An orders table with the key {@code id} and a join from {@code customer_id} onto a customers
   * table, on Postgres, whose profile covered the whole table: every column holds 100 values, none
   * is null, and {@code id} is distinct.
   */
  private static final class World {
    final Table table;
    final Table customers;
    final TableProfile tableProfile;
    final Map<UUID, Table> tables = new HashMap<>();
    final Set<UUID> profileViewable = new HashSet<>(Set.of(ORDERS_TABLE, CUSTOMERS_TABLE));
    final Map<UUID, TableProfile> tableProfiles = new HashMap<>();
    final Map<String, ColumnProfile> columnProfiles = new HashMap<>();
    final List<TableConstraint> tableConstraints = new ArrayList<>();
    List<List<String>> subjectKey = List.of(List.of("id"));
    List<List<String>> objectKey = List.of(List.of("id"));
    List<String> joinChildren = List.of("customer_id");
    List<String> joinParents = List.of("id");
    OntologyJoinStatus joinStatus = OntologyJoinStatus.CONFIRMED;
    OntologyBindingRole subjectRole = OntologyBindingRole.IDENTITY;
    OntologyBindingRole objectRole = OntologyBindingRole.IDENTITY;
    OntologyRowFilter subjectFilter;
    OntologyRowFilter objectFilter;
    boolean joinOnContributingTable;
    boolean truncated;
    int otherTables;
    OntologyJoinStatus identityJoinStatus;
    final Set<UUID> deleted = new HashSet<>();
    List<BindingRow> subjectRows;

    World() {
      table =
          new Table()
              .withId(ORDERS_TABLE)
              .withFullyQualifiedName(ORDERS_FQN)
              .withServiceType(DatabaseServiceType.Postgres)
              .withColumns(
                  List.of(
                      column(ORDERS_FQN, "id"),
                      column(ORDERS_FQN, "tenant"),
                      column(ORDERS_FQN, "customer_id"),
                      column(ORDERS_FQN, "region")));
      customers =
          new Table()
              .withId(CUSTOMERS_TABLE)
              .withFullyQualifiedName(CUSTOMERS_FQN)
              .withServiceType(DatabaseServiceType.Postgres)
              .withColumns(List.of(column(CUSTOMERS_FQN, "id"), column(CUSTOMERS_FQN, "tenant")));
      tableProfile = new TableProfile().withTimestamp(PROFILED_AT);
      tables.put(ORDERS_TABLE, table);
      tables.put(CUSTOMERS_TABLE, customers);
      tableProfiles.put(ORDERS_TABLE, tableProfile);
      tableProfiles.put(CUSTOMERS_TABLE, new TableProfile().withTimestamp(PROFILED_AT));
      columnProfiles.put(
          CUSTOMERS_FQN + ".id",
          new ColumnProfile()
              .withName("id")
              .withTimestamp(PROFILED_AT)
              .withValuesCount(50d)
              .withNullCount(0d)
              .withDistinctCount(50d));
      for (final String name : List.of("id", "tenant", "customer_id", "region")) {
        metrics(name, 100, 0, name.equals("id") ? 100 : 40);
      }
    }

    static World twoColumnKey(final String engine) {
      final World world = new World().engine(engine);
      world.subjectKey = List.of(List.of("id"), List.of("tenant"));
      world.tableConstraint(TableConstraint.ConstraintType.PRIMARY_KEY, "id", "tenant");
      world.metrics("id", 100, 0, 100);
      world.metrics("tenant", 100, 0, 3);
      return world;
    }

    World engine(final String engine) {
      table.withServiceType(DatabaseServiceType.fromValue(engine));
      return this;
    }

    World targetEngine(final String engine) {
      customers.withServiceType(DatabaseServiceType.fromValue(engine));
      return this;
    }

    void metrics(
        final String column, final double values, final double nulls, final double distinct) {
      columnProfiles.put(
          ORDERS_FQN + "." + column,
          new ColumnProfile()
              .withName(column)
              .withTimestamp(PROFILED_AT)
              .withValuesCount(values)
              .withNullCount(nulls)
              .withDistinctCount(distinct));
    }

    void noMetrics(final String column) {
      columnProfiles.remove(ORDERS_FQN + "." + column);
    }

    void tableConstraint(final TableConstraint.ConstraintType type, final String... columns) {
      tableConstraints.add(
          new TableConstraint().withConstraintType(type).withColumns(List.of(columns)));
    }

    void columnConstraint(final String name, final ColumnConstraint constraint) {
      table.getColumns().stream()
          .filter(column -> column.getName().equals(name))
          .forEach(column -> column.setConstraint(constraint));
    }

    NativeOntologyCount records(final UUID type) {
      return OntologyCountRules.records(classes().get(type), facts());
    }

    NativeOntologyCount links() {
      return linksAmong(classes());
    }

    Relation relation() {
      return new Relation(ORDER, CUSTOMER, PLACED_BY);
    }

    void columnType(final String name, final ColumnDataType type) {
      table.getColumns().stream()
          .filter(column -> column.getName().equals(name))
          .forEach(column -> column.setDataType(type));
    }

    NativeOntologyCount linksAmong(final Map<UUID, ClassRows> classes) {
      return OntologyCountRules.links(new Relation(ORDER, CUSTOMER, PLACED_BY), classes, facts());
    }

    Facts facts() {
      table.withTableConstraints(tableConstraints);
      return new Facts(tables, profileViewable, tableProfiles, columnProfiles, deleted);
    }

    Map<UUID, ClassRows> classes() {
      final Map<UUID, ClassRows> classes = new LinkedHashMap<>();
      classes.put(
          ORDER, new ClassRows(ORDER, subjectRows == null ? orderRows() : subjectRows, truncated));
      classes.put(
          CUSTOMER,
          new ClassRows(
              CUSTOMER,
              List.of(
                  row(CUSTOMER, CUSTOMERS_TABLE, objectRole, objectKey, objectFilter, List.of())),
              false));
      return classes;
    }

    private List<BindingRow> orderRows() {
      final var rows = new ArrayList<BindingRow>();
      if (joinOnContributingTable) {
        final var identityJoin =
            identityJoinStatus == null
                ? List.<OntologyColumnBinding>of()
                : List.of(joinColumn(identityJoinStatus));
        rows.add(row(ORDER, ORDERS_TABLE, subjectRole, subjectKey, subjectFilter, identityJoin));
        rows.add(
            row(
                ORDER,
                LINKS_TABLE,
                OntologyBindingRole.CONTRIBUTING,
                subjectKey,
                null,
                List.of(joinColumn(joinStatus))));
      } else {
        rows.add(
            row(
                ORDER,
                ORDERS_TABLE,
                subjectRole,
                subjectKey,
                subjectFilter,
                joinChildren.isEmpty() ? List.of() : List.of(joinColumn(joinStatus))));
      }
      for (int index = 0; index < otherTables; index++) {
        rows.add(
            row(
                ORDER,
                new UUID(2, index + 1),
                OntologyBindingRole.CONTRIBUTING,
                subjectKey,
                null,
                List.of()));
      }
      return rows;
    }

    private OntologyColumnBinding joinColumn(final OntologyJoinStatus status) {
      return new OntologyColumnBinding()
          .withPropertyId(PLACED_BY)
          .withColumnPath(List.of(joinChildren.isEmpty() ? "customer_id" : joinChildren.getFirst()))
          .withJoin(
              new OntologyColumnJoin()
                  .withTargetAssetId(CUSTOMERS_TABLE)
                  .withStatus(status)
                  .withOn(
                      IntStream.range(0, joinChildren.size())
                          .mapToObj(
                              part ->
                                  new OntologyJoinColumnPair()
                                      .withChild(List.of(joinChildren.get(part)))
                                      .withParent(List.of(joinParents.get(part))))
                          .toList()));
    }

    private static Column column(final String table, final String name) {
      return new Column().withName(name).withFullyQualifiedName(table + "." + name);
    }

    private static BindingRow row(
        final UUID type,
        final UUID asset,
        final OntologyBindingRole role,
        final List<List<String>> key,
        final OntologyRowFilter filter,
        final List<OntologyColumnBinding> columns) {
      return new BindingRow(
          type, asset, OntologyBindingAssetType.TABLE, "hash", columns, role, key, filter);
    }
  }
}
