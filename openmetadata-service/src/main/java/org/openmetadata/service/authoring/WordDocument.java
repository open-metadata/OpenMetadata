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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.poi.UnsupportedFileFormatException;
import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.IRunElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHyperlink;
import org.apache.poi.xwpf.usermodel.XWPFHyperlinkRun;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFSDT;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.jsoup.nodes.Element;
import org.openmetadata.schema.api.data.ImportedArticle;

/** Reads a Word document as the text of an article: its words and their structure, not its look. */
public final class WordDocument {
  private static final int MAX_SIZE = 20 * 1024 * 1024;

  /** A packed file can grow a hundredfold, and all of it is held in memory while it is read. */
  private static final long MAX_UNPACKED_SIZE = 50L * 1024 * 1024;

  /** Bounds the number of entries so a zip of empty files cannot exhaust CPU or memory. */
  private static final int MAX_ZIP_ENTRIES = 10_000;

  private static final Set<String> SAFE_LINK_SCHEMES = Set.of("http", "https", "mailto");

  private static final int DEEPEST_HEADING = 3;

  private static final Pattern HEADING = Pattern.compile("heading (\\d)");
  private static final String TITLE = "title";
  private static final String NOT_WORD = "This file is not a Word document (.docx)";
  private static final String HEADER_CELL = "th";
  private static final String CELL = "td";

  private final XWPFDocument document;
  private final Element content = new Element("div");
  private final WordLists lists = new WordLists(content);
  private final WordNumbering numbering;
  private String title;
  private int omittedPictures;

  private WordDocument(XWPFDocument document) {
    this.document = document;
    this.numbering = new WordNumbering(document);
  }

