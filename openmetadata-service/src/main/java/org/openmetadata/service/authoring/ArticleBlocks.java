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

import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jsoup.nodes.Element;

/**
 * The blocks of an article whose meaning is in their attributes: how strict a rule is, the question
 * a query answers, which item of the catalog is shown. Cleaning a text for an agent drops the
 * attributes, so these blocks are first written out in words.
 */
public final class ArticleBlocks {
  private static final String TYPES = "(rule|agents|query|catalog-item)";
  private static final Pattern MENTIONED = Pattern.compile("data-type=[\"']" + TYPES + "[\"']");
  private static final String SELECTOR = "div[data-type~=^" + TYPES + "$]";
  private static final String QUERY = "query";

  private ArticleBlocks() {}

  /** For a reader who is not known, so items of the catalog have their id and no name. */
  public static String writeOut(String html) {
    return writeOut(html, article -> item -> Optional.empty());
  }

  /** The rest of the text stays HTML, and the words are encoded like all of its text. */
  static String writeOut(
      String html, Function<Element, Function<Element, Optional<String>>> itemNames) {
    String result = html;
    if (!nullOrEmpty(html) && MENTIONED.matcher(html).find()) {
      Element article = ArticleMarkdown.parse(html);
      Function<Element, Optional<String>> names = itemNames.apply(article);
      article.select(SELECTOR).forEach(block -> block.replaceWith(inWords(block, names)));
      article.ownerDocument().outputSettings().prettyPrint(false);
      result = article.html();
    }
    return result;
  }

  private static Element inWords(Element block, Function<Element, Optional<String>> names) {
    String tag = QUERY.equals(block.attr("data-type")) ? "pre" : "p";
    return new Element(tag).text(ArticleMarkdown.writeBlock(block, names));
  }
}
