/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.governance.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.ChangeRequestITSupport.INCLUDE_DESCRIPTION;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitOpenApprovalTask;
import static org.openmetadata.it.tests.ChangeRequestITSupport.deployHookWorkflowFor;
import static org.openmetadata.it.tests.ChangeRequestITSupport.filterScopedTo;
import static org.openmetadata.it.tests.ChangeRequestITSupport.resolveAs;

import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.OwnedUser;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.PublishContentDraft;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.service.Entity;

/** A published draft that an approval workflow holds stays a draft until it is approved. */
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
class ChangeRequestArticleDraftIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String PUBLISHED = "Refunds take five days.";
  private static final String DRAFTED = "Refunds take 5 days.";
  private static final Duration APPLIED_WITHIN = Duration.ofSeconds(120);
  private static final Duration APPLY_POLL = Duration.ofSeconds(2);

  private final RestClient admin = RestClient.admin();

  // The article's owner, who reviews; without one the review approves itself.
  private OwnedUser owner;
  private Page article;

  @BeforeEach
  void createAnArticleWhoseTextNeedsApproval(TestNamespace ns) throws Exception {
    owner = OwnedUser.createAllowAll(ns, "owner");
    article =
        admin.create(
            PAGES,
            new CreatePage()
                .withName(ns.shortPrefix("refunds"))
                .withDescription(PUBLISHED)
                .withPageType(PageType.ARTICLE)
                .withPage(new Article())
                .withOwners(List.of(owner.ref())),
            Page.class);
    deployHookWorkflowFor(
        ns,
        Entity.PAGE,
        INCLUDE_DESCRIPTION,
        "",
        filterScopedTo(Entity.PAGE, article.getFullyQualifiedName()));
  }

  @Test
  void anApprovedDraftIsNoLongerADraftAndTheNextOneCanBePublished() throws Exception {
    ContentDraft waiting = save(DRAFTED);
    publish(waiting);
    assertEquals(PUBLISHED, publishedText());
    assertEquals(waiting.getRevision(), draft().getRevision());

    approve();
    Awaitility.await("draft of article " + article.getId() + " is settled")
        .atMost(APPLIED_WITHIN)
        .pollInterval(APPLY_POLL)
        .untilAsserted(() -> assertNull(draft().getRevision()));

    assertEquals(DRAFTED, publishedText());
    publish(save("Refunds take 5 working days."));
  }

  private ContentDraft draft() throws Exception {
    return admin.get(draftPath(), ContentDraft.class);
  }

  private ContentDraft save(String content) throws Exception {
    return admin.update(
        draftPath(),
        new SaveContentDraft().withContent(content).withBase(draft().getBase()),
        ContentDraft.class);
  }

  private void publish(ContentDraft draft) {
    try (Response response =
        admin.rawPost(
            draftPath() + "/publish",
            new PublishContentDraft().withRevision(draft.getRevision()))) {
      assertEquals(
          Response.Status.ACCEPTED.getStatusCode(),
          response.getStatus(),
          response.readEntity(String.class));
    }
  }

  private void approve() {
    resolveAs(
        owner.client(),
        awaitOpenApprovalTask(article.getFullyQualifiedName()),
        "approve",
        TaskResolutionType.Approved,
        null);
  }

  private String publishedText() throws Exception {
    return admin.getById(PAGES, article.getId(), "", Page.class).getDescription();
  }

  private String draftPath() {
    return "v1/contentDrafts/page/" + article.getId();
  }
}