  public static ImportedArticle read(InputStream file) throws IOException {
    byte[] bytes = file.readNBytes(MAX_SIZE + 1);
    if (bytes.length > MAX_SIZE) {
      throw new IllegalArgumentException("The document is larger than 20 MB");
    }
    requireReadableSize(bytes);
    try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
      return new WordDocument(document).toArticle();
    } catch (IOException | POIXMLException | UnsupportedFileFormatException unreadable) {
      throw new IllegalArgumentException(NOT_WORD, unreadable);
    }
  }

  /** Unpacks the file with the reader the document is opened with, and keeps nothing of it. */
  private static void requireReadableSize(byte[] bytes) {
    long size = 0;
    int entries = 0;
    try (ZipArchiveInputStream parts = new ZipArchiveInputStream(new ByteArrayInputStream(bytes))) {
      while (size <= MAX_UNPACKED_SIZE
          && entries <= MAX_ZIP_ENTRIES
          && parts.getNextEntry() != null) {
        entries++;
        size += parts.skip(MAX_UNPACKED_SIZE + 1 - size);
      }
    } catch (IOException unreadable) {
      throw new IllegalArgumentException(NOT_WORD, unreadable);
    }
    if (entries > MAX_ZIP_ENTRIES) {
      throw new IllegalArgumentException("The document contains too many archive entries");
    }
    if (size > MAX_UNPACKED_SIZE) {
      throw new IllegalArgumentException("The document is larger than 50 MB once unpacked");
    }
  }

  private ImportedArticle toArticle() {
    document.getBodyElements().forEach(this::add);
    return new ImportedArticle()
        .withTitle(title)
        .withContent(content.html())
        .withOmittedPictures(omittedPictures);
  }

  private void add(IBodyElement block) {
    if (block instanceof XWPFParagraph paragraph) {
      addParagraph(paragraph);
    } else if (block instanceof XWPFTable table) {
      lists.end();
      content.appendChild(table(table));
    } else if (block instanceof XWPFSDT control) {
      control.getContent().getText().lines().forEach(line -> addText(new Element("p").text(line)));
    }
  }

  private void addParagraph(XWPFParagraph paragraph) {
    String style = styleOf(paragraph);
    Matcher heading = HEADING.matcher(style);
    if (style.equals(TITLE) && title == null) {
      title = paragraph.getText().strip();
    } else if (heading.matches()) {
      lists.end();
      int level = Math.min(Integer.parseInt(heading.group(1)) + 1, DEEPEST_HEADING);
      content.appendChild(words(paragraph, new Element("h" + level)));
    } else {
      Element text = words(paragraph, new Element("p"));
      numbering
          .itemOf(paragraph)
          .ifPresentOrElse(
              item -> lists.add(item.level(), item.isOrdered(), text), () -> addText(text));
    }
  }

  private void addText(Element text) {
    if (!text.text().isBlank()) {
      lists.end();
      content.appendChild(text);
    }
  }

  private String styleOf(XWPFParagraph paragraph) {
    XWPFStyle style =
        document.getStyles() == null || paragraph.getStyleID() == null
            ? null
            : document.getStyles().getStyle(paragraph.getStyleID());
    return style == null || style.getName() == null ? "" : style.getName().toLowerCase(Locale.ROOT);
  }

  private Element table(XWPFTable table) {
    Element body = new Element("tbody");
    for (XWPFTableRow row : table.getRows()) {
      String cellName = body.childrenSize() == 0 ? HEADER_CELL : CELL;
      Element line = body.appendElement("tr");
      row.getTableCells().forEach(cell -> line.appendChild(cell(cell, cellName)));
    }
    return new Element("table").appendChild(body);
  }

  private Element cell(XWPFTableCell cell, String name) {
    Element result = new Element(name);
    cell.getBodyElements().forEach(block -> addToCell(block, result));
    return result;
  }

  /** An article has no table inside a table, so the inner one becomes a line for each row. */
  private void addToCell(IBodyElement block, Element cell) {
    if (block instanceof XWPFParagraph paragraph) {
      cell.appendChild(words(paragraph, new Element("p")));
    } else if (block instanceof XWPFTable table) {
      table.getRows().forEach(row -> cell.appendChild(line(row)));
    } else if (block instanceof XWPFSDT control) {
      cell.appendChild(new Element("p").text(control.getContent().getText().strip()));
    }
  }

  private static Element line(XWPFTableRow row) {
    String text =
        row.getTableCells().stream()
            .map(cell -> cell.getText().strip())
            .collect(Collectors.joining(" | "));
    return new Element("p").text(text);
  }

  private Element words(XWPFParagraph paragraph, Element target) {
    for (IRunElement run : paragraph.getIRuns()) {
      if (run instanceof XWPFRun text) {
        addRun(text, target);
      } else if (run instanceof XWPFSDT control) {
        target.appendText(control.getContent().getText().strip());
      }
    }
    return target;
  }

  private void addRun(XWPFRun run, Element paragraph) {
    omittedPictures += run.getEmbeddedPictures().size();
    String text = run.text();
    if (!text.isEmpty()) {
      Element target = linked(run, paragraph);
      target = run.isBold() ? target.appendElement("strong") : target;
      target = run.isItalic() ? target.appendElement("em") : target;
      target = run.isStrikeThrough() ? target.appendElement("s") : target;
      addLines(text, target);
    }
  }

  private Element linked(XWPFRun run, Element paragraph) {
    XWPFHyperlink link =
        run instanceof XWPFHyperlinkRun linkRun ? linkRun.getHyperlink(document) : null;
    String url = link == null ? null : link.getURL();
    return isSafeLinkUrl(url) ? paragraph.appendElement("a").attr("href", url) : paragraph;
  }

  private static boolean isSafeLinkUrl(String url) {
    boolean safe = false;
    if (!nullOrEmpty(url)) {
      try {
        String scheme = URI.create(url.trim()).getScheme();
        safe = scheme != null && SAFE_LINK_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT));
      } catch (IllegalArgumentException ignored) {
        safe = false;
      }
    }
    return safe;
  }

  private static void addLines(String text, Element target) {
    String[] lines = text.split("\n", -1);
    target.appendText(lines[0]);
    for (int line = 1; line < lines.length; line++) {
      target.appendElement("br");
      target.appendText(lines[line]);
    }
  }
}
