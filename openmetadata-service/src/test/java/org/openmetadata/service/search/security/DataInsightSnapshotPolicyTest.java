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
package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy.Partition;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy.Rewrite;
import org.openmetadata.service.search.security.SearchPolicyPushdown.Target;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.Approx;
import org.openmetadata.service.security.listaccess.RowPredicate.AuditReportVisibleTo;
import org.openmetadata.service.security.listaccess.RowPredicate.CertifiedAny;
import org.openmetadata.service.security.listaccess.RowPredicate.InDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.InResources;
import org.openmetadata.service.security.listaccess.RowPredicate.IsAdminUser;
import org.openmetadata.service.security.listaccess.RowPredicate.NoDomain;
import org.openmetadata.service.security.listaccess.RowPredicate.NoOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.ReviewedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceNameAny;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceTypeAny;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAll;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAny;

class DataInsightSnapshotPolicyTest {
  private static final UUID CALLER = UUID.fromString("00000000-0000-0000-0000-000000000010");
  private static final RowPredicate OWNED = new OwnedBy(Set.of(CALLER));

  /** "Allow all, deny tables the caller does not own", as the search compiler shapes it. */
  private static final RowPredicate DENY_UNOWNED_TABLES =
      RowPredicate.not(
          RowPredicate.and(new InResources(Set.of(Entity.TABLE)), RowPredicate.not(OWNED)));

  @Test
  void anUnrestrictedPolicyAddsNoFilterAndANoRowsPolicyKeepsNothing() {
    assertEquals(Rewrite.UNRESTRICTED, DataInsightSnapshotPolicy.rewrite(RowPredicate.TRUE));

    Rewrite none = DataInsightSnapshotPolicy.rewrite(RowPredicate.FALSE);
    assertFalse(none.unrestricted());
    assertTrue(none.partitions().isEmpty());
    assertTrue(none.exact());
  }

  @Test
  void aResourceRuleBecomesAConstantPerTypeAndOtherTypesShareOnePartition() {
    Rewrite rewrite = DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES);

    assertTrue(rewrite.exact(), "owners are held for every type the rule reaches");
    Partition tables = partitionOf(rewrite, Entity.TABLE);
    assertEquals(Set.of(Entity.TABLE), tables.entityTypes());
    assertEquals(
        RowPredicate.and(new InResources(Set.of(Entity.TABLE)), OWNED),
        tables.rows(),
        "a table is kept only when the caller owns it");

