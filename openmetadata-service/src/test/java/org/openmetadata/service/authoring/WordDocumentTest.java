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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.data.ImportedArticle;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSdtContentBlock;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;

class WordDocumentTest {
  record Text(String name, Consumer<XWPFDocument> written, String html) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<Text> texts() {
    return Stream.of(
        new Text("heading", document -> styled(document, "Heading1", "Scope"), "<h2>Scope</h2>"),
        new Text(
            "deep heading", document -> styled(document, "Heading4", "Detail"), "<h3>Detail</h3>"),
        new Text("empty line", document -> document.createParagraph(), ""),
        new Text(
            "markup in the words",
            document -> document.createParagraph().createRun().setText("a <b> & c"),
            "<p>a &lt;b&gt; &amp; c</p>"),
        new Text(
            "emphasis",
            WordDocumentTest::writeBoldItalic,
            "<p>Never <strong><em>join</em></strong></p>"),
        new Text(
            "link",
            document ->
                document
                    .createParagraph()
                    .createHyperlinkRun("https://example.com/a")
                    .setText("guide"),
            "<p><a href=\"https://example.com/a\">guide</a></p>"),
        new Text(
            "content control around paragraphs",
            WordDocumentTest::writeControlledParagraphs,
            "<p>Owner</p><p>Finance</p><p>End</p>"),
        new Text(
            "content control in a line",
            WordDocumentTest::writeControlledWords,
            "<p>Owned by Finance</p>"),
        new Text(
            "nested list",
            WordDocumentTest::writeNestedList,
            "<ul><li><p>a</p><ul><li><p>b</p></li></ul></li><li><p>c</p></li></ul><p>End</p>"),
        new Text(
            "list whose bullets come from the style",
            WordDocumentTest::writeStyledList,
            "<ul><li><p>a</p></li></ul><p>b</p>"),
        new Text(
            "table inside a table",
            WordDocumentTest::writeTableInTable,
            "<table><tbody><tr><th><p>Tiers</p><p>Gold | 5 days</p></th></tr></tbody></table>"),
        new Text(
            "table",
            WordDocumentTest::writeTable,
            "<table><tbody><tr><th><p>Tier</p></th></tr><tr><td><p>Gold</p></td></tr></tbody>"
                + "</table>"));
  }

  @ParameterizedTest
  @MethodSource("texts")
  void keepsTheStructureOfTheText(Text text) throws IOException {
    ImportedArticle article = read(text.written());

    assertEquals(compact(text.html()), compact(article.getContent()));
  }

  /** A file can name any level, and each one would become an element. */
  @ParameterizedTest
  @ValueSource(ints = {9, 100_000_000, Integer.MAX_VALUE})
  void aListIsNoDeeperThanWordAllows(int level) throws IOException {
    ImportedArticle article = read(document -> writeItemAt(document, BigInteger.valueOf(level)));

    assertEquals(9, Jsoup.parseBodyFragment(article.getContent()).select("ul, ol").size());
  }

  @Test
  void aListItemAboveTheTopLevelIsAtTheTopLevel() throws IOException {
    ImportedArticle article = read(document -> writeItemAt(document, BigInteger.valueOf(-1)));

    assertEquals(1, Jsoup.parseBodyFragment(article.getContent()).select("ul, ol").size());
  }

  @Test
  void takesTheTitleOutOfTheText() throws IOException {
    ImportedArticle article = read(document -> styled(document, "Title", "Refund policy"));

    assertEquals("Refund policy", article.getTitle());
    assertEquals("", article.getContent());
  }

  @Test
  void countsThePicturesItLeavesOut() throws IOException {
    ImportedArticle article = read(WordDocumentTest::writePicture);

    assertEquals(1, article.getOmittedPictures());
  }

  @Test
  void refusesAFileThatIsTooLargeOnceUnpacked() throws IOException {
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    try (ZipOutputStream parts = new ZipOutputStream(file)) {
      parts.putNextEntry(new ZipEntry("word/document.xml"));
      parts.write(new byte[50 * 1024 * 1024 + 1]);
    }

    IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> WordDocument.read(new ByteArrayInputStream(file.toByteArray())));

