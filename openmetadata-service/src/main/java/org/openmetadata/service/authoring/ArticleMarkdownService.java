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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jsoup.nodes.Element;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.ViewPermissionFilter;

/** An article as agents read it: its published text, without drafts, comments or suggestions. */
public record ArticleMarkdownService(ViewPermissionFilter filter) {
  /**
   * Text that YAML reads as it is without quotes, in a list too. A number, or a word such as {@code
   * no} or {@code null}, would be read as a value.
   */
  private static final Pattern PLAIN =
      Pattern.compile(
          "(?!(?:true|false|yes|no|on|off|y|n|null)$)[a-z_(][\\w ()./&'-]*",
          Pattern.CASE_INSENSITIVE);

  /** {@code article} holds only the owners and data assets the reader may see. */
  public String write(SecurityContext reader, Page article) {
    String text = nullOrEmpty(article.getDescription()) ? "" : article.getDescription();
    String body = ArticleMarkdown.isMarkdown(text) ? text : fromHtml(reader, text);
    return frontMatter(article) + body;
  }

  /**
   * The text for an agent's context, still encoded as it is stored. Its rules, notes for agents,
   * verified queries and live items are written out, with the names the reader may see.
   */
  public String forAgents(SecurityContext reader, String text) {
    return ArticleBlocks.writeOut(
        text, article -> CatalogItemNames.visibleTo(reader, filter, article)::nameOf);
  }

  private String fromHtml(SecurityContext reader, String html) {
    Element content = ArticleMarkdown.parse(html);
    return ArticleMarkdown.write(
        content, CatalogItemNames.visibleTo(reader, filter, content)::nameOf);
  }

  private static String frontMatter(Page article) {
    String title =
        nullOrEmpty(article.getDisplayName()) ? article.getName() : article.getDisplayName();
    return String.join(
        "\n",
        "---",
        "title: " + value(title),
        "status: " + status(article).value().toLowerCase(Locale.ROOT),
        "version: " + String.format(Locale.ROOT, "%.1f", article.getVersion()),
        "owner: " + owners(listOrEmpty(article.getOwners())),
        "assets: [" + assets(listOrEmpty(article.getRelatedEntities())) + "]",
        "---",
        "",
        "");
  }

  /** Published text that no workflow or person gave a status reads as approved, as on its page. */
  private static EntityStatus status(Page article) {
    EntityStatus status = article.getEntityStatus();
    return status == null || status == EntityStatus.UNPROCESSED ? EntityStatus.APPROVED : status;
  }

  private static String owners(List<EntityReference> owners) {
    String names =
        owners.stream()
            .map(
                owner ->
                    nullOrEmpty(owner.getDisplayName()) ? owner.getName() : owner.getDisplayName())
            .collect(Collectors.joining(", "));
    return names.isEmpty() ? "" : value(names);
  }

  /** An article about nothing is linked to the organization, a team, which is no data asset. */
  private static String assets(List<EntityReference> assets) {
    return assets.stream()
        .filter(asset -> !Entity.TEAM.equals(asset.getType()))
        .map(EntityReference::getFullyQualifiedName)
        .map(ArticleMarkdownService::value)
        .collect(Collectors.joining(", "));
  }

  private static String value(String text) {
    return PLAIN.matcher(text).matches() ? text : JsonUtils.pojoToJson(text);
  }
}
