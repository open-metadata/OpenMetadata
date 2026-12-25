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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openmetadata.service.authoring.CatalogItems;
import org.owasp.html.HtmlPolicyBuilder;
import org.owasp.html.PolicyFactory;

/**
 * Sanitizes user-supplied HTML/Markdown descriptions to prevent stored XSS attacks. Allows safe
 * markdown-generated HTML elements while stripping dangerous tags, attributes, and event handlers.
 */
public final class DescriptionSanitizer {

  private static final Pattern COLUMN_WIDTH =
      Pattern.compile("(min-)?width: ?\\d{1,4}(\\.\\d{1,4})?px;?");

  private static final PolicyFactory MARKDOWN_POLICY =
      new HtmlPolicyBuilder()
          // Protocols must be explicitly allowed for URL attributes to work
          .allowUrlProtocols("http", "https", "mailto", "data")
          // Formatting
          .allowElements(
              "p", "br", "hr", "em", "strong", "b", "i", "u", "s", "del", "ins", "sub", "sup",
              "small", "mark")
          // Headings
          .allowElements("h1", "h2", "h3", "h4", "h5", "h6")
          // Lists
          .allowElements("ul", "ol", "li")
          // Block elements
          .allowElements("blockquote", "pre", "code", "div", "span", "section")
          // Tables
          .allowElements(
              "table", "thead", "tbody", "tfoot", "tr", "th", "td", "caption", "colgroup", "col")
          // How wide someone made a column, and nothing else a style can say
          .allowAttributes("style")
          .matching(COLUMN_WIDTH)
          .onElements("col")
          // Links
          .allowElements("a")
          .allowAttributes("href")
          .matching(
              (elementName, attributeName, value) -> {
                if (value.startsWith("http://")
                    || value.startsWith("https://")
                    || value.startsWith("mailto:")
                    || value.startsWith("#")
                    || value.startsWith("/")) {
                  return value;
                }
                return null;
              })
          .onElements("a")
          // Disallow target to prevent reverse-tabnabbing; clients should add rel=noopener
          // noreferrer themselves when opening links in new tabs.
          .allowAttributes("rel")
          .matching(
              (elementName, attributeName, value) -> {
                // Only permit safe rel token combinations
                String lower = value.toLowerCase(java.util.Locale.ROOT).trim();
                if (lower.equals("noopener")
                    || lower.equals("noreferrer")
                    || lower.equals("nofollow")
                    || lower.equals("noopener noreferrer")
                    || lower.equals("nofollow noopener noreferrer")) {
                  return value;
                }
                return null;
              })
          .onElements("a")
          // Images — only http/https or safe raster data URIs (no SVG which can carry XSS)
          .allowElements("img")
          .allowAttributes("src")
          .matching(
              (elementName, attributeName, value) -> {
                if (value.startsWith("http://")
                    || value.startsWith("https://")
                    || value.startsWith("data:image/png;")
                    || value.startsWith("data:image/jpeg;")
                    || value.startsWith("data:image/gif;")
                    || value.startsWith("data:image/webp;")) {
                  return value;
                }
                return null;
              })
          .onElements("img")
          .allowAttributes("alt", "title", "width", "height")
          .onElements("img")
          // Common safe attributes
          .allowAttributes("class", "id", "data-id", "data-highlighted", "data-testid")
          .globally()
          // Entity mention attributes on anchor tags (hashtag/mention nodes in BlockEditor)
          .allowAttributes("data-type", "data-label", "data-fqn", "data-entitytype")
          .onElements("a")
          // File attachment and callout node attributes (BlockEditor div-based nodes)
          // Note: data-temp-file is intentionally excluded — it holds transient upload state
          .allowAttributes(
              "data-type",
              "data-filename",
              "data-filesize",
              "data-mimetype",
              "data-uploading",
              "data-upload-progress",
              "data-is-image",
              "data-alt",
              "data-callouttype",
              "data-question")
          .onElements("div")
          // Article blocks: how strict a rule is, and what a live catalog block shows
          .allowAttributes("data-level")
          .matching(false, "must", "should", "never")
          .onElements("div")
          .allowAttributes("data-kind")
          .matching(false, "table", "metric", "term", "lineage", "quality")
          .onElements("div")
          .allowAttributes("data-asset-type")
          .matching(false, CatalogItems.ASSET_TYPES)
          .onElements("div")
          // To-do lists, which are plain bullets without these
          .allowAttributes("data-type")
          .matching(false, "taskList")
          .onElements("ul")
          .allowAttributes("data-type")
          .matching(false, "taskItem")
          .onElements("li")
          .allowAttributes("data-checked")
          .matching(false, "true", "false")
          .onElements("li")
          .allowAttributes("data-url")
          .matching(
              (elementName, attributeName, value) -> {
                if (value.startsWith("http://")
                    || value.startsWith("https://")
                    || value.startsWith("/")) {
                  return value;
                }
                return null;
              })
          .onElements("div")
          .allowAttributes("align")
          .onElements("td", "th", "tr", "table")
          .allowAttributes("colspan", "rowspan")
          .onElements("td", "th")
          // Details/summary for collapsible sections
          .allowElements("details", "summary")
          // Definition lists
          .allowElements("dl", "dt", "dd")
          // Math equation node (BlockEditor MathEquation extension)
          .allowElements("block-math-equation")
          .allowAttributes("math_equation")
          .onElements("block-math-equation")
          .allowAttributes("isediting")
          .matching(
              (elementName, attributeName, value) -> {
                if ("true".equals(value) || "false".equals(value)) {
                  return value;
                }
                return null;
              })
          .onElements("block-math-equation")
          .toFactory();

