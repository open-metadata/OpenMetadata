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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.feed.CreateConversation;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageHierarchy;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.sdk.test.util.TestNamespaceExtension;

/**
 * An article is in the domain of the folder or article that holds it, so domain access covers it
 * the way it covers its parent. One with no domain stays open to everyone.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class KnowledgePageDomainIT {

  private static final String PAGES = "v1/contextCenter/pages";
  private static final String TOP_LEVEL = PAGES + "/search/hierarchy?limit=1000";
  private static final Duration INDEXED_WITHIN = Duration.ofSeconds(60);
  private static final Duration INDEX_POLL = Duration.ofSeconds(1);
  private static final Duration SYNCED_WITHIN = Duration.ofSeconds(30);
  private static final Duration SYNC_POLL = Duration.ofMillis(500);
  private static final String GROUPED_BY_FOLDER =
      "v1/search/aggregate?index=page&field=parent.displayName.keyword";
  private static final int OK = 200;
  private static final int FORBIDDEN = 403;

  @Test
  void aNewSubArticleTakesItsParentsDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), finance), Page.class);

    Page article = admin.create(PAGES, article(ns.prefix("refunds"), folder), Page.class);

    assertEquals(Set.of(finance.getId()), domainIds(admin, article));
  }

  @Test
  void anArticleCannotBeAddedToAnotherDomainsFolder(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page ownFolder = admin.create(PAGES, folder(ns.prefix("own"), finance), Page.class);
    Page otherFolder = admin.create(PAGES, folder(ns.prefix("other"), retail), Page.class);
    RestClient member = domainOnlyUser(ns, "member", List.of(finance));

    Page allowed = member.create(PAGES, article(ns.prefix("allowed"), ownFolder), Page.class);
    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class,
            () -> member.create(PAGES, article(ns.prefix("refused"), otherFolder), Page.class));

    assertEquals(Set.of(finance.getId()), domainIds(admin, allowed));
    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
  }

  @Test
  void aMovedArticleTakesItsSubArticlesIntoTheNewDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page from = admin.create(PAGES, folder(ns.prefix("from"), finance), Page.class);
    Page to = admin.create(PAGES, folder(ns.prefix("to"), retail), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds"), from), Page.class);
    Page child = admin.create(PAGES, article(ns.prefix("steps"), article), Page.class);
    Page grandchild = admin.create(PAGES, article(ns.prefix("detail"), child), Page.class);

    move(admin, article, to);

    assertEquals(Set.of(retail.getId()), domainIds(admin, article));
    assertEquals(Set.of(retail.getId()), domainIds(admin, child));
    assertEquals(Set.of(retail.getId()), domainIds(admin, grandchild));
  }

  @Test
  void whatIsAboutASubArticleFollowsItIntoTheNewDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain retail = createDomain(ns, "retail");
    Page folder =
        admin.create(PAGES, folder(ns.prefix("from"), createDomain(ns, "finance")), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds"), folder), Page.class);
    String comment =
        "v1/conversations/"
            + admin
                .create(
                    "v1/conversations",
                    new CreateConversation()
                        .withAbout("<#E::page::" + article.getFullyQualifiedName() + ">")
                        .withMessage("Which refunds?"),
                    JsonNode.class)
                .path("id")
                .asText();
    String task =
        "v1/tasks/"
            + admin
                .create(
                    "v1/tasks",
                    new CreateTask()
                        .withName(ns.prefix("review"))
                        .withAbout("<#E::page::" + article.getFullyQualifiedName() + ">")
                        .withCategory(TaskCategory.MetadataUpdate)
                        .withType(TaskEntityType.DescriptionUpdate),
                    JsonNode.class)
                .path("id")
                .asText();

    setDomains(admin, folder, List.of(retail.getEntityReference()));

    await("comment and task about article " + article.getId() + " are in " + retail.getId())
        .atMost(SYNCED_WITHIN)
        .pollInterval(SYNC_POLL)
        .untilAsserted(
            () -> {
              assertEquals(Set.of(retail.getId()), domainIds(admin, comment));
              assertEquals(Set.of(retail.getId()), domainIds(admin, task + "?fields=domains"));
            });
  }

  @Test
  void aMoveLeavesASubArticleWithNoDomainOpen(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page from = admin.create(PAGES, folder(ns.prefix("from"), finance), Page.class);
    Page to = admin.create(PAGES, folder(ns.prefix("to"), retail), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds"), from), Page.class);
    Page open = admin.create(PAGES, article(ns.prefix("steps"), article), Page.class);
    setDomains(admin, open, List.of());

    move(admin, article, to);

    assertEquals(Set.of(), domainIds(admin, open));
  }

  @Test
  void anArticleCannotBeMovedIntoADomainItsEditorDoesNotHold(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page to = admin.create(PAGES, folder(ns.prefix("to"), retail), Page.class);
    RestClient member = domainOnlyUser(ns, "member", List.of(finance));
    Page article =
        member.create(
            PAGES,
            article(ns.prefix("refunds"), null)
                .withDomains(List.of(finance.getFullyQualifiedName())),
            Page.class);

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> move(member, article, to));

    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
    assertEquals(Set.of(finance.getId()), domainIds(admin, article));
  }

  @Test
  void aChangedDomainReachesTheIndexedSubArticles(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page article =
        admin.create(
            PAGES,
            article(ns.prefix("refunds"), null)
                .withDomains(List.of(finance.getFullyQualifiedName())),
            Page.class);
    Page child = admin.create(PAGES, article(ns.prefix("steps"), article), Page.class);

    setDomains(admin, article, List.of(retail.getEntityReference()));

    await("page " + child.getId() + " is indexed in the retail domain")
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(() -> assertEquals(Set.of(retail.getId()), indexedDomainIds(admin, child)));
  }

  @Test
  @ResourceLock(SharedResourceLocks.SEARCH_SETTINGS)
  void theMenuLeavesOutAnotherDomainsArticlesWhilePoliciesAreEnforcedOnSearch(TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page own = admin.create(PAGES, folder(ns.prefix("own"), finance), Page.class);
    Page other = admin.create(PAGES, folder(ns.prefix("other"), retail), Page.class);
    Set<UUID> created = Set.of(own.getId(), other.getId());
    await("the menu holds folders " + created)
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(() -> assertEquals(created, menuIds(admin, created)));

    RestClient member = domainOnlyUser(ns, "member", List.of(finance));

    Runnable restore =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.SEARCH);
    try {
      assertEquals(Set.of(own.getId()), menuIds(member, created));
    } finally {
      restore.run();
    }
  }

  @Test
  @ResourceLock(SharedResourceLocks.SEARCH_SETTINGS)
  void theArticleListLeavesOutAnotherDomainsArticlesWhilePoliciesAreEnforcedOnSearch(
      TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page own = admin.create(PAGES, folder(ns.prefix("own"), finance), Page.class);
    Page other = admin.create(PAGES, folder(ns.prefix("other"), retail), Page.class);
    Set<UUID> created = Set.of(own.getId(), other.getId());
    await("the article search holds folders " + created)
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(() -> assertEquals(created, searchedIds(admin, created)));

    RestClient member = domainOnlyUser(ns, "member", List.of(finance));

    Runnable restore =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.SEARCH);
    try {
      assertEquals(Set.of(own.getId()), searchedIds(member, created));
    } finally {
      restore.run();
    }
  }

  @Test
  void anOpenArticleDoesNotNameTheFolderItsReaderMayNotOpen(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), retail), Page.class);
    Page open = admin.create(PAGES, article(ns.prefix("refunds"), folder), Page.class);
    setDomains(admin, open, List.of());
    RestClient member = domainOnlyUser(ns, "member", List.of(finance));

    Page shown = member.getById(PAGES, open.getId(), "parent", Page.class);

    assertNull(shown.getParent());
    assertEquals(
        folder.getId(),
        admin.getById(PAGES, open.getId(), "parent", Page.class).getParent().getId());
  }

  @Test
  void neitherTheVersionsNorTheLastChangeNameAFolderItsReaderMayNotOpen(TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Page closed =
        admin.create(PAGES, folder(ns.prefix("closed"), createDomain(ns, "retail")), Page.class);
    Page shared = admin.create(PAGES, folder(ns.prefix("shared"), finance), Page.class);
    Page open = admin.create(PAGES, article(ns.prefix("refunds"), closed), Page.class);
    setDomains(admin, open, List.of());
    move(admin, open, shared);
    RestClient member = domainOnlyUser(ns, "member", List.of(finance));

    for (String path : List.of("", "/versions", "/versions/0.1")) {
      String read = PAGES + "/" + open.getId() + path;
      assertTrue(admin.get(read, String.class).contains(closed.getId().toString()), read);
      assertFalse(member.get(read, String.class).contains(closed.getId().toString()), read);
    }
  }

  @Test
  void linkingAnAssetDoesNotNameTheOnesItsEditorMayNotOpen(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Metric hidden = createMetric(ns, "hidden", List.of(createDomain(ns, "retail")));
    Metric shown = createMetric(ns, "shown", List.of());
    RestClient owner = domainOnlyUser(ns, "owner", List.of(createDomain(ns, "finance")));
    EntityReference self = owner.get("v1/users/loggedInUser", User.class).getEntityReference();
    Page article =
        admin.create(
            PAGES,
            article(ns.prefix("refunds"), null)
                .withOwners(List.of(self))
                .withRelatedEntities(List.of(hidden.getEntityReference())),
            Page.class);

    String answer =
        JsonUtils.pojoToJson(
            owner.update(
                PAGES + "/" + article.getId() + "/usage",
                List.of(shown.getEntityReference()),
                ChangeEvent.class));

    assertTrue(answer.contains(shown.getId().toString()), answer);
    assertFalse(answer.contains(hidden.getId().toString()), answer);
    assertEquals(
        Set.of(hidden.getId(), shown.getId()),
        admin
            .getById(PAGES, article.getId(), "relatedEntities", Page.class)
            .getRelatedEntities()
            .stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet()));
  }

  @Test
  void searchAndTheSortedListDoNotNameTheFolderItsReaderMayNotOpen(TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), retail), Page.class);
    Page open = admin.create(PAGES, article(ns.prefix("refunds"), folder), Page.class);
    setDomains(admin, open, List.of());
    Set<UUID> opened = Set.of(open.getId());
    await("page " + open.getId() + " is indexed with no domain in folder " + folder.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () -> {
              assertEquals(Set.of(folder.getId()), indexedParentIds(admin, open));
              assertEquals(Set.of(), indexedDomainIds(admin, open));
            });
    RestClient member = domainOnlyUser(ns, "member", List.of(finance));

    assertEquals(opened, searchedIds(member, opened));
    assertEquals(Set.of(), indexedParentIds(member, open));
    assertEquals(folder.getId(), latestListed(admin, open).getParent().getId());
    assertNull(latestListed(member, open).getParent());
  }

  /** A group is a name without the document it came from, so it cannot be left out afterwards. */
  @Test
  void onlyAReaderOfEveryFolderGroupsArticlesByTheirFoldersName(TestNamespace ns) {
    RestClient member = domainOnlyUser(ns, "member", List.of(createDomain(ns, "finance")));

    assertEquals(FORBIDDEN, statusOf(member, GROUPED_BY_FOLDER));
    assertEquals(OK, statusOf(RestClient.admin(), GROUPED_BY_FOLDER));
  }

  @Test
  void aMovedArticleDropsADataProductOfTheDomainItLeft(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    DataProduct ledger = createDataProduct(ns, "ledger", finance);
    Page from = admin.create(PAGES, folder(ns.prefix("from"), finance), Page.class);
    Page to = admin.create(PAGES, folder(ns.prefix("to"), retail), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds"), from), Page.class);
    addDataProduct(admin, article, ledger);
    assertEquals(Set.of(ledger.getId()), dataProductIds(admin, article));

    move(admin, article, to);

    assertEquals(Set.of(), dataProductIds(admin, article));
  }

  @Test
  void aDataProductTakesWhatItsFolderHoldsToItsNewDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    DataProduct ledger = createDataProduct(ns, "ledger", finance);
    Page folder = admin.create(PAGES, folder(ns.prefix("policies"), finance), Page.class);
    Page article = admin.create(PAGES, article(ns.prefix("refunds"), folder), Page.class);
    addDataProduct(admin, folder, ledger);

    SdkClients.adminClient()
        .dataProducts()
        .update(
            ledger.getId().toString(), ledger.withDomains(List.of(retail.getEntityReference())));

    assertEquals(Set.of(retail.getId()), domainIds(admin, folder));
    assertEquals(Set.of(retail.getId()), domainIds(admin, article));
  }

  private static int statusOf(RestClient rest, String path) {
    try (Response response = rest.rawGet(path)) {
      return response.getStatus();
    }
  }

  private static DataProduct createDataProduct(TestNamespace ns, String name, Domain domain) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix(name))
                .withDescription("Knowledge page domain test")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static Metric createMetric(TestNamespace ns, String name, List<Domain> domains)
      throws HttpResponseException {
    return RestClient.admin()
        .create(
            "v1/metrics",
            new CreateMetric()
                .withName(ns.prefix(name))
                .withDescription("Article domain test")
                .withDomains(domains.stream().map(Domain::getFullyQualifiedName).toList()),
            Metric.class);
  }

  private static Domain createDomain(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Knowledge page domain test"));
  }

  private static RestClient domainOnlyUser(TestNamespace ns, String name, List<Domain> domains) {
    Role domainOnly = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    Role steward = SdkClients.adminClient().roles().getByName("DataSteward");
    String userName = ns.shortPrefix(name);
    String email = userName + "@test.openmetadata.org";
    SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(userName)
                .withEmail(email)
                .withRoles(List.of(domainOnly.getId(), steward.getId()))
                .withDomains(domains.stream().map(Domain::getFullyQualifiedName).toList()));
    return RestClient.forUser(email, new String[] {});
  }

  private static CreatePage article(String name, Page parent) {
    return new CreatePage()
        .withName(name)
        .withPageType(PageType.ARTICLE)
        .withPage(new Article())
        .withParent(parent == null ? null : parent.getEntityReference());
  }

  private static CreatePage folder(String name, Domain domain) {
    return new CreatePage()
        .withName(name)
        .withPageType(PageType.FOLDER)
        .withPage(new HashMap<String, Object>())
        .withDomains(List.of(domain.getFullyQualifiedName()));
  }

  private static void move(RestClient rest, Page page, Page newParent)
      throws HttpResponseException {
    Page stored = rest.getById(PAGES, page.getId(), "parent,domains", Page.class);
    String original = JsonUtils.pojoToJson(stored);
    rest.patch(
        PAGES,
        page.getId(),
        original,
        stored.withParent(newParent.getEntityReference()),
        Page.class);
  }

  private static void setDomains(RestClient rest, Page page, List<EntityReference> domains)
      throws HttpResponseException {
    Page stored = rest.getById(PAGES, page.getId(), "domains", Page.class);
    String original = JsonUtils.pojoToJson(stored);
    rest.patch(PAGES, page.getId(), original, stored.withDomains(domains), Page.class);
  }

  private static void addDataProduct(RestClient rest, Page page, DataProduct dataProduct)
      throws HttpResponseException {
    Page stored = rest.getById(PAGES, page.getId(), "dataProducts", Page.class);
    String original = JsonUtils.pojoToJson(stored);
    stored.setDataProducts(List.of(dataProduct.getEntityReference()));
    rest.patch(PAGES, page.getId(), original, stored, Page.class);
  }

  private static Set<UUID> dataProductIds(RestClient rest, Page page) throws HttpResponseException {
    return rest.getById(PAGES, page.getId(), "dataProducts", Page.class).getDataProducts().stream()
        .map(EntityReference::getId)
        .collect(Collectors.toSet());
  }

  private static Set<UUID> domainIds(RestClient rest, Page page) throws HttpResponseException {
    return rest.getById(PAGES, page.getId(), "domains", Page.class).getDomains().stream()
        .map(EntityReference::getId)
        .collect(Collectors.toSet());
  }

  private static Set<UUID> domainIds(RestClient rest, String path) throws HttpResponseException {
    return StreamSupport.stream(rest.get(path, JsonNode.class).path("domains").spliterator(), false)
        .map(domain -> UUID.fromString(domain.path("id").asText()))
        .collect(Collectors.toSet());
  }

  private static Set<UUID> searchedIds(RestClient rest, Set<UUID> created) {
    return searchedPages(rest, created)
        .map(hit -> UUID.fromString(hit.path("_id").asText()))
        .collect(Collectors.toSet());
  }

  private static Set<UUID> indexedDomainIds(RestClient rest, Page page) {
    return searchedPages(rest, Set.of(page.getId()))
        .flatMap(hit -> StreamSupport.stream(hit.at("/_source/domains").spliterator(), false))
        .map(domain -> UUID.fromString(domain.path("id").asText()))
        .collect(Collectors.toSet());
  }

  /** The page as the list sorted by last update shows it, which is read from the search index. */
  private static Page latestListed(RestClient rest, Page page) {
    try (Response response =
        rest.rawGet(PAGES + "?fields=parent&sortBy=updatedAt&sortOrder=desc&limit=1000")) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      return JsonUtils.readValue(body, new TypeReference<ResultList<Page>>() {}).getData().stream()
          .filter(listed -> listed.getId().equals(page.getId()))
          .findFirst()
          .orElseThrow();
    }
  }

  private static Set<UUID> indexedParentIds(RestClient rest, Page page) {
    return searchedPages(rest, Set.of(page.getId()))
        .map(hit -> hit.at("/_source/parent/id"))
        .filter(JsonNode::isTextual)
        .map(id -> UUID.fromString(id.asText()))
        .collect(Collectors.toSet());
  }

  private static Stream<JsonNode> searchedPages(RestClient rest, Set<UUID> ids) {
    String anyOfThem = JsonUtils.pojoToJson(Map.of("query", Map.of("ids", Map.of("values", ids))));
    String query =
        "v1/search/query?q=&index=page&query_filter="
            + URLEncoder.encode(anyOfThem, StandardCharsets.UTF_8);
    try (Response response = rest.rawGet(query)) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      return StreamSupport.stream(JsonUtils.readTree(body).at("/hits/hits").spliterator(), false);
    }
  }

  private static Set<UUID> menuIds(RestClient rest, Set<UUID> created) {
    try (Response response = rest.rawGet(TOP_LEVEL)) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      return JsonUtils.readValue(body, new TypeReference<ResultList<PageHierarchy>>() {})
          .getData()
          .stream()
          .map(PageHierarchy::getId)
          .filter(created::contains)
          .collect(Collectors.toSet());
    }
  }
}
