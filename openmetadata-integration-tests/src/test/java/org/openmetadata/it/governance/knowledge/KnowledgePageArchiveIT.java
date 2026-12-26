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

package org.openmetadata.it.governance.knowledge;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.ws.rs.core.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageHierarchy;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.sdk.test.util.TestNamespaceExtension;

/** Archiving an article with everything under it, and bringing it back. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class KnowledgePageArchiveIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String TREE_LEVEL = PAGES + "/search/hierarchy?limit=1000&parent=";
  private static final Duration INDEXED_WITHIN = Duration.ofSeconds(60);
  private static final Duration INDEX_POLL = Duration.ofSeconds(1);
  private static final String ARCHIVE = "&hardDelete=false";
  private static final String DELETE = "&hardDelete=true";
  private static final int OK = 200;
  private static final int BAD_REQUEST = 400;
  private static final int NOT_FOUND = 404;

  private final RestClient admin = RestClient.admin();
  private Page guide;
  private Page chapter;
  private Page section;

  @BeforeEach
  void createAnArticleWithTwoLevelsUnderIt(TestNamespace ns) throws Exception {
    guide = admin.create(PAGES, article(ns.prefix("guide")), Page.class);
    chapter =
        admin.create(
            PAGES,
            article(ns.prefix("chapter")).withParent(guide.getEntityReference()),
            Page.class);
    section =
        admin.create(
            PAGES,
            article(ns.prefix("section")).withParent(chapter.getEntityReference()),
            Page.class);
    awaitInSearch(Set.of(guide.getId(), chapter.getId(), section.getId()));
  }

  @Test
  void archivingTakesTheWholeSubtreeOutOfListsAndSearch() {
    archive(guide);

    assertEquals(Set.of(), listed(""));
    assertEquals(
        Set.of(guide.getId(), chapter.getId(), section.getId()), listed("&include=deleted"));
    awaitInSearch(Set.of());
  }

  @Test
  void anArchivedSubArticleLeavesTheTreeAndItsParentsCount() {
    archive(section);

    await("the tree shows nothing under " + chapter.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () -> {
              assertEquals(Map.of(chapter.getId(), 0), childCountsUnder(guide));
              assertEquals(Map.of(), childCountsUnder(chapter));
            });
  }

  @Test
  void restoringBringsBackTheWholeSubtreeWhereItWas() throws Exception {
    archive(guide);
    awaitInSearch(Set.of());

    Page restored = admin.restore(PAGES, guide.getId(), Page.class);

    assertEquals(false, restored.getDeleted());
    assertEquals(
        chapter.getId(),
        admin.getById(PAGES, section.getId(), "parent", Page.class).getParent().getId());
    awaitInSearch(Set.of(guide.getId(), chapter.getId(), section.getId()));
  }

  @Test
  void anArchivedArticleIsStillReadWhenAskedForButNotByAgents() {
    archive(guide);

    assertEquals(OK, statusOf(PAGES + "/" + chapter.getId() + "?fields=parent&include=all"));
    assertEquals(
        NOT_FOUND,
        statusOf(
            admin.withHeader("Accept", "text/markdown"),
            PAGES + "/" + chapter.getId() + "/markdown"));
  }

  @Test
  void anArticleCannotBeCreatedInOrMovedIntoAnArchivedOne(TestNamespace ns) throws Exception {
    Page loose = admin.create(PAGES, article(ns.prefix("loose")), Page.class);
    archive(guide);
    CreatePage inside =
        article(ns.prefix("inside"))
            .withParent(new EntityReference().withId(guide.getId()).withType("page"));

    assertRefused(() -> admin.create(PAGES, inside, Page.class));
    assertRefused(() -> move(loose, guide));
  }

  @Test
  void aSubArticleIsRestoredOnlyWithTheArticleItIsIn() {
    archive(guide);

    assertRefused(() -> admin.restore(PAGES, section.getId(), Page.class));

    assertEquals(
        Set.of(guide.getId(), chapter.getId(), section.getId()), listed("&include=deleted"));
  }

  @Test
  void savingAnArchivedSubArticleDoesNotRestoreItOnItsOwn() {
    archive(guide);
    CreatePage again = article(section.getName()).withParent(chapter.getEntityReference());

    assertRefused(() -> admin.update(PAGES, again, Page.class));

    assertEquals(
        Set.of(guide.getId(), chapter.getId(), section.getId()), listed("&include=deleted"));
  }

  @Test
  void aDeleteThatDoesNotSayStaysPermanent() {
    delete(section, "");

    assertEquals(NOT_FOUND, statusOf(PAGES + "/" + section.getId() + "?include=all"));
  }

  @Test
  void anArticleIsStillEditedWhenTheOneItWasMovedOutOfIsArchived() throws Exception {
    move(section, guide);
    delete(chapter, ARCHIVE);

    assertRenamed(section, guide);
  }

  @Test
  void anArticleIsStillEditedWhenTheOneItWasMovedOutOfIsDeleted() throws Exception {
    move(section, guide);
    delete(chapter, DELETE);

    assertRenamed(section, guide);
  }

  private void assertRenamed(Page page, Page parent) throws Exception {
    String original =
        JsonUtils.pojoToJson(admin.getById(PAGES, page.getId(), "parent", Page.class));
    Page renamed = JsonUtils.readValue(original, Page.class).withDisplayName("Refunds");

    admin.patch(PAGES, page.getId(), original, renamed, Page.class);

    Page stored = admin.getById(PAGES, page.getId(), "parent", Page.class);
    assertEquals("Refunds", stored.getDisplayName());
    assertEquals(parent.getId(), stored.getParent().getId());
  }

  private static CreatePage article(String name) {
    return new CreatePage()
        .withName(name)
        .withDescription("<p>Words agents read</p>")
        .withPageType(PageType.ARTICLE)
        .withPage(new Article());
  }

  private void move(Page page, Page into) throws Exception {
    String original =
        JsonUtils.pojoToJson(admin.getById(PAGES, page.getId(), "parent", Page.class));
    Page moved = JsonUtils.readValue(original, Page.class).withParent(into.getEntityReference());
    admin.patch(PAGES, page.getId(), original, moved, Page.class);
  }

  private static void assertRefused(Executable request) {
    HttpResponseException refused = assertThrows(HttpResponseException.class, request);
    assertEquals(BAD_REQUEST, refused.getStatusCode(), refused.getMessage());
  }

  private void archive(Page page) {
    delete(page, ARCHIVE);
  }

  private void delete(Page page, String options) {
    try (Response response =
        admin.rawDelete(PAGES + "/" + page.getId() + "?recursive=true" + options)) {
      assertEquals(OK, response.getStatus(), response.readEntity(String.class));
    }
  }

  private int statusOf(String path) {
    return statusOf(admin, path);
  }

  private static int statusOf(RestClient reader, String path) {
    try (Response response = reader.rawGet(path)) {
      return response.getStatus();
    }
  }

  private void awaitInSearch(Set<UUID> expected) {
    await("search finds " + expected.size() + " of the articles under " + guide.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(() -> assertEquals(expected, listed("&sortBy=updatedAt&sortOrder=desc")));
  }

  private Set<UUID> listed(String options) {
    Set<UUID> created = Set.of(guide.getId(), chapter.getId(), section.getId());
    List<Page> pages = read(PAGES + "?limit=10000" + options, new TypeReference<>() {});
    return pages.stream().map(Page::getId).filter(created::contains).collect(Collectors.toSet());
  }

  private Map<UUID, Integer> childCountsUnder(Page parent) {
    String fqn = URLEncoder.encode(parent.getFullyQualifiedName(), StandardCharsets.UTF_8);
    List<PageHierarchy> level = read(TREE_LEVEL + fqn, new TypeReference<>() {});
    return level.stream()
        .collect(Collectors.toMap(PageHierarchy::getId, PageHierarchy::getChildrenCount));
  }

  private <T> List<T> read(String path, TypeReference<ResultList<T>> type) {
    try (Response response = admin.rawGet(path)) {
      String body = response.readEntity(String.class);
      assertEquals(OK, response.getStatus(), body);
      return JsonUtils.readValue(body, type).getData();
    }
  }
}
