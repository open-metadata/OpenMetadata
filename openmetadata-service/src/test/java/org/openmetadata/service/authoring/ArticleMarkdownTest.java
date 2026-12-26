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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The same blocks and forms as articleMarkdown.utils.test.ts, which people edit. */
class ArticleMarkdownTest {
  private static final String HIDDEN = "hidden";

  record Block(String name, String html, String markdown) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<Block> blocks() {
    return Stream.of(
        new Block("text", "<p>Plain text</p>", "Plain text"),
        new Block("heading", "<h2>Purpose</h2>", "## Purpose"),
        new Block("bulleted list", "<ul><li><p>a</p></li><li><p>b</p></li></ul>", "- a\n- b"),
        new Block(
            "numbered list",
            "<ol start=\"4\"><li><p>a</p></li><li><p>b</p></li></ol>",
            "4. a\n5. b"),
        new Block(
            "numbered list with a start that is no number",
            "<ol start=\"abc\"><li><p>a</p></li></ol>",
            "1. a"),
        new Block(
            "nested list", "<ul><li><p>a</p><ol><li><p>b</p></li></ol></li></ul>", "- a\n  1. b"),
        new Block(
            "to-do",
            "<ul data-type=\"taskList\"><li data-type=\"taskItem\" data-checked=\"true\">"
                + "<label><input type=\"checkbox\"><span></span></label><div><p>a</p></div></li></ul>",
            "- [x] a"),
        new Block("quote", "<blockquote><p>a</p><p>b</p></blockquote>", "> a\n>\n> b"),
        new Block("divider", "<hr>", "---"),
        new Block(
            "rule",
            "<div data-type=\"rule\" data-level=\"never\">Join back</div>",
            ":::rule{level=\"never\"}\nJoin back\n:::"),
        new Block(
            "verified query",
            "<div data-type=\"query\" data-question=\"How &quot;late&quot;?\">"
                + "<pre>SELECT 1\n  FROM t</pre></div>",
            "```sql verified question=\"How \\\"late\\\"?\"\nSELECT 1\n  FROM t\n```"),
        new Block(
            "agent note", "<div data-type=\"agents\">Cite this</div>", ":::agents\nCite this\n:::"),
        new Block(
            "rule that holds blocks",
            "<div data-type=\"rule\" data-level=\"must\"><p>One</p><ul><li><p>a</p></li></ul></div>",
            ":::rule{level=\"must\"}\nOne\n\n- a\n:::"),
        new Block(
            "agent note that holds blocks",
            "<div data-type=\"agents\"><p>One</p><p>Two</p></div>",
            ":::agents\nOne\n\nTwo\n:::"),
        new Block(
            "callout",
            "<div data-type=\"callout\" data-calloutType=\"warning\"><p>Careful</p></div>",
            "> [!WARNING]\n> Careful"),
        new Block(
            "toggle that holds a rule",
            "<div data-type=\"toggle\"><p>Title</p>"
                + "<div data-type=\"rule\" data-level=\"must\">One</div></div>",
            "::::details[Title]\n:::rule{level=\"must\"}\nOne\n:::\n::::"),
        new Block(
            "code",
            "<pre><code class=\"language-python\">a = 1\n\nb = 2</code></pre>",
            "```python\na = 1\n\nb = 2\n```"),
        new Block(
            "table",
            "<table><tbody><tr><th><p>A</p></th><th><p>B</p></th></tr>"
                + "<tr><td><p>1|2</p></td><td><p></p></td></tr></tbody></table>",
            "| A | B |\n| --- | --- |\n| 1\\|2 |  |"),
        new Block(
            "image",
            "<div data-type=\"file-attachment\" data-url=\"https://x.y/a.png\""
                + " data-is-image=\"true\" data-alt=\"A chart\"></div>",
            "![A chart](https://x.y/a.png)"),
        new Block(
            "catalog item",
            "<div data-type=\"catalog-item\" data-kind=\"lineage\" data-id=\"t1\"></div>",
            "::lineage{fqn=\"svc.\\\"a.b\\\".loans\"}"),
        new Block(
            "data asset that is not a table",
            "<div data-type=\"catalog-item\" data-kind=\"table\" data-id=\"t1\""
                + " data-asset-type=\"aiApplication\"></div>",
            "::aiApplication{fqn=\"svc.\\\"a.b\\\".loans\"}"),
        new Block(
            "lineage of something that is not a table",
            "<div data-type=\"catalog-item\" data-kind=\"lineage\" data-id=\"t1\""
                + " data-asset-type=\"dashboard\"></div>",
            "::lineage{type=\"dashboard\" fqn=\"svc.\\\"a.b\\\".loans\"}"),
        new Block(
            "data asset of an unknown type",
            "<div data-type=\"catalog-item\" data-kind=\"table\" data-id=\"t1\""
                + " data-asset-type=\"nonsense\"></div>",
            "::table{fqn=\"svc.\\\"a.b\\\".loans\"}"),
        new Block(
            "catalog item without a name",
            "<div data-type=\"catalog-item\" data-kind=\"term\" data-id=\"hidden\"></div>",
            "::term{id=\"hidden\"}"),
        new Block(
            "catalog item nobody chose",
            "<div data-type=\"catalog-item\" data-kind=\"metric\"></div>",
            "::metric{fqn=\"\"}"),
        new Block(
            "formats",
            "<p>a <strong>b </strong><em>c</em> <s>d</s> <code>e</code>"
                + " <a href=\"https://x.y\">f</a><br>g</p>",
            "a **b** *c* ~~d~~ `e` [f](https://x.y)\ng"));
  }

  @ParameterizedTest
  @MethodSource("blocks")
  void writesABlock(Block block) {
    assertEquals(block.markdown(), write(block.html()));
  }

  @Test
  void separatesBlocksWithAnEmptyLineAndLeavesOutEmptyOnes() {
    assertEquals("a\n\nb", write("<p>a</p><p></p><p>b</p>"));
  }

  @Test
  void tellsMarkdownFromHtml() {
    assertTrue(ArticleMarkdown.isMarkdown("# Title\n\n1 < 2"));
    assertFalse(ArticleMarkdown.isMarkdown("<p>Text</p>"));
  }

  private static String write(String html) {
    return ArticleMarkdown.write(
        ArticleMarkdown.parse(html),
        item ->
            HIDDEN.equals(item.attr("data-id")) || item.attr("data-id").isEmpty()
                ? Optional.empty()
                : Optional.of("svc.\"a.b\".loans"));
  }
}
