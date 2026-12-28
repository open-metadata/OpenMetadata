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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.sdk.test.util.TestNamespaceExtension;

/** Someone who can't open an article can still ask the people who decide about it. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class KnowledgePageAccessRequestIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String REASON = "I audit chargebacks.";
  private static final int ACCEPTED = 202;
  private static final int BAD_REQUEST = 400;
  private static final int FORBIDDEN = 403;

  @Test
  void theOwnersOfABlockedArticleAreAsked(TestNamespace ns) throws Exception {
    User owner = createUser(ns, "owner", List.of());
    Domain retail = createDomain(ns, "retail", null);
    Page article = createArticle(ns, retail, owner);
    User outsider = createOutsider(ns);
    RestClient asker = clientFor(outsider);

    int answer = askForAccess(asker, article.getFullyQualifiedName());

    assertEquals(FORBIDDEN, readStatus(asker, article));
    assertEquals(ACCEPTED, answer);
    JsonNode request = onlyMention(owner);
    assertTrue(request.get("message").asText().endsWith(REASON), request.toString());
    assertEquals(outsider.getId().toString(), request.at("/createdBy/id").asText());
    assertEquals(article.getId().toString(), request.at("/entityRef/id").asText());
  }

  @Test
  void theDomainsOwnersAreAskedWhenTheArticleHasNone(TestNamespace ns) throws Exception {
    User domainOwner = createUser(ns, "domain-owner", List.of());
    Domain retail = createDomain(ns, "retail", domainOwner);
    Page article = createArticle(ns, retail, null);

    askForAccess(clientFor(createOutsider(ns)), article.getFullyQualifiedName());

    JsonNode request = onlyMention(domainOwner);
    assertEquals(article.getId().toString(), request.at("/entityRef/id").asText());
  }

  @Test
  void theAnswerDoesNotSayThatAnArticleDoesNotExist(TestNamespace ns) {
    RestClient asker = clientFor(createOutsider(ns));

    assertEquals(ACCEPTED, askForAccess(asker, ns.prefix("nowhere")));
  }

  @Test
  void aReasonThatIsTooLongDoesNotSayWhetherTheArticleExists(TestNamespace ns) throws Exception {
    User owner = createUser(ns, "owner", List.of());
    Page article = createArticle(ns, createDomain(ns, "retail", null), owner);
    RestClient asker = clientFor(createOutsider(ns));
    String tooLong = "a".repeat(10_000);

    assertEquals(BAD_REQUEST, askForAccess(asker, article.getFullyQualifiedName(), tooLong));
    assertEquals(BAD_REQUEST, askForAccess(asker, ns.prefix("nowhere"), tooLong));
  }

  /** Whoever a message mentions is sent it, with the name of the article. */
  @Test
  void aReasonThatMentionsSomeoneIsRefusedWhetherTheArticleExistsOrNot(TestNamespace ns)
      throws Exception {
    User owner = createUser(ns, "owner", List.of());
    Page article = createArticle(ns, createDomain(ns, "retail", null), owner);
    User outsider = createOutsider(ns);
    RestClient asker = clientFor(outsider);
    String mention = "<#E::user::" + outsider.getFullyQualifiedName() + ">";

    assertEquals(BAD_REQUEST, askForAccess(asker, article.getFullyQualifiedName(), mention));
    assertEquals(BAD_REQUEST, askForAccess(asker, ns.prefix("nowhere"), mention));
  }

  private static int askForAccess(RestClient asker, String fqn) {
    return askForAccess(asker, fqn, REASON);
  }

  private static int askForAccess(RestClient asker, String fqn, String reason) {
    String path =
        PAGES + "/name/" + URLEncoder.encode(fqn, StandardCharsets.UTF_8) + "/accessRequests";
    try (Response response = asker.rawPost(path, Map.of("reason", reason))) {
      return response.getStatus();
    }
  }

  private static int readStatus(RestClient reader, Page article) {
    return assertThrows(
            HttpResponseException.class,
            () -> reader.get(PAGES + "/" + article.getId(), Page.class))
        .getStatusCode();
  }

  private static JsonNode onlyMention(User person) throws HttpResponseException {
    JsonNode mentions =
        clientFor(person)
            .get("v1/conversations?filterType=MENTIONS&userId=" + person.getId(), JsonNode.class)
            .get("data");
    assertEquals(1, mentions.size(), mentions.toString());
    return mentions.get(0);
  }

  private static Page createArticle(TestNamespace ns, Domain domain, User owner)
      throws HttpResponseException {
    List<EntityReference> owners = owner == null ? null : List.of(owner.getEntityReference());
    return RestClient.admin()
        .create(
            PAGES,
            new CreatePage()
                .withName(ns.prefix("chargebacks"))
                .withPageType(PageType.ARTICLE)
                .withPage(new Article())
                .withOwners(owners)
                .withDomains(List.of(domain.getFullyQualifiedName())),
            Page.class);
  }

  private static Domain createDomain(TestNamespace ns, String name, User owner) {
    List<EntityReference> owners = owner == null ? null : List.of(owner.getEntityReference());
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Access request test")
                .withOwners(owners));
  }

  private static User createOutsider(TestNamespace ns) {
    Role domainOnly = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    return createUser(ns, "outsider", List.of(domainOnly));
  }

  private static User createUser(TestNamespace ns, String name, List<Role> roles) {
    String userName = ns.shortPrefix(name);
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@test.openmetadata.org")
                .withRoles(roles.stream().map(Role::getId).toList()));
  }

  private static RestClient clientFor(User user) {
    return RestClient.forUser(user.getEmail(), new String[] {});
  }
}
