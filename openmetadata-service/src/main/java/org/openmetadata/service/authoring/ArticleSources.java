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

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;

/** Finds the tables, metrics and glossary terms that a description of an article is about. */
@Slf4j
public record ArticleSources(ViewPermissionFilter filter) {
  private static final Map<String, String> KINDS =
      Map.of(Entity.TABLE, "table", Entity.METRIC, "metric", Entity.GLOSSARY_TERM, "term");
  private static final String INDEX = "all";
  private static final String NAME = "name";
  private static final String FQN = "fullyQualifiedName";
  private static final String DISPLAY_NAME = "displayName";
  private static final String DESCRIPTION = "description";
  private static final String ENTITY_TYPE = "entityType";
  private static final Pattern NOT_A_WORD = Pattern.compile("[^\\p{L}\\p{N}_]+");
  private static final int SHORTEST_WORD = 3;
  // Every word is matched against every search field, and the engine limits how many clauses it
  // runs
  private static final int MAX_WORDS = 12;
  private static final int MAX_SOURCES = 12;
  private static final int MAX_DESCRIPTION_LENGTH = 1_000;

  /** Only items {@code reader} may view, and of metrics and terms only approved ones. */
  public List<ArticleSource> about(String brief, SecurityContext reader) {
    List<ArticleSource> found = List.of();
    String words = words(brief);
    if (!words.isEmpty()) {
      try {
        found = visible(reader, search(words, reader));
      } catch (IOException | SearchException unavailable) {
        LOG.warn("An article is drafted without sources: {}", unavailable.getMessage());
      }
    }
    return found;
  }

  static String words(String brief) {
    return Arrays.stream(NOT_A_WORD.split(brief))
        .filter(word -> word.length() >= SHORTEST_WORD)
        .distinct()
        .limit(MAX_WORDS)
        .collect(Collectors.joining(" "));
  }

  private static List<ArticleSource> search(String words, SecurityContext reader)
      throws IOException {
    SearchRepository repository = Entity.getSearchRepository();
    SearchRequest request =
        new SearchRequest()
            .withQuery(words)
            .withQueryFilter(approvedItems())
            .withIndex(repository.getIndexOrAliasName(INDEX))
            .withFrom(0)
            .withSize(MAX_SOURCES)
            .withFetchSource(true)
            .withTrackTotalHits(false)
            .withSortFieldParam("_score")
            .withSortOrder("desc")
            .withDeleted(false)
            .withIncludeSourceFields(
                List.of("id", NAME, FQN, DISPLAY_NAME, DESCRIPTION, ENTITY_TYPE));
    var response = repository.search(request, DefaultAuthorizer.getSubjectContext(reader));
    return read((String) response.getEntity());
  }

  private static String approvedItems() {
    Map<String, Object> tables = Map.of("term", Map.of(ENTITY_TYPE, Entity.TABLE));
    Map<String, Object> definitions =
        Map.of("terms", Map.of(ENTITY_TYPE, List.of(Entity.METRIC, Entity.GLOSSARY_TERM)));
    Map<String, Object> approved =
        Map.of("term", Map.of("entityStatus", EntityStatus.APPROVED.value()));
    Map<String, Object> approvedDefinitions =
        Map.of("bool", Map.of("filter", List.of(definitions, approved)));
    return JsonUtils.pojoToJson(
        Map.of(
            "query",
            Map.of(
                "bool",
                Map.of(
                    "should", List.of(tables, approvedDefinitions), "minimum_should_match", 1))));
  }

  private static List<ArticleSource> read(String response) {
    JsonNode hits = JsonUtils.readTree(response).path("hits").path("hits");
    return StreamSupport.stream(hits.spliterator(), false)
        .map(hit -> source(hit.path("_source")))
        .toList();
  }

  private static ArticleSource source(JsonNode item) {
    String type = item.path(ENTITY_TYPE).asText();
    String fqn = item.path(FQN).asText();
    String name = item.path(NAME).asText();
    String description = item.path(DESCRIPTION).asText("");
    EntityReference reference =
        new EntityReference()
            .withId(UUID.fromString(item.path("id").asText()))
            .withType(type)
            .withName(name)
            .withFullyQualifiedName(fqn);
    return new ArticleSource(
        KINDS.get(type),
        fqn,
        item.path(DISPLAY_NAME).asText(name),
        description.substring(0, Math.min(description.length(), MAX_DESCRIPTION_LENGTH)),
        reference);
  }

  private List<ArticleSource> visible(SecurityContext reader, List<ArticleSource> found) {
    Set<UUID> ids = filter.viewableIds(reader, found.stream().map(ArticleSource::item).toList());
    return found.stream().filter(source -> ids.contains(source.item().getId())).toList();
  }
}
