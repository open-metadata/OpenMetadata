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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.openmetadata.service.Entity;

/**
 * Writes an article's text as the Markdown agents read. The article page writes the same form for
 * people to edit (writeMarkdown.utils.ts), so a block added there needs its form here too.
 */
final class ArticleMarkdown {
  private static final int MAX_DEPTH = 64;
  private static final int SHORTEST_FENCE = 3;
  private static final String BLOCK_BREAK = "\n\n";
  private static final String LANGUAGE = "language-";
  private static final String ARTICLE_BLOCKS = "div[data-type~=^(rule|agents|query|catalog-item)$]";
  private static final Pattern HTML = Pattern.compile("^\\s*<[a-zA-Z]");
  private static final Pattern LIST_START = Pattern.compile("\\d{1,9}");
  private static final Pattern LIST = Pattern.compile("^(- |\\d+\\. )");
  private static final Pattern PADDED = Pattern.compile("^(\\s*)(.*?)(\\s*)$", Pattern.DOTALL);
  private static final Set<String> BLOCKS =
      Set.of(
          "p",
          "h1",
          "h2",
          "h3",
          "h4",
          "h5",
          "h6",
          "ul",
          "ol",
          "blockquote",
          "hr",
          "pre",
          "table",
          "div");

  private final Function<Element, Optional<String>> itemNames;

  private ArticleMarkdown(Function<Element, Optional<String>> itemNames) {
    this.itemNames = itemNames;
  }

  static Element parse(String html) {
    return Jsoup.parse(html, "", Parser.htmlParser().setMaxDepth(MAX_DEPTH)).body();
  }

  /** Text written before articles had blocks may be Markdown already, and stays as it is. */
  static boolean isMarkdown(String text) {
    return !HTML.matcher(text).find();
  }

  /** Whether the text has blocks that lose what they mean when only their words are kept. */
  static boolean hasArticleBlocks(Element article) {
    return !article.select(ARTICLE_BLOCKS).isEmpty();
  }

  static String write(Element article, Function<Element, Optional<String>> itemNames) {
    return new ArticleMarkdown(itemNames).blocks(article);
  }

  private String blocks(Element parent) {
    return String.join(BLOCK_BREAK, blockTexts(parent));
  }

  /** The blocks of an element. Words that stand between them make a block of their own. */
  private List<String> blockTexts(Element parent) {
    List<String> texts = new ArrayList<>();
    StringBuilder words = new StringBuilder();
    for (Node child : parent.childNodes()) {
      if (child instanceof Element element && BLOCKS.contains(element.normalName())) {
        addText(texts, words.toString());
        words.setLength(0);
        addText(texts, block(element));
      } else {
        words.append(inline(child));
      }
    }
    addText(texts, words.toString());
    return texts;
  }

  private static void addText(List<String> texts, String text) {
    if (!text.isBlank()) {
      texts.add(text.strip());
    }
  }

  private String block(Element block) {
    return switch (block.normalName()) {
      case "h1", "h2", "h3", "h4", "h5", "h6" -> heading(block);
      case "ul", "ol" -> list(block);
      case "blockquote" -> quoted(blocks(block));
      case "hr" -> "---";
      case "pre" -> fenced(languageOf(block), block.wholeText());
      case "table" -> table(block);
      case "div" -> articleBlock(block);
      default -> inlines(block);
    };
  }

  private String articleBlock(Element block) {
    return switch (block.attr("data-type")) {
      case "rule" -> container("rule{level=\"" + block.attr("data-level") + "\"}", inlines(block));
      case "agents" -> container("agents", inlines(block));
      case "toggle" -> toggle(block);
      case "callout" -> callout(block);
      case "query" -> fenced(
          "sql verified question=\"" + quote(block.attr("data-question")) + "\"",
          block.wholeText());
      case "catalog-item" -> catalogItem(block);
      case "file-attachment" -> file(block);
      default -> blocks(block);
    };
  }

  private String heading(Element heading) {
    return "#".repeat(heading.normalName().charAt(1) - '0') + " " + oneLine(heading);
  }

  private String list(Element list) {
    List<Element> items = list.children().stream().filter(item -> item.nameIs("li")).toList();
    // A draft is stored as it was sent, so this can be anything.
    int first =
        LIST_START.matcher(list.attr("start")).matches() ? Integer.parseInt(list.attr("start")) : 1;
    return IntStream.range(0, items.size())
        .mapToObj(
            index -> listItem(items.get(index), list.nameIs("ol") ? (first + index) + ". " : "- "))
        .collect(Collectors.joining("\n"));
  }

  private String listItem(Element item, String marker) {
    // The box itself is drawn by the editor; whether it is ticked is on the item.
    item.children().stream().filter(child -> child.nameIs("label")).forEach(Node::remove);
    String text =
        blockTexts(item).stream()
            .reduce(
                (left, right) -> left + (LIST.matcher(right).find() ? "\n" : BLOCK_BREAK) + right)
            .orElse("");
    return marker + box(item) + text.replaceAll("\n(?=[^\n])", "\n" + " ".repeat(marker.length()));
  }

  private static String box(Element item) {
    String box = "";
    if ("taskItem".equals(item.attr("data-type"))) {
      box = Boolean.parseBoolean(item.attr("data-checked")) ? "[x] " : "[ ] ";
    }
    return box;
  }

