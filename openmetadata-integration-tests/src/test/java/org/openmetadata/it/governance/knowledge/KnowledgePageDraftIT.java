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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.PublishContentDraft;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;

/** Typing builds a draft. Readers keep the published text until someone publishes the draft. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class KnowledgePageDraftIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String PUBLISHED = "Refunds take five days.";
  private static final String CERTIFICATION = "certification";
  private static final String GOLD = "Certification.Gold";
  private static final String DRAFTED = "Refunds take three days.";
  private static final int FORBIDDEN = 403;
  private static final int PRECONDITION_FAILED = 412;

  @Test
  void aSavedDraftLeavesThePublishedTextAsItIs(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);

    ContentDraft saved = save(admin, article, read(admin, article), DRAFTED);

    assertEquals(DRAFTED, read(admin, article).getContent());
    assertEquals(saved.getRevision(), read(admin, article).getRevision());
    assertEquals(PUBLISHED, stored(admin, article).getDescription());
  }

  @Test
  void aCertifiedArticleKeepsItsCertificationWhenItIsPublished(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    certify(admin, article, GOLD);

    publish(admin, article, save(admin, article, read(admin, article), DRAFTED));

    assertEquals(GOLD, certificationOf(admin, article));
  }

  @Test
  void publishingMakesTheDraftTheNextVersionRightAfterAnotherEdit(TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    Page renamed = rename(admin, article, "Refund rules");
    ContentDraft draft = save(admin, article, read(admin, article), DRAFTED);

    ContentDraft left = publish(admin, article, draft);

    Page published = stored(admin, article);
    assertEquals(DRAFTED, published.getDescription());
    assertTrue(published.getVersion() > renamed.getVersion(), "a published draft is a new version");
    assertEquals(DRAFTED, left.getContent());
    assertNull(left.getRevision(), "nothing is left to publish");
  }

  @Test
  void theEventOfAPublishedDraftNamesTheArticle(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    ContentDraft draft = save(admin, article, read(admin, article), DRAFTED);
    long since = System.currentTimeMillis();

    publish(admin, article, draft);

    JsonNode event =
        ChangeEventLog.awaitUpdates("page", article.getId(), "description", since, 1).getLast();
    assertEquals(article.getFullyQualifiedName(), event.path("entityFullyQualifiedName").asText());
  }

  @Test
  void aSaveFromAnOlderDraftIsRefused(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    ContentDraft seen = save(admin, article, read(admin, article), "Refunds take four days.");
    save(admin, article, seen, DRAFTED);

    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class, () -> save(admin, article, seen, "Refunds take a day."));

    assertEquals(PRECONDITION_FAILED, refused.getStatusCode(), refused.getMessage());
    assertEquals(DRAFTED, read(admin, article).getContent());
  }

  @Test
  void aDraftIsNotPublishedOverTextChangedSinceItWasStarted(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    ContentDraft draft = save(admin, article, read(admin, article), DRAFTED);
    describe(admin, article, "Refunds are paused.");

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> publish(admin, article, draft));

    assertEquals(PRECONDITION_FAILED, refused.getStatusCode(), refused.getMessage());
    assertEquals("Refunds are paused.", stored(admin, article).getDescription());
    assertEquals(DRAFTED, read(admin, article).getContent());
  }

  @Test
  void aDiscardedDraftGivesThePublishedTextBack(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    save(admin, article, read(admin, article), DRAFTED);

    admin.rawDelete(path(article)).close();

    assertEquals(PUBLISHED, read(admin, article).getContent());
  }

  @Test
  void aReaderWhoMayNotEditDoesNotSeeTheDraft(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    save(admin, article, read(admin, article), DRAFTED);
    User reader =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("reader"), "page", MetadataOperation.EDIT_DESCRIPTION, "true", ns);
    RestClient readerClient = RestClient.forToken(RestrictedCallers.of(reader).token());

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> read(readerClient, article));

    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
    assertEquals(PUBLISHED, stored(readerClient, article).getDescription());
  }

  @Test
  void anEditorWhoMayNotCreateArticlesDraftsButDoesNotPublish(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    User writer =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("writer"), "page", MetadataOperation.CREATE, "true", ns);
    RestClient writerClient = RestClient.forToken(RestrictedCallers.of(writer).token());
    ContentDraft draft = save(writerClient, article, read(writerClient, article), DRAFTED);

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> publish(writerClient, article, draft));

    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
    assertEquals(PUBLISHED, stored(admin, article).getDescription());
    assertEquals(DRAFTED, read(admin, article).getContent());
  }

  @Test
  void publishingLeavesTheStatusAUserSet(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    String original = JsonUtils.pojoToJson(article);
    admin.patch(
        PAGES,
        article.getId(),
        original,
        article.withEntityStatus(EntityStatus.DEPRECATED),
        Page.class);

    publish(admin, article, save(admin, article, read(admin, article), DRAFTED));

    assertEquals(EntityStatus.DEPRECATED, stored(admin, article).getEntityStatus());
  }

  @Test
  void anAgentMayNotEditTheDraft(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    ContentDraft current = read(admin, article);
    RestClient agent = KnowledgePageReviewIT.agentOfAnEditor(ns);

    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class,
            () -> save(agent, article, current, "Written by an agent"));

    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
    assertNull(read(admin, article).getRevision());
  }

  private static Page createArticle(RestClient rest, TestNamespace ns)
      throws HttpResponseException {
    return rest.create(
        PAGES,
        new CreatePage()
            .withName(ns.prefix("refunds"))
            .withDescription(PUBLISHED)
            .withPageType(PageType.ARTICLE)
            .withPage(new Article()),
        Page.class);
  }

  private static String path(Page article) {
    return "v1/contentDrafts/page/" + article.getId();
  }

  private static ContentDraft read(RestClient rest, Page article) throws HttpResponseException {
    return rest.get(path(article), ContentDraft.class);
  }

  private static Page stored(RestClient rest, Page article) throws HttpResponseException {
    return rest.getById(PAGES, article.getId(), "", Page.class);
  }

  private static ContentDraft save(
      RestClient rest, Page article, ContentDraft editedFrom, String content)
      throws HttpResponseException {
    return rest.update(
        path(article),
        new SaveContentDraft()
            .withContent(content)
            .withRevision(editedFrom.getRevision())
            .withBase(editedFrom.getBase()),
        ContentDraft.class);
  }

  private static ContentDraft publish(RestClient rest, Page article, ContentDraft draft)
      throws HttpResponseException {
    return rest.create(
        path(article) + "/publish",
        new PublishContentDraft().withRevision(draft.getRevision()),
        ContentDraft.class);
  }

  private static Page rename(RestClient rest, Page article, String displayName)
      throws HttpResponseException {
    Page current = stored(rest, article);
    String original = JsonUtils.pojoToJson(current);
    return rest.patch(
        PAGES, article.getId(), original, current.withDisplayName(displayName), Page.class);
  }

  private static void certify(RestClient rest, Page article, String certification)
      throws HttpResponseException {
    Page current = rest.getById(PAGES, article.getId(), CERTIFICATION, Page.class);
    String original = JsonUtils.pojoToJson(current);
    TagLabel label =
        new TagLabel().withTagFQN(certification).withSource(TagLabel.TagSource.CLASSIFICATION);
    rest.patch(
        PAGES,
        article.getId(),
        original,
        current.withCertification(new AssetCertification().withTagLabel(label)),
        Page.class);
  }

  private static String certificationOf(RestClient rest, Page article)
      throws HttpResponseException {
    Page current = rest.getById(PAGES, article.getId(), CERTIFICATION, Page.class);
    return current.getCertification().getTagLabel().getTagFQN();
  }

  private static Page describe(RestClient rest, Page article, String description)
      throws HttpResponseException {
    Page current = stored(rest, article);
    String original = JsonUtils.pojoToJson(current);
    return rest.patch(
        PAGES, article.getId(), original, current.withDescription(description), Page.class);
  }
}