  private static final Pattern ENTITY_LINK_PATTERN = Pattern.compile("<#E::[^<>]+>");

  private static final String ENTITY_LINK_PLACEHOLDER_PREFIX = "__OM_ENTITY_LINK_";
  private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

  private DescriptionSanitizer() {}

  /**
   * Sanitizes a markdown/HTML description string by removing dangerous elements (script, iframe,
   * event handlers like onerror/onclick) while preserving safe markdown-generated HTML.
   *
   * <p>Entity-link tokens ({@code <#E::...>}) are preserved via placeholder replacement before
   * sanitization and restored afterward, since the OWASP sanitizer would otherwise strip them as
   * unknown HTML tags.
   *
   * @param description the raw description from user input
   * @return sanitized description safe for storage and rendering, or null if input is null
   */
  public static String sanitize(String description) {
    return sanitizeWith(MARKDOWN_POLICY, description);
  }

  /**
   * Sanitizes with a caller-supplied policy, preserving entity-link tokens exactly as {@link
   * #sanitize(String)} does.
   *
   * <p>Exists so consumers that need a different trade-off can reuse the token-preservation step
   * instead of copying it. The AI-context renderer is one: it strips markup a model cannot read
   * (inline images, CSS classes) that the storage policy here must keep for the browser.
   *
   * @param policy the element/attribute policy to apply
   * @param description the raw description from user input
   * @return the sanitized description, or null if input is null
   */
  public static String sanitizeWith(PolicyFactory policy, String description) {
    if (description == null) {
      return null;
    }
    // A per-call nonce so a description cannot carry a literal placeholder that the restore would
    // expand, and the restore happens in one pass only where the placeholder is element text, so a
    // placeholder the sanitizer moved into a tag or attribute is left inert
    // (ADR:2026-11-03-input-parsing-is-bounded).
    String token = ENTITY_LINK_PLACEHOLDER_PREFIX + Long.toHexString(RANDOM.nextLong()) + "_";
    Matcher matcher = ENTITY_LINK_PATTERN.matcher(description);
    List<String> entityLinks = new ArrayList<>();
    StringBuilder replaced = new StringBuilder();
    while (matcher.find()) {
      entityLinks.add(matcher.group());
      matcher.appendReplacement(
          replaced, Matcher.quoteReplacement(token + entityLinks.size() + "__"));
    }
    matcher.appendTail(replaced);

    String toSanitize = replaced.toString();
    String sanitized = toSanitize.contains("<") ? policy.sanitize(toSanitize) : toSanitize;

    return restoreEntityLinksInTextPositions(sanitized, token, entityLinks);
  }

  /**
   * Puts each entity-link token back where its placeholder is element text, in a single pass. A
   * placeholder inside a tag ({@code <...>}) is left as the inert placeholder, so a restored token
   * can never land in an attribute. The sanitizer escapes any text {@code <}/{@code >} to entities,
   * so the only unescaped angle brackets delimit tags.
   */
  private static String restoreEntityLinksInTextPositions(
      String sanitized, String token, List<String> entityLinks) {
    if (entityLinks.isEmpty()) {
      return sanitized;
    }
    StringBuilder out = new StringBuilder(sanitized.length());
    boolean inTag = false;
    int i = 0;
    while (i < sanitized.length()) {
      char c = sanitized.charAt(i);
      if (c == '<') {
        inTag = true;
      } else if (c == '>') {
        inTag = false;
      } else if (!inTag && c == '_' && sanitized.startsWith(token, i)) {
        int numberStart = i + token.length();
        int numberEnd = sanitized.indexOf("__", numberStart);
        if (numberEnd > numberStart) {
          Integer index = parseIndex(sanitized.substring(numberStart, numberEnd));
          if (index != null && index >= 1 && index <= entityLinks.size()) {
            out.append(entityLinks.get(index - 1));
            i = numberEnd + 2;
            continue;
          }
        }
      }
      out.append(c);
      i++;
    }
    return out.toString();
  }

  private static Integer parseIndex(String digits) {
    if (digits.isEmpty() || digits.length() > 7) {
      return null;
    }
    for (int i = 0; i < digits.length(); i++) {
      if (!Character.isDigit(digits.charAt(i))) {
        return null;
      }
    }
    return Integer.parseInt(digits);
  }
}
