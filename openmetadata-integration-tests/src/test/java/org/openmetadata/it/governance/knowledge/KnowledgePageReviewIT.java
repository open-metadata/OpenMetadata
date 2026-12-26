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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.ws.rs.core.Response;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.RestrictedCallers.Caller;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.MovedInlineReview;
import org.openmetadata.schema.api.data.PublishContentDraft;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.api.feed.CreateInlineReview;
import org.openmetadata.schema.api.feed.CreateInlineReviewReply;
import org.openmetadata.schema.api.feed.DecideInlineReviews;
import org.openmetadata.schema.api.feed.InlineReviewDecision;
import org.openmetadata.schema.api.feed.OpenReviewCount;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.InlineReview;
import org.openmetadata.schema.entity.feed.InlineReviewAnchor;
import org.openmetadata.schema.entity.feed.InlineReviewKind;
import org.openmetadata.schema.entity.feed.InlineReviewReplacementType;
import org.openmetadata.schema.entity.feed.InlineReviewReply;
import org.openmetadata.schema.entity.feed.InlineReviewStatus;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.service.Entity;

/** Comments and suggestions sit beside an article's text, and only the article's owners decide on suggestions. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class KnowledgePageReviewIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String PUBLISHED = "Refunds take five days.";
  private static final String ACCEPTED = "Refunds take three days.";
  private static final int MOST_REPLIES = 500;
  private static final int OK = 200;
  private static final int BAD_REQUEST = 400;
  private static final int FORBIDDEN = 403;
  private static final int NOT_FOUND = 404;
  private static final int CONFLICT = 409;
  private static final int PRECONDITION_FAILED = 412;
  private static final String DRAFTED = "Refunds take three working days.";
  private static final String DRAFT_WORDS = "three working days";

  @Test
  void anOwnerWhoMayNotEditTheTextSuggestsButDoesNotDecide(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    User person = deniedOnArticles(MetadataOperation.EDIT_DESCRIPTION, ns);
    Page article = createOwnedBy(person.getEntityReference(), ns);
    RestClient owner = client(RestrictedCallers.of(person));

    InlineReview suggestion = create(owner, article, suggestThreeDays());

    assertEquals(
        FORBIDDEN,
        refusal(() -> decide(owner, article, suggestion, InlineReviewStatus.REJECTED, null)));
    assertFalse(suggestion.getByAgent());
    assertEquals(List.of(InlineReviewStatus.OPEN), statuses(admin, article));
    assertEquals(PUBLISHED, admin.getById(PAGES, article.getId(), "", Page.class).getDescription());
  }

  @ParameterizedTest
  @EnumSource(
      value = InlineReviewStatus.class,
      names = {"ACCEPTED", "REJECTED"})
  void someoneWhoCanEditButIsNoOwnerDoesNotDecideOnASuggestion(
      InlineReviewStatus decision, TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    RestClient editor = client(RestrictedCallers.ordinary(ns));
    Page article = createOwnedBy(team(ns).getEntityReference(), ns);
    InlineReview suggestion = create(editor, article, suggestThreeDays());
    SaveContentDraft text = edit(draft(editor, article), ACCEPTED);

    assertEquals(
        List.of(FORBIDDEN, FORBIDDEN),
        List.of(
            refusal(() -> decide(editor, article, suggestion, decision, text)),
            refusal(() -> decide(admin, article, suggestion, decision, text))));
    assertEquals(List.of(InlineReviewStatus.OPEN), statuses(admin, article));
    assertEquals(PUBLISHED, draft(admin, article).getContent());
  }

  @Test
  void someoneWhoIsNoOwnerDoesNotReopenASuggestion(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    RestClient editor = client(RestrictedCallers.ordinary(ns));
    Page article = createArticle(admin, ns);
    InlineReview suggestion = create(editor, article, suggestThreeDays());
    decide(admin, article, suggestion, InlineReviewStatus.REJECTED, null);

    assertEquals(
        FORBIDDEN,
        refusal(() -> decide(editor, article, suggestion, InlineReviewStatus.OPEN, null)));
    assertEquals(List.of(InlineReviewStatus.REJECTED), statuses(admin, article));
  }

  @ParameterizedTest
  @MethodSource("deniedOperations")
  void whoeverMayNotCommentOrSuggestStillReads(DeniedOperation denied, TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview asked = create(admin, article, comment("Is this still true?"));
    RestClient person = client(RestrictedCallers.of(deniedOnArticles(denied.operation(), ns)));

    assertEquals(
        List.of(denied.comment(), denied.comment(), denied.askAgent(), denied.suggest()),
        List.of(
            status(() -> reply(person, article, asked, "It is")),
            status(() -> create(person, article, comment("Since when?"))),
            status(() -> askAgent(person, article, asked)),
            status(() -> create(person, article, suggestThreeDays()))));
    assertTrue(
        list(person, article).stream().anyMatch(review -> review.getId().equals(asked.getId())));
  }

  /**
   * What one denied operation leaves of commenting and suggesting, as response statuses. No AI model
   * is configured here, so whoever may ask the agent is told there is none.
   */
  record DeniedOperation(MetadataOperation operation, int comment, int askAgent, int suggest) {}

  static Stream<DeniedOperation> deniedOperations() {
    return Stream.of(
        new DeniedOperation(MetadataOperation.COMMENT, FORBIDDEN, FORBIDDEN, OK),
        new DeniedOperation(MetadataOperation.SUGGEST, OK, NOT_FOUND, FORBIDDEN),
        new DeniedOperation(MetadataOperation.COLLABORATE_ALL, FORBIDDEN, FORBIDDEN, FORBIDDEN));
  }

  @Test
  void aMemberOfTheTeamThatOwnsTheArticleAcceptsASuggestion(TestNamespace ns) throws Exception {
    Team team = team(ns);
    Page article = createOwnedBy(team.getEntityReference(), ns);
    RestClient member = client(RestrictedCallers.of(memberOf(team, ns)));
    InlineReview suggestion = create(reader(ns), article, suggestThreeDays());

    decide(
        member,
        article,
        suggestion,
        InlineReviewStatus.ACCEPTED,
        edit(draft(member, article), ACCEPTED));

    assertEquals(ACCEPTED, draft(member, article).getContent());
    assertEquals(List.of(InlineReviewStatus.ACCEPTED), statuses(member, article));
  }

  @Test
  void acceptingASuggestionChangesTheDraftWithIt(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview suggestion = create(reader(ns), article, suggestThreeDays());

    InlineReviewDecision decision =
        decide(
            admin,
            article,
            suggestion,
            InlineReviewStatus.ACCEPTED,
            edit(draft(admin, article), ACCEPTED));

    assertEquals(ACCEPTED, decision.getDraft().getContent());
    assertEquals(ACCEPTED, draft(admin, article).getContent());
    assertEquals(List.of(InlineReviewStatus.ACCEPTED), statuses(admin, article));
    assertEquals(PUBLISHED, admin.getById(PAGES, article.getId(), "", Page.class).getDescription());
  }

  @Test
  void aSuggestedBlockIsReadBackAsOne(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    RestClient reader = reader(ns);
    create(reader, article, suggestHeading());
    create(reader, article, suggestThreeDays());

    assertEquals(
        Map.of(
            "<h2>Exceptions</h2>",
            InlineReviewReplacementType.BLOCKS,
            "three",
            InlineReviewReplacementType.WORDS),
        list(admin, article).stream()
            .collect(
                Collectors.toMap(InlineReview::getReplacement, InlineReview::getReplacementType)));
  }

  @Test
  void aSuggestionStaysOpenWhenItsTextCannotBeSaved(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview suggestion = create(admin, article, suggestThreeDays());
    ContentDraft seen = draft(admin, article);
    admin.update(
        draftPath(article), edit(seen, "Refunds take five working days."), ContentDraft.class);

    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class,
            () ->
                decide(
                    admin, article, suggestion, InlineReviewStatus.ACCEPTED, edit(seen, ACCEPTED)));

    assertEquals(PRECONDITION_FAILED, refused.getStatusCode(), refused.getMessage());
    assertEquals(List.of(InlineReviewStatus.OPEN), statuses(admin, article));
    assertEquals("Refunds take five working days.", draft(admin, article).getContent());
  }

  @Test
  void aDecisionCanBeUndoneButNotMadeTwice(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview suggestion = create(admin, article, suggestThreeDays());
    decide(admin, article, suggestion, InlineReviewStatus.REJECTED, null);

    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class,
            () -> decide(admin, article, suggestion, InlineReviewStatus.REJECTED, null));
    InlineReviewDecision undone = decide(admin, article, suggestion, InlineReviewStatus.OPEN, null);

    assertEquals(CONFLICT, refused.getStatusCode(), refused.getMessage());
    assertEquals(InlineReviewStatus.OPEN, undone.getReviews().getFirst().getStatus());
    assertNull(undone.getReviews().getFirst().getDecidedBy());
  }

  @Test
  void anAgentSuggestsForAnOwnerButDoesNotDecide(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Caller owner = RestrictedCallers.ordinary(ns);
    Page article = createOwnedBy(user(owner.label()), ns);
    RestClient agent = agentOf(owner, ns);

    InlineReview suggestion = create(agent, article, suggestThreeDays());
    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class,
            () ->
                decide(
                    agent,
                    article,
                    suggestion,
                    InlineReviewStatus.ACCEPTED,
                    edit(draft(admin, article), ACCEPTED)));

    assertTrue(suggestion.getByAgent());
    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
    assertEquals(PUBLISHED, draft(admin, article).getContent());
  }

  @Test
  void theAuthorOfACommentResolvesIt(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    RestClient reader = reader(ns);
    InlineReview comment = create(reader, article, comment("Is this still true?"));

    InlineReviewDecision decision =
        decide(reader, article, comment, InlineReviewStatus.RESOLVED, null);

    assertEquals(
        comment.getAuthor().getId(), decision.getReviews().getFirst().getDecidedBy().getId());
    assertEquals(List.of(InlineReviewStatus.RESOLVED), statuses(admin, article));
  }

  @Test
  void someoneWhoCanEditResolvesACommentWithoutOwningTheArticle(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview comment = create(admin, article, comment("Is this still true?"));
    RestClient editor = client(RestrictedCallers.ordinary(ns));

    decide(editor, article, comment, InlineReviewStatus.RESOLVED, null);

    assertEquals(List.of(InlineReviewStatus.RESOLVED), statuses(admin, article));
  }

  @Test
  void repliesAreKeptInOrder(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview comment = create(admin, article, comment("Is this still true?"));

    reply(admin, article, comment, "Checking");
    reply(reader(ns), article, comment, "It is");

    assertEquals(
        List.of("Checking", "It is"),
        list(admin, article).getFirst().getReplies().stream()
            .map(InlineReviewReply::getMessage)
            .toList());
  }

  @Test
  void aThreadTakesNoMoreThanFiveHundredReplies(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview comment = create(admin, article, comment("Is this still true?"));
    for (int reply = 1; reply <= MOST_REPLIES; reply++) {
      reply(admin, article, comment, "Reply " + reply);
    }

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> reply(admin, article, comment, "One more"));

    assertEquals(BAD_REQUEST, refused.getStatusCode(), refused.getMessage());
    assertEquals(MOST_REPLIES, list(admin, article).getFirst().getReplies().size());
  }

  @Test
  void deletingAnArticleForGoodLeavesNothingOfItsDraftOrComments(TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    create(admin, article, comment("Is this still true?"));
    admin.update(draftPath(article), edit(draft(admin, article), DRAFTED), ContentDraft.class);
    assertEquals(2, rowsAbout(article));

    try (Response deleted = admin.rawDelete(PAGES + "/" + article.getId() + "?hardDelete=true")) {
      assertEquals(OK, deleted.getStatus(), deleted.readEntity(String.class));
    }

    assertEquals(0, rowsAbout(article));
  }

  /** Read from the tables, because the API answers nothing about an article that is gone. */
  private static int rowsAbout(Page article) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT (SELECT COUNT(*) FROM content_draft WHERE entityId = :id)"
                            + " + (SELECT COUNT(*) FROM inline_review WHERE entityId = :id)")
                    .bind("id", article.getId().toString())
                    .mapTo(Integer.class)
                    .one());
  }

  @Test
  void aCommentFollowsItsWordsThroughAnEdit(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    InlineReview comment = create(admin, article, comment("Is this still true?"));
    InlineReviewAnchor moved = anchor("five working days").withPrefix("Refunds take ");

    admin.update(
        draftPath(article),
        edit(draft(admin, article), "Refunds take five working days.")
            .withMovedReviews(
                List.of(new MovedInlineReview().withId(comment.getId()).withAnchor(moved))),
        ContentDraft.class);

    assertEquals(moved, list(admin, article).getFirst().getAnchor());
  }

  @Test
  void aReaderIsNotToldWhatTheDraftSays(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    RestClient reader = reader(ns);
    Page article = createArticle(admin, ns);
    InlineReview asked = create(reader, article, comment("Is this still true?"));
    draftWithMoved(admin, article, asked);
    InlineReview onDraft =
        create(admin, article, comment("Since when?").withAnchor(anchor(DRAFT_WORDS)));
    create(admin, article, comment("All of them?").withAnchor(anchor("Refunds")));

    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class, () -> reply(reader, article, onDraft, "Since May"));

    assertEquals(List.of("Refunds", "five days"), quotes(reader, article));
    assertEquals(List.of("Refunds", DRAFT_WORDS, DRAFT_WORDS), quotes(admin, article));
    assertEquals(List.of(2), openCounts(reader, article));
    assertEquals(List.of(3), openCounts(admin, article));
    assertEquals(NOT_FOUND, refused.getStatusCode(), refused.getMessage());
  }

  @Test
  void anAgentIsNotToldWhatTheDraftSaysEvenForAnEditor(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Caller person = RestrictedCallers.ordinary(ns);
    RestClient editor = client(person);
    RestClient agent = agentOf(person, ns);
    Page article = createArticle(admin, ns);
    draftWithMoved(admin, article, create(admin, article, comment("Is this still true?")));
    create(admin, article, comment("Since when?").withAnchor(anchor(DRAFT_WORDS)));

    assertEquals(List.of(DRAFT_WORDS, DRAFT_WORDS), quotes(editor, article));
    assertEquals(List.of("five days"), quotes(agent, article));
    assertEquals(List.of(2), openCounts(editor, article));
    assertEquals(List.of(1), openCounts(agent, article));
  }

  @Test
  void publishingShowsReadersTheCommentsOnTheNewWords(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    RestClient reader = reader(ns);
    Page article = createArticle(admin, ns);
    InlineReview asked = create(reader, article, comment("Is this still true?"));
    ContentDraft draft = draftWithMoved(admin, article, asked);
    create(admin, article, comment("Since when?").withAnchor(anchor(DRAFT_WORDS)));

    admin.create(
        draftPath(article) + "/publish",
        new PublishContentDraft().withRevision(draft.getRevision()),
        ContentDraft.class);

    assertEquals(List.of(DRAFT_WORDS, DRAFT_WORDS), quotes(reader, article));
  }

  @Test
  void aCommentOnTheWholeArticleIsForEveryReaderAndStaysWhereItIs(TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    RestClient reader = reader(ns);
    Page article = createArticle(admin, ns);
    draftWithMoved(admin, article, create(admin, article, comment("Is this still true?")));
    InlineReview whole = create(admin, article, comment("Who is this for?").withAnchor(anchor("")));

    ContentDraft draft = draftWithMoved(admin, article, whole);
    List<String> shownBeforePublishing = quotes(reader, article);
    admin.create(
        draftPath(article) + "/publish",
        new PublishContentDraft().withRevision(draft.getRevision()),
        ContentDraft.class);

    assertEquals(List.of("", "five days"), shownBeforePublishing);
    assertEquals(List.of("", DRAFT_WORDS), quotes(reader, article));
  }

  @Test
  void aDiscardedDraftLeavesACommentOnThePublishedWords(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);
    draftWithMoved(admin, article, create(admin, article, comment("Is this still true?")));

    admin.rawDelete(draftPath(article)).close();

    assertEquals(List.of("five days"), quotes(admin, article));
  }

  @Test
  void anotherDomainsReaderSeesNoComments(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = RestrictedCallers.domain(ns, "finance");
    Domain retail = RestrictedCallers.domain(ns, "retail");
    Page article =
        admin.create(
            PAGES, article(ns).withDomains(List.of(finance.getFullyQualifiedName())), Page.class);
    create(admin, article, comment("Is this still true?"));
    RestClient outsider =
        client(RestrictedCallers.of(RestrictedCallers.domainOnlyUser(ns, retail)));

    HttpResponseException refused =
        assertThrows(HttpResponseException.class, () -> list(outsider, article));

    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
  }

  @Test
  void openReviewsAreCountedOnlyForArticlesTheReaderCanOpen(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = RestrictedCallers.domain(ns, "finance");
    Domain retail = RestrictedCallers.domain(ns, "retail");
    Page readable = createIn(admin, ns, "readable", retail);
    Page blocked = createIn(admin, ns, "blocked", finance);
    InlineReview resolved = create(admin, readable, comment("Is this still true?"));
    decide(admin, readable, resolved, InlineReviewStatus.RESOLVED, null);
    create(admin, readable, comment("Which days?"));
    create(admin, readable, suggestThreeDays());
    create(admin, blocked, comment("Is this still true?"));
    RestClient reader = client(RestrictedCallers.of(RestrictedCallers.domainOnlyUser(ns, retail)));

    assertEquals(List.of(2), openCounts(reader, readable));
    assertEquals(List.of(), openCounts(reader, blocked));
    assertEquals(List.of(2), openCounts(reader, readable, blocked));
  }

  @ParameterizedTest
  @MethodSource("incompleteRequests")
  void anIncompleteRequestIsRefused(IncompleteRequest incomplete, TestNamespace ns)
      throws Exception {
    RestClient admin = RestClient.admin();
    Page article = createArticle(admin, ns);

    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class, () -> create(admin, article, incomplete.request()));

    assertEquals(BAD_REQUEST, refused.getStatusCode(), refused.getMessage());
  }

  record IncompleteRequest(String missing, CreateInlineReview request) {}

  static Stream<IncompleteRequest> incompleteRequests() {
    return Stream.of(
        new IncompleteRequest("a comment's message", comment(" ")),
        new IncompleteRequest(
            "the words of a comment", comment("Why?").withAnchor(anchor("").withPrefix("take "))),
        new IncompleteRequest(
            "anything to change", suggestThreeDays().withAnchor(anchor("")).withReplacement("")),
        new IncompleteRequest("the suggested text", suggestThreeDays().withReplacement(null)),
        new IncompleteRequest(
            "a place between blocks", suggestHeading().withAnchor(anchor("five"))));
  }

  /** An agent acting for a person who may edit articles. */
  static RestClient agentOfAnEditor(TestNamespace ns) {
    return agentOf(RestrictedCallers.ordinary(ns), ns);
  }

  private static RestClient agentOf(Caller person, TestNamespace ns) {
    User user = SdkClients.adminClient().users().getByName(person.label());
    return client(RestrictedCallers.impersonating(ns, user));
  }

  private static RestClient reader(TestNamespace ns) {
    return client(RestrictedCallers.of(deniedOnArticles(MetadataOperation.EDIT_DESCRIPTION, ns)));
  }

  /** Someone with the role everyone has, except for one operation on articles. */
  private static User deniedOnArticles(MetadataOperation operation, TestNamespace ns) {
    return DenyPolicyPrincipals.userDeniedWhen(
        ns.shortPrefix("reader"), "page", operation, "true", ns);
  }

  private static RestClient client(Caller caller) {
    RestClient rest = RestClient.forToken(caller.token());
    return caller.impersonate() == null
        ? rest
        : rest.withHeader(ImpersonatingClients.IMPERSONATE_HEADER, caller.impersonate());
  }

  private static CreatePage article(TestNamespace ns) {
    return new CreatePage()
        .withName(ns.prefix("refunds"))
        .withDescription(PUBLISHED)
        .withPageType(PageType.ARTICLE)
        .withPage(new Article());
  }

  private static Page createArticle(RestClient rest, TestNamespace ns)
      throws HttpResponseException {
    return rest.create(PAGES, article(ns).withOwners(List.of(user("admin"))), Page.class);
  }

  private static Page createOwnedBy(EntityReference owner, TestNamespace ns)
      throws HttpResponseException {
    return RestClient.admin().create(PAGES, article(ns).withOwners(List.of(owner)), Page.class);
  }

  private static EntityReference user(String name) {
    return SdkClients.adminClient().users().getByName(name).getEntityReference();
  }

  private static Team team(TestNamespace ns) {
    Team team =
        SdkClients.adminClient()
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.shortPrefix("owners"))
                    .withTeamType(CreateTeam.TeamType.GROUP));
    return ns.trackRoot(Entity.TEAM, team);
  }

  private static User memberOf(Team team, TestNamespace ns) {
    String name = ns.shortPrefix("member");
    User member =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withTeams(List.of(team.getId())));
    return ns.trackRoot(Entity.USER, member);
  }

  private static int refusal(Executable request) {
    return assertThrows(HttpResponseException.class, request).getStatusCode();
  }

  private static int status(Executable request) {
    int status = OK;
    try {
      request.execute();
    } catch (HttpResponseException refused) {
      status = refused.getStatusCode();
    } catch (Throwable unexpected) {
      throw new AssertionError(unexpected);
    }
    return status;
  }

  private static Page createIn(RestClient rest, TestNamespace ns, String name, Domain domain)
      throws HttpResponseException {
    return rest.create(
        PAGES,
        article(ns).withName(ns.prefix(name)).withDomains(List.of(domain.getFullyQualifiedName())),
        Page.class);
  }

  private static InlineReviewAnchor anchor(String quote) {
    return new InlineReviewAnchor().withQuote(quote);
  }

  private static CreateInlineReview comment(String message) {
    return new CreateInlineReview()
        .withKind(InlineReviewKind.COMMENT)
        .withAnchor(anchor("five days"))
        .withMessage(message);
  }

  private static CreateInlineReview suggestThreeDays() {
    return new CreateInlineReview()
        .withKind(InlineReviewKind.SUGGESTION)
        .withAnchor(anchor("five"))
        .withReplacement("three")
        .withMessage("The policy changed");
  }

  private static CreateInlineReview suggestHeading() {
    return new CreateInlineReview()
        .withKind(InlineReviewKind.SUGGESTION)
        .withAnchor(anchor("").withPrefix(PUBLISHED))
        .withReplacement("<h2>Exceptions</h2>")
        .withReplacementType(InlineReviewReplacementType.BLOCKS);
  }

  private static SaveContentDraft edit(ContentDraft editedFrom, String content) {
    return new SaveContentDraft()
        .withContent(content)
        .withRevision(editedFrom.getRevision())
        .withBase(editedFrom.getBase());
  }

  private static String path(Page article) {
    return "v1/inlineReviews/page/" + article.getId();
  }

  private static String draftPath(Page article) {
    return "v1/contentDrafts/page/" + article.getId();
  }

  /** One with nothing open, or that the caller may not read, is left out. */
  private static List<Integer> openCounts(RestClient rest, Page... articles)
      throws HttpResponseException {
    String ids =
        Arrays.stream(articles)
            .map(article -> "entityId=" + article.getId())
            .collect(Collectors.joining("&"));
    List<OpenReviewCount> counts =
        JsonUtils.readValue(
            rest.get("v1/inlineReviews/page/openCounts?" + ids, String.class),
            new TypeReference<>() {});
    return counts.stream().map(OpenReviewCount::getCount).toList();
  }

  private static ContentDraft draft(RestClient rest, Page article) throws HttpResponseException {
    return rest.get(draftPath(article), ContentDraft.class);
  }

  private static InlineReview create(RestClient rest, Page article, CreateInlineReview request)
      throws HttpResponseException {
    return rest.create(path(article), request, InlineReview.class);
  }

  private static void reply(RestClient rest, Page article, InlineReview review, String message)
      throws HttpResponseException {
    rest.create(
        path(article) + "/" + review.getId() + "/replies",
        new CreateInlineReviewReply().withMessage(message),
        InlineReview.class);
  }

  private static void askAgent(RestClient rest, Page article, InlineReview comment)
      throws HttpResponseException {
    rest.create(
        path(article) + "/" + comment.getId() + "/agentSuggestion", null, InlineReview[].class);
  }

  private static InlineReviewDecision decide(
      RestClient rest,
      Page article,
      InlineReview review,
      InlineReviewStatus status,
      SaveContentDraft text)
      throws HttpResponseException {
    return rest.update(
        path(article) + "/decisions",
        new DecideInlineReviews()
            .withIds(List.of(review.getId()))
            .withStatus(status)
            .withDraft(text),
        InlineReviewDecision.class);
  }

  private static List<InlineReview> list(RestClient rest, Page article)
      throws HttpResponseException {
    return JsonUtils.readValue(rest.get(path(article), String.class), new TypeReference<>() {});
  }

  /** Saves a draft with other words, which the comment moves along to. */
  private static ContentDraft draftWithMoved(RestClient rest, Page article, InlineReview comment)
      throws HttpResponseException {
    return rest.update(
        draftPath(article),
        edit(draft(rest, article), DRAFTED)
            .withMovedReviews(
                List.of(
                    new MovedInlineReview()
                        .withId(comment.getId())
                        .withAnchor(anchor(DRAFT_WORDS)))),
        ContentDraft.class);
  }

  private static List<String> quotes(RestClient rest, Page article) throws HttpResponseException {
    return list(rest, article).stream()
        .map(review -> review.getAnchor().getQuote())
        .sorted()
        .toList();
  }

  private static List<InlineReviewStatus> statuses(RestClient rest, Page article)
      throws HttpResponseException {
    return list(rest, article).stream().map(InlineReview::getStatus).toList();
  }
}