    assertEquals("The document is larger than 50 MB once unpacked", refused.getMessage());
  }

  /** Damaged files name lists they don't define. */
  @Test
  void aListWithoutADefinitionIsANumberedOne() throws IOException {
    ImportedArticle article =
        read(
            document -> {
              document.createNumbering().addNum(BigInteger.TEN, BigInteger.TWO);
              XWPFParagraph item = document.createParagraph();
              item.setNumID(BigInteger.TEN);
              item.createRun().setText("a");
            });

    assertEquals("<ol><li><p>a</p></li></ol>", compact(article.getContent()));
  }

  @Test
  void refusesAFileOfAnotherKind() {
    byte[] file = "Plain text".getBytes(StandardCharsets.UTF_8);

    assertThrows(
        IllegalArgumentException.class, () -> WordDocument.read(new ByteArrayInputStream(file)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "javascript:alert(1)",
        "data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==",
        "vbscript:msgbox(1)",
        "file:///etc/passwd"
      })
  void stripsUnsafeHyperlinkSchemes(String unsafeUrl) throws IOException {
    ImportedArticle article =
        read(
            document ->
                document.createParagraph().createHyperlinkRun(unsafeUrl).setText("click me"));

    assertEquals("<p>click me</p>", compact(article.getContent()));
  }

  @Test
  void preservesHttpsHyperlinksWithSpaces() throws IOException {
    String url = "https://example.sharepoint.com/sites/Data%20Team/Spec.docx";
    ImportedArticle article =
        read(document -> document.createParagraph().createHyperlinkRun(url).setText("Spec"));

    assertEquals("<p><a href=\"" + url + "\">Spec</a></p>", compact(article.getContent()));
  }

  @Test
  void refusesAFileWithTooManyArchiveEntries() throws IOException {
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    try (ZipOutputStream parts = new ZipOutputStream(file)) {
      for (int i = 0; i <= 10_000; i++) {
        parts.putNextEntry(new ZipEntry("e" + i));
        parts.closeEntry();
      }
    }

    IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> WordDocument.read(new ByteArrayInputStream(file.toByteArray())));

    assertEquals("The document contains too many archive entries", refused.getMessage());
  }

  private static ImportedArticle read(Consumer<XWPFDocument> written) throws IOException {
    try (XWPFDocument document = new XWPFDocument()) {
      written.accept(document);
      ByteArrayOutputStream file = new ByteArrayOutputStream();
      document.write(file);
      return WordDocument.read(new ByteArrayInputStream(file.toByteArray()));
    }
  }

  private static String compact(String html) {
    return Jsoup.parseBodyFragment(html).body().html().replaceAll(">\\s+<", "><");
  }

  private static void styled(XWPFDocument document, String styleId, String text) {
    CTStyle style = CTStyle.Factory.newInstance();
    style.setStyleId(styleId);
    // Word names its own styles "heading 1", whatever the language of the program
    style.addNewName().setVal(styleId.replaceAll("(\\d)", " $1").toLowerCase());
    document.createStyles().addStyle(new XWPFStyle(style));
    XWPFParagraph paragraph = document.createParagraph();
    paragraph.setStyle(styleId);
    paragraph.createRun().setText(text);
  }

  /** A template lets people fill in a part of the text through a content control. */
  private static void writeControlledParagraphs(XWPFDocument document) {
    CTSdtContentBlock control = document.getDocument().getBody().addNewSdt().addNewSdtContent();
    control.addNewP().addNewR().addNewT().setStringValue("Owner");
    control.addNewP().addNewR().addNewT().setStringValue("Finance");
    document.createParagraph().createRun().setText("End");
  }

  private static void writeControlledWords(XWPFDocument document) {
    XWPFParagraph paragraph = document.createParagraph();
    paragraph.createRun().setText("Owned by ");
    paragraph.getCTP().addNewSdt().addNewSdtContent().addNewR().addNewT().setStringValue("Finance");
  }

  private static void writeBoldItalic(XWPFDocument document) {
    XWPFParagraph paragraph = document.createParagraph();
    paragraph.createRun().setText("Never ");
    XWPFRun run = paragraph.createRun();
    run.setBold(true);
    run.setItalic(true);
    run.setText("join");
  }

  private static void writeNestedList(XWPFDocument document) {
    CTAbstractNum bullets = CTAbstractNum.Factory.newInstance();
    bullets.setAbstractNumId(BigInteger.ZERO);
    addBullet(bullets, BigInteger.ZERO);
    addBullet(bullets, BigInteger.ONE);
    var numbering = document.createNumbering();
    BigInteger list = numbering.addNum(numbering.addAbstractNum(new XWPFAbstractNum(bullets)));
    writeItem(document, list, 0, "a");
    writeItem(document, list, 1, "b");
    writeItem(document, list, 0, "c");
    document.createParagraph().createRun().setText("End");
  }

  /** The second paragraph has the same style, and was taken out of the list by hand. */
  private static void writeStyledList(XWPFDocument document) {
    CTAbstractNum bullets = CTAbstractNum.Factory.newInstance();
    bullets.setAbstractNumId(BigInteger.ZERO);
    addBullet(bullets, BigInteger.ZERO);
    var numbering = document.createNumbering();
    BigInteger list = numbering.addNum(numbering.addAbstractNum(new XWPFAbstractNum(bullets)));
    CTStyle style = CTStyle.Factory.newInstance();
    style.setStyleId("ListBullet");
    style.addNewName().setVal("list bullet");
    style.addNewPPr().addNewNumPr().addNewNumId().setVal(list);
    CTStyle own = CTStyle.Factory.newInstance();
    own.setStyleId("OwnBullet");
    own.addNewName().setVal("own bullet");
    own.addNewBasedOn().setVal("ListBullet");
    document.createStyles().addStyle(new XWPFStyle(style));
    document.getStyles().addStyle(new XWPFStyle(own));
    writeStyledItem(document, "a");
    writeStyledItem(document, "b").setNumID(BigInteger.ZERO);
  }

  private static XWPFParagraph writeStyledItem(XWPFDocument document, String text) {
    XWPFParagraph item = document.createParagraph();
    item.setStyle("OwnBullet");
    item.createRun().setText(text);
    return item;
  }

  private static void addBullet(CTAbstractNum bullets, BigInteger depth) {
    var level = bullets.addNewLvl();
    level.setIlvl(depth);
    level.addNewNumFmt().setVal(STNumberFormat.BULLET);
  }

  private static void writeItemAt(XWPFDocument document, BigInteger level) {
    XWPFParagraph item = document.createParagraph();
    item.setNumID(BigInteger.ONE);
    item.setNumILvl(level);
    item.createRun().setText("Deep");
  }

  private static void writeItem(XWPFDocument document, BigInteger list, int depth, String text) {
    XWPFParagraph item = document.createParagraph();
    item.setNumID(list);
    item.setNumILvl(BigInteger.valueOf(depth));
    item.createRun().setText(text);
  }

  private static void writeTable(XWPFDocument document) {
    XWPFTable table = document.createTable(2, 1);
    table.getRow(0).getCell(0).setText("Tier");
    table.getRow(1).getCell(0).setText("Gold");
  }

  private static void writeTableInTable(XWPFDocument document) {
    XWPFTableCell cell = document.createTable(1, 1).getRow(0).getCell(0);
    cell.setText("Tiers");
    CTRow inner = cell.getCTTc().addNewTbl().addNewTr();
    Stream.of("Gold", "5 days")
        .forEach(text -> inner.addNewTc().addNewP().addNewR().addNewT().setStringValue(text));
  }

  private static void writePicture(XWPFDocument document) {
    try {
      document
          .createParagraph()
          .createRun()
          .addPicture(
              new ByteArrayInputStream(new byte[] {1}), PictureType.PNG, "flow.png", 100, 100);
    } catch (InvalidFormatException | IOException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