  private static String quoted(String text) {
    return text.lines().map(line -> ("> " + line).strip()).collect(Collectors.joining("\n"));
  }

  private String callout(Element callout) {
    String type = callout.attr("data-calloutType");
    return "> [!"
        + (type.isEmpty() ? "NOTE" : type.toUpperCase())
        + "]\n"
        + quoted(blocks(callout));
  }

  private String toggle(Element toggle) {
    List<String> texts = blockTexts(toggle);
    String title = texts.isEmpty() ? "" : texts.getFirst();
    String body = texts.stream().skip(1).collect(Collectors.joining(BLOCK_BREAK));
    return container("details[" + title + "]", body);
  }

  /** The colons around a block are more than any inside it, so that the right ones end it. */
  private static String container(String name, String text) {
    String colons = ":".repeat(Math.max(SHORTEST_FENCE, longestRun(text, ':') + 1));
    return colons + name + "\n" + text + "\n" + colons;
  }

  private static String fenced(String info, String text) {
    String fence = "`".repeat(Math.max(SHORTEST_FENCE, longestRun(text, '`') + 1));
    return fence + info + "\n" + text + "\n" + fence;
  }

  private static int longestRun(String text, char character) {
    int longest = 0;
    int run = 0;
    for (char current : text.toCharArray()) {
      run = current == character ? run + 1 : 0;
      longest = Math.max(longest, run);
    }
    return longest;
  }

  private static String languageOf(Element pre) {
    Element code = pre.selectFirst("code");
    return code == null
        ? ""
        : code.classNames().stream()
            .filter(name -> name.startsWith(LANGUAGE))
            .map(name -> name.substring(LANGUAGE.length()))
            .findFirst()
            .orElse("");
  }

  private String table(Element table) {
    List<String> rows = new ArrayList<>(table.select("tr").stream().map(this::row).toList());
    Element first = table.selectFirst("tr");
    if (first != null) {
      rows.add(1, "|" + " --- |".repeat(first.childrenSize()));
    }
    return String.join("\n", rows);
  }

  private String row(Element row) {
    return row.children().stream()
        .map(cell -> String.join("<br>", blockTexts(cell)).replace("\n", "<br>"))
        .map(cell -> cell.replace("|", "\\|"))
        .collect(Collectors.joining(" | ", "| ", " |"));
  }

  private String catalogItem(Element item) {
    Optional<String> name = itemNames.apply(item);
    String id = item.attr("data-id");
    String reference =
        id.isEmpty() || name.isPresent()
            ? "fqn=\"" + quote(name.orElse("")) + "\""
            : "id=\"" + quote(id) + "\"";
    return "::" + directive(item) + reference + "}";
  }

  /** A data asset is written as what it is. Lineage says what it is of, except for a table. */
  private static String directive(Element item) {
    String kind = item.attr("data-kind");
    String type = CatalogItems.typeOf(item);
    return switch (kind) {
      case "table" -> type + "{";
      case "lineage" -> Entity.TABLE.equals(type) ? "lineage{" : "lineage{type=\"" + type + "\" ";
      default -> kind + "{";
    };
  }

  private static String file(Element file) {
    boolean isImage = Boolean.parseBoolean(file.attr("data-is-image"));
    String label = file.attr(isImage ? "data-alt" : "data-filename");
    return (isImage ? "!" : "") + "[" + label + "](" + address(file.attr("data-url")) + ")";
  }

  /** A picture stored inside the text is only bytes to an agent, and there can be a lot of them. */
  private static String address(String source) {
    return source.startsWith("data:") ? "" : source;
  }

  private String oneLine(Element element) {
    return inlines(element).replace("\n", " ");
  }

  private String inlines(Element parent) {
    return parent.childNodes().stream().map(this::inline).collect(Collectors.joining()).strip();
  }

  private String inline(Node node) {
    String text = "";
    if (node instanceof TextNode words) {
      text = words.text();
    } else if (node instanceof Element element) {
      text = inlineElement(element);
    }
    return text;
  }

  private String inlineElement(Element element) {
    return switch (element.normalName()) {
      case "br" -> "\n";
      case "strong", "b" -> wrap(element, "**");
      case "em", "i" -> wrap(element, "*");
      case "s", "del" -> wrap(element, "~~");
      case "code" -> inlineCode(element.wholeText());
      case "a" -> "[" + words(element) + "](" + element.attr("href") + ")";
      case "img" -> "![" + element.attr("alt") + "](" + address(element.attr("src")) + ")";
      default -> words(element);
    };
  }

  private String words(Element element) {
    return element.childNodes().stream().map(this::inline).collect(Collectors.joining());
  }

  /** Spaces go outside, since Markdown only reads a mark that touches its words. */
  private String wrap(Element element, String mark) {
    String words = words(element);
    Matcher parts = PADDED.matcher(words);
    return !words.isBlank() && parts.matches()
        ? parts.group(1) + mark + parts.group(2) + mark + parts.group(3)
        : words;
  }

  private static String inlineCode(String text) {
    int longest = longestRun(text, '`');
    String fence = "`".repeat(longest + 1);
    String space = longest > 0 ? " " : "";
    return fence + space + text + space + fence;
  }

  private static String quote(String text) {
    return text.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
