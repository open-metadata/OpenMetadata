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

package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.utils.ResultList;

class ResultListPagingTest {

  private static final ResultList<String> CURSOR_PAGE =
      new ResultList<>(List.of("b", "c", "d"), "b-cursor", "d-cursor", 110);

  @Test
  void rebuildingAPageFromItsPagingKeepsTheCursors() {
    ResultList<String> rebuilt = new ResultList<>(List.of("b", "d"), CURSOR_PAGE.getPaging());

    assertEquals(CURSOR_PAGE.getPaging(), rebuilt.getPaging());
  }

  @Test
  void filteringAndMappingKeepTheCursors() {
    Paging filtered = CURSOR_PAGE.filter(value -> !"c".equals(value)).getPaging();
    Paging mapped = CURSOR_PAGE.map(String::toUpperCase).getPaging();

    assertEquals(CURSOR_PAGE.getPaging(), filtered);
    assertEquals(CURSOR_PAGE.getPaging(), mapped);
  }

  @Test
  void anOffsetPageStaysAnOffsetPage() {
    Paging offsetPaging = new Paging().withOffset(20).withLimit(10).withTotal(45);

    Paging rebuilt = new ResultList<>(List.of("x"), offsetPaging).getPaging();

    assertEquals(offsetPaging, rebuilt);
  }
}
