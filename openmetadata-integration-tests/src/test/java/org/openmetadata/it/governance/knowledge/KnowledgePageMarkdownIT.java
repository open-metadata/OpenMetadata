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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreatePromptTemplate;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.PublishContentDraft;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;

/** What an agent reads of an article: its published text, naming only what the agent may see. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class KnowledgePageMarkdownIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String METRICS = "v1/metrics";
  private static final String RULE = "<div data-type=\"rule\" data-level=\"never\">Join back</div>";

  @Test
  void anAgentReadsThePublishedTextAndNotTheDraft(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns, RULE);
    saveDraft(admin, article, "<p>Not published yet</p>");

    String markdown = read(admin, article);

    assertEquals(
        "---\ntitle: Refund rules\nstatus: approved"
            + "\nversion: 0.1\nowner: \nassets: []\n---\n\n:::rule{level=\"never\"}\nJoin back\n:::",
        markdown);
  }

  @Test
  void aCatalogItemIsNamedOnlyToThoseWhoMayViewIt(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Metric metric = createMetric(admin, ns);
    Page article = createArticle(admin, ns, showing(metric.getId()));
    User reader =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("reader"), "metric", MetadataOperation.VIEW_BASIC, "true", ns);

    String shown = read(admin, article);
    String hidden = read(RestClient.forToken(RestrictedCallers.of(reader).token()), article);

    assertTrue(shown.contains("::metric{fqn=\"" + metric.getFullyQualifiedName() + "\"}"), shown);
    assertTrue(hidden.contains("::metric{id=\"" + metric.getId() + "\"}"), hidden);
    assertFalse(hidden.contains(metric.getName()), hidden);
  }

  @Test
  void aDeletedCatalogItemLosesItsNameAndTheRestStaysReadable(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Metric deleted = createMetric(admin, ns);
    UUID neverThere = UUID.randomUUID();
    Page article =
        createArticle(admin, ns, showing(deleted.getId()) + showing(neverThere) + "<p>Rest</p>");
    admin.hardDelete(METRICS, deleted.getId());

    String markdown = read(admin, article);

    assertTrue(
        markdown.endsWith(
            "::metric{id=\""
                + deleted.getId()
                + "\"}\n\n::metric{id=\""
                + neverThere
                + "\"}\n\nRest"),
        markdown);
  }

  @Test
  void whatAPublishedArticleShowsBecomesOneOfItsDataAssets(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Metric metric = createMetric(admin, ns);
    Page article = createArticle(admin, ns, "<p>Before</p>");
    ContentDraft draft = saveDraft(admin, article, showing(metric.getId()));

    admin.create(
        "v1/contentDrafts/page/" + article.getId() + "/publish",
        new PublishContentDraft().withRevision(draft.getRevision()),
        ContentDraft.class);

    assertEquals(List.of(article.getId().toString()), articlesShowing(admin, metric));
  }

  @Test
  void whatAPatchedTextShowsBecomesOneOfItsDataAssets(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Metric metric = createMetric(admin, ns);
    Page article = createArticle(admin, ns, "<p>Before</p>");
    String original = JsonUtils.pojoToJson(article);

    admin.patch(
        PAGES,
        article.getId(),
        original,
        article.withDescription(showing(metric.getId())),
        Page.class);

    assertEquals(List.of(article.getId().toString()), articlesShowing(admin, metric));
  }

  @Test
  void anAiAssetIsNamedAndLinkedLikeATable(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    PromptTemplate prompt =
        admin.create(
            "v1/promptTemplates",
            new CreatePromptTemplate()
                .withName(ns.prefix("explain_refund"))
                .withTemplateContent("Explain {{refund}}"),
            PromptTemplate.class);
    Page article =
        createArticle(
            admin,
            ns,
            "<div data-type=\"catalog-item\" data-kind=\"table\" data-id=\""
                + prompt.getId()
                + "\" data-asset-type=\"promptTemplate\"></div>");

    String markdown = read(admin, article);
    Page stored = admin.get(PAGES + "/" + article.getId() + "?fields=relatedEntities", Page.class);

    assertTrue(
        markdown.endsWith("::promptTemplate{fqn=\"" + prompt.getFullyQualifiedName() + "\"}"),
        markdown);
    assertTrue(
        stored.getRelatedEntities().stream().anyMatch(item -> prompt.getId().equals(item.getId())));
  }

  private static List<String> articlesShowing(RestClient rest, Metric metric)
      throws HttpResponseException {
    return rest.get(
            PAGES + "?entityType=metric&entityId=" + metric.getId() + "&pageType=Article",
            JsonNode.class)
        .at("/data")
        .findValuesAsText("id");
  }

  private static String showing(UUID metric) {
    return "<div data-type=\"catalog-item\" data-kind=\"metric\" data-id=\"" + metric + "\"></div>";
  }

  private static Page createArticle(RestClient rest, TestNamespace ns, String text)
      throws HttpResponseException {
    return rest.create(
        PAGES,
        new CreatePage()
            .withName(ns.prefix("refunds"))
            .withDisplayName("Refund rules")
            .withDescription(text)
            .withPageType(PageType.ARTICLE)
            .withPage(new Article()),
        Page.class);
  }

  private static Metric createMetric(RestClient rest, TestNamespace ns)
      throws HttpResponseException {
    return rest.create(METRICS, new CreateMetric().withName(ns.prefix("late_rate")), Metric.class);
  }

  private static ContentDraft saveDraft(RestClient rest, Page article, String text)
      throws HttpResponseException {
    String path = "v1/contentDrafts/page/" + article.getId();
    ContentDraft current = rest.get(path, ContentDraft.class);
    return rest.update(
        path,
        new SaveContentDraft().withContent(text).withBase(current.getBase()),
        ContentDraft.class);
  }

  private static String read(RestClient rest, Page article) throws HttpResponseException {
    return rest.withHeader("Accept", "text/markdown")
        .get(PAGES + "/" + article.getId() + "/markdown", String.class);
  }
}
