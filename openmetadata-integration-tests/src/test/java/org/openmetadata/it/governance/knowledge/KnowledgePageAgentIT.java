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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.RestrictedCallers.Caller;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ArticleDraft;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.DescribeArticle;
import org.openmetadata.schema.api.data.PublishContentDraft;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.feed.CreateInlineReview;
import org.openmetadata.schema.api.feed.ReviewAgent;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.InlineReview;
import org.openmetadata.schema.entity.feed.InlineReviewAnchor;
import org.openmetadata.schema.entity.feed.InlineReviewKind;
import org.openmetadata.schema.entity.feed.InlineReviewStatus;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;
import org.openmetadata.service.Entity;
import org.openmetadata.service.clients.llm.LlmConfigHolder;
import org.openmetadata.service.llm.CompletionOptions;
import org.openmetadata.service.llm.CompletionResult;
import org.openmetadata.service.llm.LLMClientHolder;
import org.openmetadata.service.llm.LLMCompletionClient;

/**
 * An agent answers a comment with a suggestion, and leaves the text to people.
 *
 * <p>Runs alone because it replaces the AI model of the whole server, which no API can do.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class KnowledgePageAgentIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String AGENT = "v1/inlineReviews/agent";
  private static final String DRAFT = "v1/articleStarts/agentDraft";
  private static final String METRICS = "v1/metrics";
  private static final Duration INDEXED_WITHIN = Duration.ofSeconds(60);
  private static final Duration INDEX_POLL = Duration.ofMillis(500);
  private static final String PUBLISHED = "Refunds take five days.";
  private static final String SUGGESTED =
      "[{\"replacement\": \"5 days\", \"reason\": \"Shorter.\"}]";
  private static final String REVIEWED =
      "[{\"quote\": \"Not on holidays\", \"reason\": \"Which ones?\"},"
          + " {\"quote\": \"five days\", \"replacement\": \"5 days\", \"reason\": \"Shorter.\"}]";
  private static final String DRAFTED =
      "[{\"title\": \"Refund rate\", \"markdown\": \"## Formula\"}]";
  private static final int OK = 200;
  private static final int FORBIDDEN = 403;
  private static final int NOT_FOUND = 404;
  private static final int UNAVAILABLE = 503;

  private final RestClient admin = RestClient.admin();
  private Page article;

  @BeforeEach
  void createArticle(TestNamespace ns) throws Exception {
    article =
        admin.create(
            PAGES,
            new CreatePage()
                .withName(ns.prefix("refunds"))
                .withDescription(PUBLISHED)
                .withPageType(PageType.ARTICLE)
                .withPage(new Article()),
            Page.class);
  }

  @AfterEach
  void restoreModel() {
    LLMClientHolder.initialize(LlmConfigHolder.get());
  }

  @Test
  void theAgentSuggestsAChangeToTheWordsOfTheComment() throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel(SUGGESTED));
    InlineReview comment = comment(admin);

    InlineReview suggestion = askAgent(admin, comment);

    assertEquals(InlineReviewKind.SUGGESTION, suggestion.getKind());
    assertEquals(InlineReviewStatus.OPEN, suggestion.getStatus());
    assertEquals(comment.getAnchor(), suggestion.getAnchor());
    assertEquals("5 days", suggestion.getReplacement());
    assertEquals("Shorter.", suggestion.getMessage());
    assertEquals(true, suggestion.getByAgent());
    assertEquals(
        admin.get(AGENT, ReviewAgent.class).getAgent().getId(), suggestion.getAuthor().getId());
    assertEquals(PUBLISHED, admin.getById(PAGES, article.getId(), "", Page.class).getDescription());
  }

  @Test
  void whatTheAgentSuggestsFromTheDraftIsNotShownToReaders(TestNamespace ns) throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel(SUGGESTED));
    InlineReview comment = comment(admin);
    saveDraft("Refunds take five days. Not on holidays.");

    askAgent(admin, comment);

    assertEquals(2, admin.get(path(), List.class).size());
    assertEquals(1, reader(ns).get(path(), List.class).size());
  }

  @Test
  void readersSeeTheAnswerOfAnAgentThatTheDraftWasPublishedBefore(TestNamespace ns)
      throws Exception {
    InlineReview comment = comment(admin);
    String revision = saveDraft("Refunds take five days. Not on holidays.").getRevision();
    LLMClientHolder.setForTesting(new ScriptedModel(SUGGESTED, () -> publishDraft(revision)));

    askAgent(admin, comment);

    assertEquals(2, reader(ns).get(path(), List.class).size());
  }

  @Test
  void readersDoNotSeeTheAnswerOfAnAgentThatReadADraftDiscardedSince(TestNamespace ns)
      throws Exception {
    InlineReview comment = comment(admin);
    saveDraft("Refunds take five days. Not on holidays.");
    LLMClientHolder.setForTesting(new ScriptedModel(SUGGESTED, this::discardDraft));

    askAgent(admin, comment);

    assertEquals(2, admin.get(path(), List.class).size());
    assertEquals(1, reader(ns).get(path(), List.class).size());
  }

  @Test
  void whatTheAgentSaysAboutAWholeDraftIsKeptButNotShownToReaders(TestNamespace ns)
      throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel(REVIEWED));
    saveDraft("Refunds take five days. Not on holidays.");
    InlineReview request =
        admin.create(
            path(),
            new CreateInlineReview()
                .withKind(InlineReviewKind.COMMENT)
                .withAnchor(new InlineReviewAnchor().withQuote(""))
                .withMessage("Review this article"),
            InlineReview.class);

    InlineReview[] answers =
        admin.create(
            path() + "/" + request.getId() + "/agentSuggestion", null, InlineReview[].class);

    assertEquals(
        List.of("Not on holidays", "five days"),
        Stream.of(answers).map(answer -> answer.getAnchor().getQuote()).toList());
    assertEquals(3, admin.get(path(), List.class).size());
    assertEquals(1, reader(ns).get(path(), List.class).size());
  }

  @Test
  void aModelThatFailsIsUnavailableAndChangesNothing() throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel("not the JSON it was asked for"));
    InlineReview comment = comment(admin);

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> askAgent(admin, comment));

    assertEquals(UNAVAILABLE, refused.getStatusCode(), refused.getMessage());
    assertEquals(1, admin.get(path(), List.class).size());
  }

  @Test
  void aReaderAsksTheAgentOnlyWithTheRightToSuggest(TestNamespace ns) throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel(SUGGESTED));
    RestClient reader = reader(ns);
    RestClient commenter = denied(MetadataOperation.SUGGEST, ns);
    InlineReview theirs = comment(commenter);

    assertEquals("5 days", askAgent(reader, comment(reader)).getReplacement());
    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> askAgent(commenter, theirs));

    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
    assertEquals(3, admin.get(path(), List.class).size());
  }

  @Test
  void aCommentIsGivenToTheAgentOnlyByItsAuthor(TestNamespace ns) throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel(SUGGESTED));
    InlineReview comment = comment(admin);
    RestClient reader = reader(ns);

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> askAgent(reader, comment));

    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
    assertEquals(1, admin.get(path(), List.class).size());
  }

  @Test
  void withoutAModelThereIsNoAgentToAsk() throws Exception {
    LLMClientHolder.setForTesting(null);
    InlineReview comment = comment(admin);

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> askAgent(admin, comment));

    assertEquals(NOT_FOUND, refused.getStatusCode(), refused.getMessage());
    assertEquals(new ReviewAgent().withAvailable(false), admin.get(AGENT, ReviewAgent.class));
  }

  @Test
  void theAgentDraftsAnArticleFromTheItemsItsReaderMayView(TestNamespace ns) throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel(DRAFTED));
    String name = ns.shortPrefix("refundrate");
    Metric metric =
        admin.create(
            METRICS,
            new CreateMetric()
                .withName(name)
                .withDescription("Refunds")
                .withDomains(List.of(createDomain(ns).getFullyQualifiedName())),
            Metric.class);
    RestClient stranger = authorOutsideTheDomain(ns);

    await("search finds metric " + metric.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .until(() -> sourcesOf(draft(admin, name)).contains(metric.getId()));
    ArticleDraft draft = draft(stranger, name);

    assertEquals("Refund rate", draft.getTitle());
    assertEquals("## Formula", draft.getMarkdown());
    assertFalse(sourcesOf(draft).contains(metric.getId()));
  }

  @Test
  void theAgentDraftsFromApprovedDefinitionsOnly(TestNamespace ns) throws Exception {
    LLMClientHolder.setForTesting(new ScriptedModel(DRAFTED));
    String word = ns.shortPrefix("latefee");
    Metric approved = createMetric(ns.shortPrefix("approved"), word, null);
    // Someone other than its author: the workflow approves what a reviewer creates.
    EntityReference reviewer = UserTestFactory.createUser(ns, "reviewer").getEntityReference();
    Metric unapproved = createMetric(ns.shortPrefix("unapproved"), word, List.of(reviewer));
    await("search finds metrics " + approved.getId() + " and " + unapproved.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .until(
            () -> {
              String found = admin.get("v1/search/query?index=metric&q=" + word, String.class);
              return found.contains(approved.getId().toString())
                  && found.contains(unapproved.getId().toString());
            });

    Set<UUID> sources = sourcesOf(draft(admin, word));

    assertTrue(sources.contains(approved.getId()));
    assertFalse(sources.contains(unapproved.getId()));
  }

  private ContentDraft saveDraft(String content) throws HttpResponseException {
    ContentDraft current = admin.get(draftPath(), ContentDraft.class);
    return admin.update(
        draftPath(),
        new SaveContentDraft().withContent(content).withBase(current.getBase()),
        ContentDraft.class);
  }

  private Metric createMetric(String name, String description, List<EntityReference> reviewers)
      throws HttpResponseException {
    return admin.create(
        METRICS,
        new CreateMetric().withName(name).withDescription(description).withReviewers(reviewers),
        Metric.class);
  }

  private void publishDraft(String revision) {
    try (Response published =
        admin.rawPost(draftPath() + "/publish", new PublishContentDraft().withRevision(revision))) {
      assertEquals(OK, published.getStatus(), published.readEntity(String.class));
    }
  }

  private void discardDraft() {
    admin.rawDelete(draftPath()).close();
  }

  private String draftPath() {
    return "v1/contentDrafts/page/" + article.getId();
  }

  private ArticleDraft draft(RestClient author, String brief) throws HttpResponseException {
    return author.create(DRAFT, new DescribeArticle().withBrief(brief), ArticleDraft.class);
  }

  private static Set<UUID> sourcesOf(ArticleDraft draft) {
    return draft.getSources().stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  private InlineReview comment(RestClient author) throws HttpResponseException {
    return author.create(
        path(),
        new CreateInlineReview()
            .withKind(InlineReviewKind.COMMENT)
            .withAnchor(new InlineReviewAnchor().withQuote("five days"))
            .withMessage("Write this shorter"),
        InlineReview.class);
  }

  private InlineReview askAgent(RestClient asker, InlineReview comment)
      throws HttpResponseException {
    InlineReview[] answers =
        asker.create(
            path() + "/" + comment.getId() + "/agentSuggestion", null, InlineReview[].class);
    assertEquals(1, answers.length);
    return answers[0];
  }

  private String path() {
    return "v1/inlineReviews/page/" + article.getId();
  }

  private static RestClient reader(TestNamespace ns) {
    return denied(MetadataOperation.EDIT_DESCRIPTION, ns);
  }

  private static RestClient denied(MetadataOperation operation, TestNamespace ns) {
    return client(
        RestrictedCallers.of(
            DenyPolicyPrincipals.userDeniedWhen(
                ns.shortPrefix(operation.value()), Entity.PAGE, operation, "true", ns)));
  }

  private static Domain createDomain(TestNamespace ns) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix("refunds"))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Agent draft test"));
  }

  private static RestClient authorOutsideTheDomain(TestNamespace ns) {
    Role domainOnly = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    Role steward = SdkClients.adminClient().roles().getByName("DataSteward");
    String name = ns.shortPrefix("author");
    String email = name + "@test.openmetadata.org";
    SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(email)
                .withRoles(List.of(domainOnly.getId(), steward.getId())));
    return RestClient.forUser(email, new String[] {});
  }

  private static RestClient client(Caller caller) {
    RestClient rest = RestClient.forToken(caller.token());
    return caller.impersonate() == null
        ? rest
        : rest.withHeader(ImpersonatingClients.IMPERSONATE_HEADER, caller.impersonate());
  }

  private static final class ScriptedModel extends LLMCompletionClient {
    private final String answer;
    private final Runnable whileAnswering;

    ScriptedModel(String answer) {
      this(answer, () -> {});
    }

    ScriptedModel(String answer, Runnable whileAnswering) {
      super(1);
      this.answer = answer;
      this.whileAnswering = whileAnswering;
    }

    @Override
    protected CompletionResult doComplete(
        String systemPrompt, String userPrompt, CompletionOptions options) {
      whileAnswering.run();
      return new CompletionResult(answer, 0, 0);
    }

    @Override
    public String getModelId() {
      return "scripted";
    }
  }
}
