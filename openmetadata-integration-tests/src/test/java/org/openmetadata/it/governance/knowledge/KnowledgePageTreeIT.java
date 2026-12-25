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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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

/**
 * The knowledge page tree, one level at a time. A folder is a page that only holds other pages.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class KnowledgePageTreeIT {

  private static final String PAGES = "v1/contextCenter/pages";
  private static final String TREE_LEVEL = PAGES + "/search/hierarchy";
  private static final String LEVEL_SIZE = "limit=1000";
  private static final String LIST_SIZE = "limit=10000";
  private static final String SORTED = "&sortBy=updatedAt&sortOrder=desc";
  private static final String PARENT_FIELD = "parent";
  private static final Duration INDEXED_WITHIN = Duration.ofSeconds(60);
  private static final Duration INDEX_POLL = Duration.ofSeconds(1);
  private static final int BAD_REQUEST = 400;

  @Test
  void aLevelCountsItsDirectChildren(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page folder = admin.create(PAGES, folder(ns.prefix("policies")), Page.class);
    Page parent =
        admin.create(
            PAGES,
            article(ns.prefix("policy")).withParent(folder.getEntityReference()),
            Page.class);
    Page child =
        admin.create(
            PAGES,
            article(ns.prefix("exceptions")).withParent(parent.getEntityReference()),
            Page.class);
    admin.create(
        PAGES,
        article(ns.prefix("exceptionLog")).withParent(child.getEntityReference()),
        Page.class);

    await("page " + parent.getId() + " reports one direct child")
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertEquals(
                    Map.of(parent.getId(), 1), childCountsOf(level(admin, parentQuery(folder)))));
  }

  @Test
  void aFolderHoldsArticlesAndOtherFolders(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page folder = admin.create(PAGES, folder(ns.prefix("policies")), Page.class);
    Page nestedFolder =
        admin.create(
            PAGES,
            folder(ns.prefix("archive")).withParent(folder.getEntityReference()),
            Page.class);
    Page articleInFolder =
        admin.create(
            PAGES,
            article(ns.prefix("refunds")).withParent(folder.getEntityReference()),
            Page.class);

    await("folder " + folder.getId() + " lists its two pages")
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertEquals(
                    Map.of(
                        nestedFolder.getId(), PageType.FOLDER,
                        articleInFolder.getId(), PageType.ARTICLE),
                    pageTypesOf(level(admin, parentQuery(folder)))));
  }

  @Test
  void anArticlePlacedByItsFoldersIdAloneNamesTheFolder(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page folder = admin.create(PAGES, folder(ns.prefix("policies")), Page.class);
    EntityReference idAlone = new EntityReference().withId(folder.getId()).withType("page");
    Page article =
        admin.create(PAGES, article(ns.prefix("refunds")).withParent(idAlone), Page.class);

    await("search names the folder of article " + article.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertEquals(
                    folder.getName(), indexedParent(admin, article).path("name").asText()));
  }

  @Test
  void aFolderIsRefusedUnderAnArticle(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = admin.create(PAGES, article(ns.prefix("runbook")), Page.class);

    try (Response response =
        admin.rawPost(PAGES, folder(ns.prefix("steps")).withParent(article.getEntityReference()))) {
      assertEquals(BAD_REQUEST, response.getStatus(), response.readEntity(String.class));
    }
  }

  @Test
  void aFolderCannotBeMovedUnderAnArticle(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = admin.create(PAGES, article(ns.prefix("runbook")), Page.class);
    Page folder = admin.create(PAGES, folder(ns.prefix("steps")), Page.class);
    Page stored = admin.getById(PAGES, folder.getId(), PARENT_FIELD, Page.class);
    String original = JsonUtils.pojoToJson(stored);
    Page moved = JsonUtils.readValue(original, Page.class).withParent(article.getEntityReference());

    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class,
            () -> admin.patch(PAGES, folder.getId(), original, moved, Page.class));

    assertEquals(BAD_REQUEST, refused.getStatusCode(), refused.getMessage());
  }

  @Test
  void aPageCannotBeMovedUnderItselfOrWhatItHolds(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page guide = admin.create(PAGES, article(ns.prefix("guide")), Page.class);
    Page chapter =
        admin.create(
            PAGES,
            article(ns.prefix("chapter")).withParent(guide.getEntityReference()),
            Page.class);
    Page section =
        admin.create(
            PAGES,
            article(ns.prefix("section")).withParent(chapter.getEntityReference()),
            Page.class);
    String original =
        JsonUtils.pojoToJson(admin.getById(PAGES, guide.getId(), PARENT_FIELD, Page.class));

    for (Page target : List.of(guide, chapter, section)) {
      Page moved =
          JsonUtils.readValue(original, Page.class).withParent(target.getEntityReference());
      HttpResponseException refused =
          assertThrows(
              HttpResponseException.class,
              () -> admin.patch(PAGES, guide.getId(), original, moved, Page.class));
      assertEquals(BAD_REQUEST, refused.getStatusCode(), refused.getMessage());
    }

    assertNull(admin.getById(PAGES, guide.getId(), PARENT_FIELD, Page.class).getParent());
  }

  @Test
  void aPlainListLeavesOutFolders(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page folder = admin.create(PAGES, folder(ns.prefix("policies")), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds")), Page.class);
    Set<UUID> created = Set.of(folder.getId(), article.getId());

    assertEquals(Set.of(article.getId()), listedIds(admin, "", created));
    assertEquals(Set.of(folder.getId()), listedIds(admin, "&pageType=Folder", created));
  }

  @Test
  void aSortedListLeavesOutFolders(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page folder = admin.create(PAGES, folder(ns.prefix("policies")), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds")), Page.class);
    Set<UUID> created = Set.of(folder.getId(), article.getId());

    await("the search index holds folder " + folder.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertEquals(
                    Set.of(folder.getId()),
                    listedIds(admin, SORTED + "&pageType=Folder", created)));
    await("the sorted list holds only article " + article.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () -> assertEquals(Set.of(article.getId()), listedIds(admin, SORTED, created)));
  }

  private CreatePage article(String name) {
    return new CreatePage().withName(name).withPageType(PageType.ARTICLE).withPage(new Article());
  }

  private CreatePage folder(String name) {
    return new CreatePage()
        .withName(name)
        .withPageType(PageType.FOLDER)
        .withPage(new HashMap<String, Object>());
  }

  private String parentQuery(Page parent) {
    return "parent=" + URLEncoder.encode(parent.getFullyQualifiedName(), StandardCharsets.UTF_8);
  }

  private List<PageHierarchy> level(RestClient rest, String query) {
    try (Response response = rest.rawGet(TREE_LEVEL + "?" + LEVEL_SIZE + "&" + query)) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      return JsonUtils.readValue(body, new TypeReference<ResultList<PageHierarchy>>() {}).getData();
    }
  }

  private JsonNode indexedParent(RestClient rest, Page page) {
    String query = "id.keyword:" + page.getId();
    try (Response response = rest.rawGet("v1/search/query?index=page&q=" + query)) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      return JsonUtils.readTree(body).at("/hits/hits/0/_source/parent");
    }
  }

  private Set<UUID> listedIds(RestClient rest, String query, Set<UUID> created) {
    try (Response response = rest.rawGet(PAGES + "?" + LIST_SIZE + query)) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      return JsonUtils.readValue(body, new TypeReference<ResultList<Page>>() {}).getData().stream()
          .map(Page::getId)
          .filter(created::contains)
          .collect(Collectors.toSet());
    }
  }

  private Map<UUID, Integer> childCountsOf(List<PageHierarchy> level) {
    return level.stream()
        .collect(Collectors.toMap(PageHierarchy::getId, PageHierarchy::getChildrenCount));
  }

  private Map<UUID, PageType> pageTypesOf(List<PageHierarchy> level) {
    return level.stream()
        .collect(Collectors.toMap(PageHierarchy::getId, PageHierarchy::getPageType));
  }
}
