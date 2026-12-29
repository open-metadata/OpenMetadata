/*
 *  Copyright 2024 Collate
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DescriptionSanitizerTest {

  @Test
  void nullInputReturnsNull() {
    assertNull(DescriptionSanitizer.sanitize(null));
  }

  @Test
  void allowedElementsArePreserved() {
    String input = "<p><strong>bold</strong> and <em>italic</em></p>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("<strong>bold</strong>"));
    assertTrue(result.contains("<em>italic</em>"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"width: 240px;", "width: 80.5px", "min-width: 25px;"})
  void aTableColumnKeepsItsWidth(String width) {
    String column = DescriptionSanitizer.sanitize("<table><col style=\"" + width + "\"></table>");

    assertTrue(column.contains("style=\"" + width + "\""), column);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<col style=\"width: 9px; background: url(https://example.com)\">",
        "<col style=\"width: 99999px\">",
        "<p style=\"width: 9px\">x</p>"
      })
  void noOtherStyleIsKept(String html) {
    String result = DescriptionSanitizer.sanitize("<table>" + html + "</table>");

    assertFalse(result.contains("style"), result);
  }

  @Test
  void scriptTagIsStripped() {
    String result = DescriptionSanitizer.sanitize("<script>alert(1)</script><p>safe</p>");

    assertFalse(result.contains("<script"));
    assertFalse(result.contains("alert(1)"));
    assertTrue(result.contains("safe"));
  }

  @Test
  void imgOnerrorEventHandlerIsStripped() {
    String result =
        DescriptionSanitizer.sanitize("<img src=\"x\" onerror=\"alert(document.cookie)\">");

    assertFalse(result.contains("onerror"));
    assertFalse(result.contains("alert("));
  }

  @Test
  void iframeIsStripped() {
    String result = DescriptionSanitizer.sanitize("<iframe src=\"https://evil.com\"></iframe>safe");

    assertFalse(result.contains("<iframe"));
    assertTrue(result.contains("safe"));
  }

  @Test
  void javascriptHrefIsStripped() {
    String result = DescriptionSanitizer.sanitize("<a href=\"javascript:alert(1)\">click</a>");

    assertFalse(result.contains("javascript:"));
  }

  @Test
  void httpsHrefIsAllowed() {
    String result = DescriptionSanitizer.sanitize("<a href=\"https://example.com\">link</a>");

    assertTrue(result.contains("https://example.com"));
  }

  @Test
  void relativeHrefIsAllowed() {
    String result = DescriptionSanitizer.sanitize("<a href=\"/docs/page\">link</a>");

    assertTrue(result.contains("/docs/page"));
  }

  @Test
  void anchorHrefIsAllowed() {
    String result = DescriptionSanitizer.sanitize("<a href=\"#section\">jump</a>");

    assertTrue(result.contains("#section"));
  }

  @Test
  void targetAttributeIsStripped() {
    String result =
        DescriptionSanitizer.sanitize("<a href=\"https://example.com\" target=\"_blank\">link</a>");

    assertFalse(result.contains("target="));
  }

  @Test
  void safeRelValuesAreAllowed() {
    String result =
        DescriptionSanitizer.sanitize(
            "<a href=\"https://example.com\" rel=\"noopener noreferrer\">link</a>");

    assertTrue(result.contains("noopener noreferrer"));
  }

  @Test
  void unsafeRelValuesAreStripped() {
    String result =
        DescriptionSanitizer.sanitize(
            "<a href=\"https://example.com\" rel=\"stylesheet\">link</a>");

    assertFalse(result.contains("rel=\"stylesheet\""));
  }

  @Test
  void svgDataUriInImgIsStripped() {
    String result =
        DescriptionSanitizer.sanitize("<img src=\"data:image/svg+xml,<svg onload='alert(1)'/>\"/>");

    assertFalse(result.contains("svg+xml"));
    assertFalse(result.contains("onload"));
  }

  @Test
  void safeRasterDataUriIsAllowed() {
    String result =
        DescriptionSanitizer.sanitize("<img src=\"data:image/png;base64,abc123\" alt=\"test\">");

    assertTrue(result.contains("data:image/png;base64,abc123"));
  }

  @Test
  void httpsImgSrcIsAllowed() {
    String result =
        DescriptionSanitizer.sanitize("<img src=\"https://example.com/img.png\" alt=\"photo\">");

    assertTrue(result.contains("https://example.com/img.png"));
  }

  @Test
  void tableElementsArePreserved() {
    String input =
        "<table><thead><tr><th>H1</th></tr></thead><tbody><tr><td>D1</td></tr></tbody></table>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("<table>"));
    assertTrue(result.contains("<th>"));
    assertTrue(result.contains("<td>"));
  }

  @Test
  void onclickAttributeIsStripped() {
    String result = DescriptionSanitizer.sanitize("<div onclick=\"evil()\">content</div>");

    assertFalse(result.contains("onclick"));
    assertTrue(result.contains("content"));
  }

  @Test
  void headingsArePreserved() {
    String result = DescriptionSanitizer.sanitize("<h1>Title</h1><h2>Sub</h2>");

    assertTrue(result.contains("<h1>Title</h1>"));
    assertTrue(result.contains("<h2>Sub</h2>"));
  }

  @Test
  void listsArePreserved() {
    String result = DescriptionSanitizer.sanitize("<ul><li>item</li></ul>");

    assertTrue(result.contains("<ul>"));
    assertTrue(result.contains("<li>item</li>"));
  }

  @Test
  void entityLinkTokensArePreserved() {
    String input = "<p>See <#E::table::bigquery.shopify.product> for details</p>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("<#E::table::bigquery.shopify.product>"));
    assertTrue(result.contains("for details"));
  }

  @Test
  void entityLinkWithFallbackTextIsPreserved() {
    String input = "<#E::user::admin|[@Admin](/user/admin)>";
    String result = DescriptionSanitizer.sanitize(input);

    assertEquals("<#E::user::admin|[@Admin](/user/admin)>", result);
  }

  @Test
  void multipleEntityLinksArePreserved() {
    String input = "<p><#E::table::db.schema.t1> and <#E::table::db.schema.t2> are related</p>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("<#E::table::db.schema.t1>"));
    assertTrue(result.contains("<#E::table::db.schema.t2>"));
  }

  @Test
  void anEntityLinkTokenInAnAttributeContextIsNotRestored() {
    // The link token stands where an href would be; if it were restored there it could carry an
    // event handler into the tag. It stays the inert placeholder instead.
    String input = "<a href=\"<#E::table::x\" onmouseover=\"y::z>\">click</a>";
    String result = DescriptionSanitizer.sanitize(input);

    assertFalse(result.contains("<#E::table::x"));
    assertFalse(result.contains("onmouseover"));
  }

  @Test
  void aLiteralPlaceholderInTheInputIsNotExpanded() {
    String result = DescriptionSanitizer.sanitize("<p>__OM_ENTITY_LINK_0_1__ literal</p>");

    assertTrue(result.contains("__OM_ENTITY_LINK_0_1__"));
  }

  @Test
  void aDescriptionOfManyEntityLinksSanitizesQuickly() {
    String link = "<#E::table::db.schema.t> ";
    String input = "<p>" + link.repeat(200_000) + "</p>";

    long start = System.nanoTime();
    String result = DescriptionSanitizer.sanitize(input);
    long elapsedSeconds = (System.nanoTime() - start) / 1_000_000_000L;

    assertTrue(result.contains("<#E::table::db.schema.t>"));
    assertTrue(elapsedSeconds < 10, "sanitizing took " + elapsedSeconds + "s");
  }

  @Test
  void entityLinkWithScriptInjectionIsStillSafe() {
    String input = "<p><#E::table::clean.fqn> and <script>alert(1)</script></p>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("<#E::table::clean.fqn>"));
    assertFalse(result.contains("<script"));
  }

  @Test
  void entityMentionAttributesOnAnchorArePreserved() {
    String input =
        "<p><a data-type=\"hashtag\" data-id=\"abc123\" data-label=\"Article\""
            + " href=\"https://open-metadata.example.org/tags/KnowledgeCenter\""
            + " data-entitytype=\"tag\" data-fqn=\"KnowledgeCenter.Article\">"
            + "<#E::tag::KnowledgeCenter.Article|[#Article](https://open-metadata.example.org/tags/KnowledgeCenter)>"
            + "</a></p>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("data-type=\"hashtag\""));
    assertTrue(result.contains("data-label=\"Article\""));
    assertTrue(result.contains("data-fqn=\"KnowledgeCenter.Article\""));
    assertTrue(result.contains("data-entitytype=\"tag\""));
    assertTrue(
        result.contains(
            "<#E::tag::KnowledgeCenter.Article|[#Article](https://open-metadata.example.org/tags/KnowledgeCenter)>"));
  }

  @Test
  void fileAttachmentDivAttributesArePreserved() {
    String input =
        "<p></p><div data-type=\"file-attachment\""
            + " data-url=\"https://example.com/image.png\""
            + " data-filename=\"image.png\""
            + " data-mimetype=\"image\""
            + " data-uploading=\"false\""
            + " data-upload-progress=\"0\""
            + " data-is-image=\"true\""
            + " data-filesize=\"1024\""
            + " data-alt=\"test image\""
            + " data-callouttype=\"info\"></div><p></p>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("data-type=\"file-attachment\""));
    assertTrue(result.contains("data-url=\"https://example.com/image.png\""));
    assertTrue(result.contains("data-filename=\"image.png\""));
    assertTrue(result.contains("data-mimetype=\"image\""));
    assertTrue(result.contains("data-uploading=\"false\""));
    assertTrue(result.contains("data-upload-progress=\"0\""));
    assertTrue(result.contains("data-is-image=\"true\""));
    assertTrue(result.contains("data-filesize=\"1024\""));
    assertTrue(result.contains("data-alt=\"test image\""));
    assertTrue(result.contains("data-callouttype=\"info\""));
  }

  @Test
  void mathEquationElementIsPreserved() {
    String input =
        "<block-math-equation math_equation=\"$x^2 + y^2 = z^2$\" isediting=\"false\"></block-math-equation>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("<block-math-equation"));
    assertTrue(result.contains("math_equation="));
    assertTrue(result.contains("isediting=\"false\""));
  }

  @Test
  void mathEquationIsEditingRejectsNonBoolean() {
    String input =
        "<block-math-equation math_equation=\"x\" isediting=\"onclick=alert(1)\"></block-math-equation>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("<block-math-equation"));
    assertFalse(result.contains("onclick"));
  }

  @Test
  void pureMarkdownBackticksAreNotEncoded() {
    String input = "**Source:** `deal_option_attrs`";
    assertEquals(input, DescriptionSanitizer.sanitize(input));
  }

  @Test
  void pureMarkdownApostrophesAreNotEncoded() {
    String input = "It's a test with 'single quotes'";
    assertEquals(input, DescriptionSanitizer.sanitize(input));
  }

  @Test
  void entityLinkWithSurroundingMarkdownIsPreserved() {
    String input = "See `table` via <#E::table::db.schema.t1>";
    assertEquals(input, DescriptionSanitizer.sanitize(input));
  }

  @Test
  void entityMentionAttributesOnAnchorArePreservedForMention() {
    String input =
        "<a data-type=\"mention\" data-id=\"u1\" data-label=\"admin\""
            + " href=\"https://open-metadata.example.org/users/admin\""
            + " data-entitytype=\"user\" data-fqn=\"admin\">"
            + "<#E::user::admin|[@admin](https://open-metadata.example.org/users/admin)>"
            + "</a>";
    String result = DescriptionSanitizer.sanitize(input);

    assertTrue(result.contains("data-type=\"mention\""));
    assertTrue(result.contains("data-label=\"admin\""));
    assertTrue(result.contains("data-fqn=\"admin\""));
    assertTrue(result.contains("data-entitytype=\"user\""));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<ul data-type=\"taskList\"><li data-checked=\"true\" data-type=\"taskItem\">"
            + "<div><p>Done</p></div></li></ul>",
        "<div data-type=\"rule\" data-level=\"must\">Mask the date of birth</div>",
        "<div data-type=\"agents\">Cite this article</div>",
        "<div data-type=\"toggle\"><p>Title</p><p>Detail</p></div>",
        "<div data-type=\"query\" data-question=\"How many are late?\"><pre>SELECT 1</pre></div>",
        "<div data-type=\"catalog-item\" data-kind=\"metric\" data-id=\"m1\"></div>",
        "<div data-type=\"catalog-item\" data-kind=\"table\" data-id=\"a1\""
            + " data-asset-type=\"aiApplication\"></div>"
      })
  void articleBlocksKeepWhatTellsThemApart(String block) {
    assertEquals(block, DescriptionSanitizer.sanitize(block));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<div data-type=\"rule\" data-level=\"javascript:alert\">Text</div>",
        "<div data-type=\"rule\" data-asset-type=\"nonsense\">Text</div>",
        "<div data-type=\"rule\" onclick=\"alert()\">Text</div>"
      })
  void articleBlocksKeepNothingElse(String block) {
    assertEquals("<div data-type=\"rule\">Text</div>", DescriptionSanitizer.sanitize(block));
  }
}