    Partition others = partitionOf(rewrite, Entity.DATABASE_SCHEMA);
    Set<String> expected = new HashSet<>(DataInsightSnapshotFields.snapshotTypes());
    expected.remove(Entity.TABLE);
    assertEquals(expected, others.entityTypes());
    assertEquals(new InResources(expected), others.rows(), "every other type is kept whole");
  }

  @Test
  void theDataQualityDocumentsKeepTheLiveRendering() {
    Rewrite rewrite = DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES);

    Partition liveAliases = partitionOf(rewrite, Entity.TEST_CASE_RESULT);
    assertEquals(Target.ENTITY_INDEX, liveAliases.target());
    assertEquals(DataInsightSnapshotFields.LIVE_ALIAS_TYPES, liveAliases.entityTypes());
    assertEquals(
        RowPredicate.and(
            new InResources(DataInsightSnapshotFields.LIVE_ALIAS_TYPES), DENY_UNOWNED_TABLES),
        liveAliases.rows());
    rewrite.partitions().stream()
        .filter(partition -> partition != liveAliases)
        .forEach(partition -> assertEquals(Target.DI_SNAPSHOT, partition.target()));
  }

  @Test
  void aLeafTheCopyCannotJudgeIsUnknownOnlyWhereTheRuleReachesIt() {
    Rewrite onTablesOnly = DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES);
    assertTrue(onTablesOnly.exact(), "the owner leaf never reaches test cases");

    RowPredicate ownerOnEverything = OWNED;
    assertInstanceOf(
        Approx.class, DataInsightSnapshotPolicy.evaluateFor(ownerOnEverything, Entity.TEST_CASE));
    assertEquals(OWNED, DataInsightSnapshotPolicy.evaluateFor(ownerOnEverything, Entity.TABLE));
  }

  /** Default 6: test case rows a policy cannot judge are left out, and every other row counts. */
  @Test
  void testCaseRowsAPolicyCannotJudgeAreLeftOutAndTheRestStaysExact() {
    Rewrite onAll = DataInsightSnapshotPolicy.rewrite(OWNED);
    Rewrite onTablesOnly = DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES);

    assertTrue(onAll.exact(), "a test case is judged by the entity it tests, so it is left out");
    assertTrue(
        onAll.partitions().stream().noneMatch(p -> p.entityTypes().contains(Entity.TEST_CASE)),
        "no partition keeps a test case row");
    assertTrue(
        onAll.partitions().stream().anyMatch(p -> p.entityTypes().contains(Entity.TABLE)),
        "tables are still judged");
    assertTrue(
        onTablesOnly.partitions().stream()
            .anyMatch(p -> p.entityTypes().contains(Entity.TEST_CASE)),
        "a policy that judges test cases keeps their rows");
  }

  @Test
  void anUnknownLeafExcludesTheRowInAnAllowAndInADeny() {
    RowPredicate tagged = new TaggedAny(Set.of("PII.Sensitive"));
    RowPredicate allow = DataInsightSnapshotPolicy.evaluateFor(tagged, Entity.TABLE);
    RowPredicate deny =
        DataInsightSnapshotPolicy.evaluateFor(RowPredicate.not(tagged), Entity.TABLE);

    Approx unknown = assertInstanceOf(Approx.class, allow);
    assertEquals(RowPredicate.FALSE, unknown.lower(), "an allow keeps no row it cannot judge");
    assertEquals(RowPredicate.TRUE, unknown.upper());
    assertEquals(RowPredicate.not(allow), deny, "a deny negates the same unknown");
    assertFalse(RowPredicate.exact(deny));
    assertEquals(
        tagged,
        DataInsightSnapshotPolicy.evaluateFor(tagged, Entity.DATABASE_SCHEMA),
        "a type without inline children holds every tag its rule reads");
  }

  @Test
  void aLeafOnAnAttributeTheTypeLacksDecidesEveryRowTheSame() {
    RowPredicate reviewed = new ReviewedBy(Set.of(CALLER));
    assertEquals(RowPredicate.FALSE, DataInsightSnapshotPolicy.evaluateFor(reviewed, Entity.TABLE));
    assertEquals(reviewed, DataInsightSnapshotPolicy.evaluateFor(reviewed, Entity.GLOSSARY_TERM));
    assertInstanceOf(
        Approx.class, DataInsightSnapshotPolicy.evaluateFor(reviewed, Entity.DATA_PRODUCT));

    assertEquals(
        RowPredicate.FALSE,
        DataInsightSnapshotPolicy.evaluateFor(
            new CertifiedAny(Set.of("Certification.Gold")), Entity.GLOSSARY_TERM));
    assertEquals(
        RowPredicate.FALSE,
        DataInsightSnapshotPolicy.evaluateFor(new TaggedAny(Set.of("PII.Sensitive")), Entity.TAG));
    assertEquals(
        RowPredicate.TRUE,
        DataInsightSnapshotPolicy.evaluateFor(new TaggedAll(Set.of()), Entity.TAG),
        "all of no tags holds on a type without tags");
  }

  @Test
  void aDenyOnAnAttributeTheTypeLacksNeverFiresOnIt() {
    RowPredicate onService = new ServiceNameAny(Set.of("mysql"));
    assertEquals(
        RowPredicate.TRUE,
        DataInsightSnapshotPolicy.evaluateFor(RowPredicate.not(onService), Entity.GLOSSARY_TERM));
    assertEquals(new NoOwner(), DataInsightSnapshotPolicy.evaluateFor(new NoOwner(), Entity.TAG));
    assertEquals(
        new NoDomain(), DataInsightSnapshotPolicy.evaluateFor(new NoDomain(), Entity.METRIC));
  }

  @Test
  void aServiceTypeRuleIsJudgedThroughServiceOrServiceType() {
    RowPredicate serviceType = new ServiceTypeAny(Set.of("OpenAI"));
    assertEquals(serviceType, DataInsightSnapshotPolicy.evaluateFor(serviceType, Entity.LLM_MODEL));
    assertEquals(
        RowPredicate.FALSE,
        DataInsightSnapshotPolicy.evaluateFor(serviceType, Entity.AI_APPLICATION));
    assertInstanceOf(
        Approx.class, DataInsightSnapshotPolicy.evaluateFor(serviceType, Entity.MCP_SERVER));
  }

  @Test
  void leavesAboutUsersReportsAndMemoriesDropOutOfTheCopy() {
    assertEquals(
        RowPredicate.FALSE, DataInsightSnapshotPolicy.evaluateFor(new IsAdminUser(), Entity.TABLE));
    assertEquals(
        RowPredicate.TRUE,
        DataInsightSnapshotPolicy.evaluateFor(
            new AuditReportVisibleTo(CALLER, false), Entity.TABLE));
  }

  @Test
  void aResourceNameMatchesItsTypeWhateverItsCase() {
    RowPredicate onSchemas = new InResources(Set.of("DatabaseSchema"));
    assertEquals(
        RowPredicate.TRUE,
        DataInsightSnapshotPolicy.evaluateFor(onSchemas, Entity.DATABASE_SCHEMA));
    assertEquals(
        RowPredicate.FALSE, DataInsightSnapshotPolicy.evaluateFor(onSchemas, Entity.DATABASE));
  }

  @Test
  void aDomainRuleKeepsItsLeafWhereTheCopyHoldsDomains() {
    RowPredicate inDomain = new InDomains(Set.of("Finance"));
    for (String type : List.of(Entity.TABLE, Entity.GLOSSARY_TERM, Entity.MCP_SERVER)) {
      assertEquals(inDomain, DataInsightSnapshotPolicy.evaluateFor(inDomain, type), type);
    }
  }

  private static Partition partitionOf(Rewrite rewrite, String entityType) {
    return rewrite.partitions().stream()
        .filter(partition -> partition.entityTypes().contains(entityType))
        .findFirst()
        .orElseThrow(() -> new AssertionError("No partition holds " + entityType));
  }
}
