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
package org.openmetadata.service.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTDecimalNumber;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;

/** Which list a paragraph of a Word document is in: its own setting, or else that of its style. */
record WordNumbering(XWPFDocument document) {
  /** Word has nine list levels. A file can name any number, and each one becomes an element. */
  private static final int DEEPEST_LEVEL = 8;

  /** Styles build on each other, and a damaged file can name them in a circle. */
  private static final int MAX_STYLES = 20;

  record Item(int level, boolean isOrdered) {}

  /** The number zero takes a paragraph out of the list its style puts it in. */
  Optional<Item> itemOf(XWPFParagraph paragraph) {
    List<CTNumPr> settings = settingsOf(paragraph);
    BigInteger level = first(settings, CTNumPr::getIlvl).orElse(BigInteger.ZERO);
    int depth = Math.clamp(level.longValue(), 0, DEEPEST_LEVEL);
    return first(settings, CTNumPr::getNumId)
        .filter(list -> list.signum() != 0)
        .map(list -> new Item(depth, !isBulleted(list, depth)));
  }

  private static Optional<BigInteger> first(
      List<CTNumPr> settings, Function<CTNumPr, CTDecimalNumber> field) {
    return settings.stream()
        .map(field)
        .filter(Objects::nonNull)
        .map(CTDecimalNumber::getVal)
        .findFirst();
  }

  /** What leads comes first. */
  private List<CTNumPr> settingsOf(XWPFParagraph paragraph) {
    List<CTNumPr> settings = new ArrayList<>();
    if (paragraph.getCTP().getPPr() != null) {
      settings.add(paragraph.getCTP().getPPr().getNumPr());
    }
    XWPFStyle style = styleOf(paragraph.getStyleID());
    for (int count = 0; style != null && count < MAX_STYLES; count++) {
      if (style.getCTStyle().getPPr() != null) {
        settings.add(style.getCTStyle().getPPr().getNumPr());
      }
      style = styleOf(style.getBasisStyleID());
    }
    settings.removeIf(Objects::isNull);
    return settings;
  }

  private XWPFStyle styleOf(String id) {
    return document.getStyles() == null || id == null ? null : document.getStyles().getStyle(id);
  }

  /** A damaged file can name a list it doesn't define. */
  private boolean isBulleted(BigInteger list, int depth) {
    XWPFNumbering numbering = document.getNumbering();
    return Optional.ofNullable(numbering)
        .map(lists -> lists.getNum(list))
        .map(number -> number.getCTNum().getAbstractNumId())
        .map(definition -> numbering.getAbstractNum(definition.getVal()))
        .map(definition -> definition.getCTAbstractNum().getLvlList())
        .orElse(List.of())
        .stream()
        .filter(level -> level.getIlvl().intValue() == depth && level.isSetNumFmt())
        .anyMatch(level -> level.getNumFmt().getVal() == STNumberFormat.BULLET);
  }
}
