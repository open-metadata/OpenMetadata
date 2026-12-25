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
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageHierarchy;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.sdk.test.util.TestNamespaceExtension;

/**
 * The knowledge page tree, one level at a time: a level can be narrowed to one domain or to the
 * pages with none, and a folder is a page that only holds other pages.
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
  void aDomainLevelListsOnlyThatDomainsTopLevelPages(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns.prefix("finance"));
    Domain retail = createDomain(ns.prefix("retail"));
    Page financeArticle = admin.create(PAGES, article(ns.prefix("close"), finance), Page.class);
    Page financeSubArticle =
        admin.create(
            PAGES,
            article(ns.prefix("closeSteps"), finance)
                .withParent(financeArticle.getEntityReference()),
            Page.class);
    Page retailArticle = admin.create(PAGES, article(ns.prefix("returns"), retail), Page.class);
    Page noDomainArticle = admin.create(PAGES, article(ns.prefix("glossary"), null), Page.class);
    Set<UUID> created =
        Set.of(
            financeArticle.getId(),
            financeSubArticle.getId(),
            retailArticle.getId(),
            noDomainArticle.getId());

    await("the retail level lists page " + retailArticle.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertEquals(
                    Set.of(retailArticle.getId()),
                    createdIdsIn(level(admin, domainQuery(retail)), created)));
    assertEquals(
        Set.of(financeArticle.getId()), createdIdsIn(level(admin, domainQuery(finance)), created));
  }

  @Test
  void aLevelWithoutDomainListsOnlyPagesThatHaveNone(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns.prefix("finance"));
    Page financeArticle = admin.create(PAGES, article(ns.prefix("close"), finance), Page.class);
    Page noDomainArticle = admin.create(PAGES, article(ns.prefix("glossary"), null), Page.class);
    Set<UUID> created = Set.of(financeArticle.getId(), noDomainArticle.getId());

    await("the finance level lists page " + financeArticle.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertEquals(
                    Set.of(financeArticle.getId()),
                    createdIdsIn(level(admin, domainQuery(finance)), created)));
    assertEquals(
        Set.of(noDomainArticle.getId()), createdIdsIn(level(admin, "withoutDomain=true"), created));
  }

  @Test
  void aLevelCountsItsDirectChildren(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns.prefix("finance"));
    Page parent = admin.create(PAGES, article(ns.prefix("policy"), finance), Page.class);
    Page child =
        admin.create(
            PAGES,
            article(ns.prefix("exceptions"), finance).withParent(parent.getEntityReference()),
            Page.class);
    admin.create(
        PAGES,
        article(ns.prefix("exceptionLog"), finance).withParent(child.getEntityReference()),
        Page.class);

    await("page " + parent.getId() + " reports one direct child")
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertEquals(
                    Map.of(parent.getId(), 1),
                    childCountsOf(level(admin, domainQuery(finance)), Set.of(parent.getId()))));
  }

  @Test
  void aLevelCannotAskForADomainAndForNoDomainAtOnce() {
    try (Response response =
        RestClient.admin().rawGet(TREE_LEVEL + "?domain=Finance&withoutDomain=true")) {
      assertEquals(BAD_REQUEST, response.getStatus(), response.readEntity(String.class));
    }
  }

  @Test
  void aFolderHoldsArticlesAndOtherFolders(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns.prefix("finance"));
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), finance), Page.class);
    Page nestedFolder =
        admin.create(
            PAGES,
            folder(ns.prefix("archive"), finance).withParent(folder.getEntityReference()),
            Page.class);
    Page articleInFolder =
        admin.create(
            PAGES,
            article(ns.prefix("refunds"), finance).withParent(folder.getEntityReference()),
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
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), null), Page.class);
    EntityReference idAlone = new EntityReference().withId(folder.getId()).withType("page");
    Page article =
        admin.create(PAGES, article(ns.prefix("refunds"), null).withParent(idAlone), Page.class);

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
    Page article = admin.create(PAGES, article(ns.prefix("runbook"), null), Page.class);

    try (Response response =
        admin.rawPost(
            PAGES, folder(ns.prefix("steps"), null).withParent(article.getEntityReference()))) {
      assertEquals(BAD_REQUEST, response.getStatus(), response.readEntity(String.class));
    }
  }

  @Test
  void aFolderCannotBeMovedUnderAnArticle(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = admin.create(PAGES, article(ns.prefix("runbook"), null), Page.class);
    Page folder = admin.create(PAGES, folder(ns.prefix("steps"), null), Page.class);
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
  void aPlainListLeavesOutFolders(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), null), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds"), null), Page.class);
    Set<UUID> created = Set.of(folder.getId(), article.getId());

    assertEquals(Set.of(article.getId()), listedIds(admin, "", created));
    assertEquals(Set.of(folder.getId()), listedIds(admin, "&pageType=Folder", created));
  }

  @Test
  void aSortedListLeavesOutFolders(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), null), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds"), null), Page.class);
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

  private Domain createDomain(String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Knowledge page tree test domain"));
  }

  private CreatePage article(String name, Domain domain) {
    return page(name, domain).withPageType(PageType.ARTICLE).withPage(new Article());
  }

  private CreatePage folder(String name, Domain domain) {
    return page(name, domain).withPageType(PageType.FOLDER).withPage(new HashMap<String, Object>());
  }

  private CreatePage page(String name, Domain domain) {
    return new CreatePage()
        .withName(name)
        .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName()));
  }

  private String domainQuery(Domain domain) {
    return "domain=" + URLEncoder.encode(domain.getFullyQualifiedName(), StandardCharsets.UTF_8);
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

  private Set<UUID> createdIdsIn(List<PageHierarchy> level, Set<UUID> created) {
    return level.stream()
        .map(PageHierarchy::getId)
        .filter(created::contains)
        .collect(Collectors.toSet());
  }

  private Map<UUID, Integer> childCountsOf(List<PageHierarchy> level, Set<UUID> pageIds) {
    return level.stream()
        .filter(node -> pageIds.contains(node.getId()))
        .collect(Collectors.toMap(PageHierarchy::getId, PageHierarchy::getChildrenCount));
  }

  private Map<UUID, PageType> pageTypesOf(List<PageHierarchy> level) {
    return level.stream()
        .collect(Collectors.toMap(PageHierarchy::getId, PageHierarchy::getPageType));
  }
}
