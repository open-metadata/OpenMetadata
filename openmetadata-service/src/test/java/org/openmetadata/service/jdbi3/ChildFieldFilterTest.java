package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.service.jdbi3.ClassificationTagDAOs.TagUsageDAO;
import org.openmetadata.service.util.FullyQualifiedName;

class ChildFieldFilterTest {

  private static final String PII_SENSITIVE = "PII.Sensitive";
  private static final String TIER_ONE = "Tier.Tier1";
  private static final String REVENUE_TERM = "Business.Revenue";

  @Test
  void fromQueryParams_parsesTrimmedValuesAndDropsBlanks() {
    ChildFieldFilter filter =
        ChildFieldFilter.fromQueryParams(" PII.Sensitive , ,Tier.Tier1", "", true, "INT,VARCHAR");

    assertEquals(Set.of(PII_SENSITIVE, TIER_ONE), filter.tagFQNs());
    assertEquals(Set.of(), filter.glossaryTermFQNs());
    assertEquals(Boolean.TRUE, filter.hasDescription());
    assertEquals(Set.of("INT", "VARCHAR"), filter.dataTypes());
  }

  @Test
  void fromQueryParams_absentParamsMatchEveryField() {
    ChildFieldFilter filter = ChildFieldFilter.fromQueryParams(null, "  ", null, null);

    assertFalse(filter.hasTagFilter());
    assertTrue(filter.matches(new Column().withName("id"), Map.of()));
  }

  @Test
  void matches_dataTypes_coversColumnsAndTopicFields() {
    ChildFieldFilter filter = ChildFieldFilter.fromQueryParams(null, null, null, "INT,STRING");

    assertTrue(filter.matches(new Column().withDataType(ColumnDataType.INT), Map.of()));
    assertTrue(filter.matches(new Field().withDataType(FieldDataType.STRING), Map.of()));
    assertFalse(filter.matches(new Column().withDataType(ColumnDataType.VARCHAR), Map.of()));
    assertFalse(filter.matches(new Column().withName("untyped"), Map.of()));
  }

  @Test
  void matches_hasDescription_isThreeWayAndTreatsBlankAsMissing() {
    Column described = new Column().withDescription("Order id");
    Column blank = new Column().withDescription("   ");

    ChildFieldFilter missingOnly = ChildFieldFilter.fromQueryParams(null, null, false, null);
    ChildFieldFilter describedOnly = ChildFieldFilter.fromQueryParams(null, null, true, null);

    assertTrue(missingOnly.matches(blank, Map.of()));
    assertFalse(missingOnly.matches(described, Map.of()));
    assertTrue(describedOnly.matches(described, Map.of()));
    assertFalse(describedOnly.matches(blank, Map.of()));
  }

  @Test
  void matches_tagGroups_orWithinAGroupAndAcrossGroups() {
    Column taggedBoth = new Column().withFullyQualifiedName("svc.db.schema.orders.amount");
    Column taggedTierOnly = new Column().withFullyQualifiedName("svc.db.schema.orders.id");
    Map<String, List<TagLabel>> tagsByHash =
        Map.of(
            hashOf(taggedBoth), List.of(tag(PII_SENSITIVE), tag(REVENUE_TERM)),
            hashOf(taggedTierOnly), List.of(tag(TIER_ONE)));

    ChildFieldFilter anyClassification =
        ChildFieldFilter.fromQueryParams(PII_SENSITIVE + "," + TIER_ONE, null, null, null);
    ChildFieldFilter classificationAndTerm =
        ChildFieldFilter.fromQueryParams(TIER_ONE, REVENUE_TERM, null, null);

    assertTrue(anyClassification.matches(taggedBoth, tagsByHash));
    assertTrue(anyClassification.matches(taggedTierOnly, tagsByHash));
    assertFalse(classificationAndTerm.matches(taggedBoth, tagsByHash));
    assertFalse(classificationAndTerm.matches(taggedTierOnly, tagsByHash));
  }

  @Test
  void matches_tagFilter_excludesAnUntaggedField() {
    ChildFieldFilter filter = ChildFieldFilter.fromQueryParams(PII_SENSITIVE, null, null, null);

    assertFalse(filter.matches(new Column().withFullyQualifiedName("svc.db.schema.t.c"), Map.of()));
  }

  @Test
  void resolveChildTags_withoutATagFilter_skipsTheLookup() {
    TagUsageDAO tagUsageDAO = mock(TagUsageDAO.class);

    assertEquals(
        Map.of(), ChildFieldFilter.NONE.resolveChildTags(tagUsageDAO, "svc.db.schema.orders"));
    verifyNoInteractions(tagUsageDAO);
  }

  @Test
  void resolveChildTags_parentWithoutChildTags_returnsEmpty() {
    TagUsageDAO tagUsageDAO = mock(TagUsageDAO.class);
    when(tagUsageDAO.getTagsByPrefix(anyString(), anyString(), anyBoolean())).thenReturn(Map.of());
    ChildFieldFilter filter = ChildFieldFilter.fromQueryParams(PII_SENSITIVE, null, null, null);

    assertEquals(Map.of(), filter.resolveChildTags(tagUsageDAO, "svc.db.schema.orders"));
  }

  @Test
  void dataTypeOf_returnsTheWireValueOrNull() {
    assertEquals(
        "VARCHAR", ChildFieldFilter.dataTypeOf(new Column().withDataType(ColumnDataType.VARCHAR)));
    assertEquals(
        "RECORD", ChildFieldFilter.dataTypeOf(new Field().withDataType(FieldDataType.RECORD)));
    assertNull(ChildFieldFilter.dataTypeOf(new Task().withName("t1")));
  }

  private static String hashOf(Column column) {
    return FullyQualifiedName.buildHash(column.getFullyQualifiedName());
  }

  private static TagLabel tag(String tagFQN) {
    return new TagLabel().withTagFQN(tagFQN);
  }
}
