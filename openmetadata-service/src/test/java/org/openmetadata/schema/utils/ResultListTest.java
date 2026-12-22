package org.openmetadata.schema.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.Paging;

class ResultListTest {

  private static final String FIRST_ROW = "alpha";
  private static final String HIDDEN_ROW = "bravo";
  private static final String LAST_ROW = "juliet";
  private static final int TOTAL = 110;

  @Test
  void rebuildingAPageFromItsPagingKeepsTheCursors() {
    final ResultList<String> page =
        new ResultList<>(List.of(FIRST_ROW, HIDDEN_ROW, LAST_ROW), FIRST_ROW, LAST_ROW, TOTAL);

    final Paging rebuilt =
        new ResultList<>(List.of(FIRST_ROW, LAST_ROW), page.getPaging()).getPaging();

    assertEquals("YWxwaGE=", rebuilt.getBefore());
    assertEquals("anVsaWV0", rebuilt.getAfter());
    assertEquals(TOTAL, rebuilt.getTotal());
  }
}
