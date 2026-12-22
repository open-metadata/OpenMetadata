package org.openmetadata.schema.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.Paging;

class ResultListTest {

  private static final String BEFORE = "alpha";
  private static final String AFTER = "juliet";
  private static final int TOTAL = 110;

  private static ResultList<String> cursorPage() {
    return new ResultList<>(List.of("alpha", "bravo", "juliet"), BEFORE, AFTER, TOTAL);
  }

  private static void assertSamePaging(Paging expected, Paging actual) {
    assertEquals(expected.getBefore(), actual.getBefore());
    assertEquals(expected.getAfter(), actual.getAfter());
    assertEquals(expected.getTotal(), actual.getTotal());
    assertEquals(expected.getOffset(), actual.getOffset());
    assertEquals(expected.getLimit(), actual.getLimit());
  }

  @Test
  void rebuildingAPageWithItsPagingKeepsTheCursors() {
    ResultList<String> page = cursorPage();

    ResultList<String> rebuilt = new ResultList<>(List.of("alpha", "juliet"), page.getPaging());

    assertEquals(List.of("alpha", "juliet"), rebuilt.getData());
    assertSamePaging(page.getPaging(), rebuilt.getPaging());
  }

  @Test
  void filteringRowsOutOfACursorPageKeepsTheCursorToTheNextPage() {
    ResultList<String> page = cursorPage();

    ResultList<String> filtered = page.filter(name -> !name.equals("bravo"));

    assertEquals(List.of("alpha", "juliet"), filtered.getData());
    assertSamePaging(page.getPaging(), filtered.getPaging());
  }

  @Test
  void mappingACursorPageKeepsTheCursors() {
    ResultList<String> page = cursorPage();

    ResultList<Integer> mapped = page.map(String::length);

    assertEquals(List.of(5, 5, 6), mapped.getData());
    assertSamePaging(page.getPaging(), mapped.getPaging());
  }

  @Test
  void rebuildingAnOffsetPageKeepsItsOffsetAndLimitWithoutInventingCursors() {
    ResultList<String> page = new ResultList<>(List.of("alpha", "bravo"), 20, 2, TOTAL);

    ResultList<String> rebuilt = page.filter(name -> name.startsWith("a"));

    assertNull(rebuilt.getPaging().getBefore());
    assertNull(rebuilt.getPaging().getAfter());
    assertSamePaging(page.getPaging(), rebuilt.getPaging());
  }

  @Test
  void rebuildingDoesNotShareThePagingObject() {
    ResultList<String> page = cursorPage();

    ResultList<String> rebuilt = new ResultList<>(page.getData(), page.getPaging());
    rebuilt.getPaging().setAfter(null);

    assertEquals(cursorPage().getPaging().getAfter(), page.getPaging().getAfter());
  }
}
