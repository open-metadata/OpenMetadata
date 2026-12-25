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

import java.util.Optional;
import java.util.Set;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeFilter;
import org.openmetadata.schema.entity.feed.InlineReviewAnchor;

/**
 * An article's words as the editor counts them to anchor a comment (reviewAnchor.utils.ts): one
 * line per block, and a sign where something that is not text stands.
 */
record EditorText(String text) {
  private static final int CONTEXT_LENGTH = 40;
  private static final char BLOCK_BREAK = '\n';
  private static final char NOT_TEXT = '\uFFFC';
  private static final Set<String> TAGS_WITHOUT_TEXT =
      Set.of("br", "hr", "img", "block-math-equation");
  private static final Set<String> TYPES_WITHOUT_TEXT =
      Set.of("catalog-item", "file-attachment", "mention", "hashtag");

  static EditorText of(String html) {
    Reader reader = new Reader();
    ArticleMarkdown.parse(html).filter(reader);
    return new EditorText(reader.text.toString());
  }

  /** The place of {@code quote}, unless it is not in the text or could be more than one place. */
  Optional<InlineReviewAnchor> place(String quote) {
    int start = quote == null || quote.isBlank() ? -1 : text.indexOf(quote);
    boolean isCertain = start >= 0 && text.indexOf(quote, start + 1) < 0;
    return isCertain ? Optional.of(anchor(start, start + quote.length())) : Optional.empty();
  }

  private InlineReviewAnchor anchor(int start, int end) {
    return new InlineReviewAnchor()
        .withQuote(text.substring(start, end))
        .withPrefix(text.substring(Math.max(0, start - CONTEXT_LENGTH), start))
        .withSuffix(text.substring(end, Math.min(text.length(), end + CONTEXT_LENGTH)));
  }

  private static final class Reader implements NodeFilter {
    private final StringBuilder text = new StringBuilder();

    @Override
    public FilterResult head(Node node, int depth) {
      FilterResult next = FilterResult.CONTINUE;
      if (node instanceof TextNode words) {
        if (!isBetweenBlocks(words)) {
          add(words);
        }
      } else if (node instanceof Element element && hasNoText(element)) {
        text.append(NOT_TEXT);
        next = FilterResult.SKIP_CHILDREN;
      } else if (node instanceof Element element && element.isBlock() && !isAtLineStart()) {
        text.append(BLOCK_BREAK);
      }
      return next;
    }

    private void add(TextNode words) {
      boolean isCode = words.parent() instanceof Element parent && parent.closest("pre") != null;
      String value = isCode ? words.getWholeText() : words.text();
      text.append(isAtLineStart() && !isCode ? value.stripLeading() : value);
    }

    private static boolean isBetweenBlocks(TextNode words) {
      return words.isBlank()
          && words.parent() instanceof Element parent
          && parent.children().stream().anyMatch(Element::isBlock);
    }

    private boolean isAtLineStart() {
      return !text.isEmpty() && text.charAt(text.length() - 1) == BLOCK_BREAK;
    }

    private static boolean hasNoText(Element element) {
      return TAGS_WITHOUT_TEXT.contains(element.normalName())
          || TYPES_WITHOUT_TEXT.contains(element.attr("data-type"));
    }
  }
}
