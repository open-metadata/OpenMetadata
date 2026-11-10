package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ADMIN;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITH_SHIPPING;
import static org.openmetadata.it.tests.BusinessProcessFixtures.adding;
import static org.openmetadata.it.tests.BusinessProcessFixtures.bytes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.link;
import static org.openmetadata.it.tests.BusinessProcessFixtures.processes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.publishedLinkedTo;
import static org.openmetadata.it.tests.BusinessProcessFixtures.setting;
import static org.openmetadata.it.tests.BusinessProcessFixtures.sha256;
import static org.openmetadata.it.tests.BusinessProcessFixtures.shown;
import static org.openmetadata.it.tests.BusinessProcessFixtures.user;
import static org.openmetadata.it.util.ApiAssertions.assertNotFound;
import static org.openmetadata.it.util.SearchDocs.awaitDoc;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.tests.BusinessProcessFixtures.Principal;
import org.openmetadata.it.tests.BusinessProcessFixtures.Shown;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.BusinessProcessDraft;
import org.openmetadata.schema.api.data.BusinessProcessUsage;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessCategory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;

/** The search document the list page reads its rows from, and a business process's new name. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class BusinessProcessSearchIT {
  private static final String INDEX = "business_process_search_index";
  private static final String ORDERS = "orders";
  private static final String PUBLISHED = "published";
  private static final String LAST_EDITED_AT = "lastEditedAt";
  private static final String CATEGORY = "processCategory";
  private static final int FIRST_PAGE = 25;

  /** What a row of the list page reads from the search document. */
  private record Row(
      String status, boolean isPublished, int revision, int stepCount, String lastEditedBy) {
    static Row of(JsonNode doc) {
      return new Row(
          doc.path("publicationStatus").asText(),
          doc.path(PUBLISHED).asBoolean(),
          doc.path("revision").asInt(-1),
          doc.path("stepCount").asInt(-1),
          doc.path("lastEditedBy").asText());
    }
  }

  @Test
  void theSearchDocument_followsDraftSavesLinkEditsAndPublishes(TestNamespace ns) {
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();
    Principal owner = user(ns);
    String ownerName = owner.user().getName();
    BusinessProcess process =
        processes()
            .create(
                new CreateBusinessProcess()
                    .withName(ns.prefix("row"))
                    .withOwners(List.of(owner.reference()))
                    .withProcessCategory(BusinessProcessCategory.CORE));
    UUID id = process.getId();

    JsonNode created = awaitDoc(INDEX, id, doc -> doc.has(PUBLISHED));
    assertEquals(new Row("Draft", false, 0, 0, ADMIN), Row.of(created));
    assertEquals("Core", created.path(CATEGORY).asText());
    assertEquals(process.getUpdatedAt(), created.path(LAST_EDITED_AT).asLong());

    BusinessProcessDraft first = owner.processes().saveDraft(id, bytes(ORDER), null);
    JsonNode drafted = awaitDoc(INDEX, id, doc -> ownerName.equals(Row.of(doc).lastEditedBy()));
    assertEquals(new Row("Draft", false, 0, 3, ownerName), Row.of(drafted));
    assertEquals(first.getDraft().getSavedAt(), drafted.path(LAST_EDITED_AT).asLong());

    BusinessProcess published = processes().publish(id, sha256(ORDER));
    JsonNode afterPublish = awaitDoc(INDEX, id, doc -> Row.of(doc).isPublished());
    assertEquals(new Row("Published", true, 1, 3, ADMIN), Row.of(afterPublish));
    assertEquals(published.getUpdatedAt(), afterPublish.path(LAST_EDITED_AT).asLong());

    processes().changeLinks(id, adding(link(ORDERS, table)));
    JsonNode afterLinkEdit = awaitDoc(INDEX, id, doc -> !"Published".equals(Row.of(doc).status()));
    assertEquals(new Row("UnpublishedChanges", true, 1, 3, ADMIN), Row.of(afterLinkEdit));

    BusinessProcessDraft second =
        owner.processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    JsonNode afterSave = awaitDoc(INDEX, id, doc -> ownerName.equals(Row.of(doc).lastEditedBy()));
    assertEquals(new Row("UnpublishedChanges", true, 1, 4, ownerName), Row.of(afterSave));
    assertEquals(second.getDraft().getSavedAt(), afterSave.path(LAST_EDITED_AT).asLong());

    processes().publish(id, sha256(ORDER_WITH_SHIPPING));
    JsonNode republished = awaitDoc(INDEX, id, doc -> Row.of(doc).revision() == 2);
    assertEquals(new Row("Published", true, 2, 4, ADMIN), Row.of(republished));
    assertEquals("Core", republished.path(CATEGORY).asText());
  }

  @Test
  void aRename_keepsTheDraftTheDocumentsAndTheLinks(TestNamespace ns) {
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();
    BusinessProcess process = publishedLinkedTo(ns, "before", table);
    UUID id = process.getId();
    processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    String newName = ns.prefix("after");

    BusinessProcess renamed = processes().patch(id, setting("/name", newName));

    assertEquals(newName, renamed.getName());
    assertEquals(newName, renamed.getFullyQualifiedName());
    assertEquals(id, processes().getByName(newName).getId());
    assertNotFound(() -> processes().getByName(process.getName()), "the name it had");
    assertArrayEquals(bytes(ORDER), processes().getDocument(id));
    assertArrayEquals(bytes(ORDER), processes().getDocument(id, process.getVersion()));
    assertEquals(ORDER_WITH_SHIPPING, processes().getDraft(id).getXml());
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
    BusinessProcessUsage usage =
        processes().getLinkedTo(Entity.TABLE, table.getId(), FIRST_PAGE).getData().getFirst();
    assertEquals(newName, usage.getBusinessProcess().getName());
    assertEquals(newName, usage.getBusinessProcess().getFullyQualifiedName());
    JsonNode doc = awaitDoc(INDEX, id, row -> newName.equals(row.path("name").asText()));
    assertEquals(newName, doc.path("fullyQualifiedName").asText());
    assertEquals(new Row("UnpublishedChanges", true, 1, 4, ADMIN), Row.of(doc));
  }
}
