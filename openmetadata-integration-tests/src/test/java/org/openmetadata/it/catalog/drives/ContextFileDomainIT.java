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

package org.openmetadata.it.catalog.drives;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.BulkApi;
import org.openmetadata.schema.api.context.CreateContextMemory;
import org.openmetadata.schema.api.data.CreateContextFile;
import org.openmetadata.schema.api.data.CreateFolder;
import org.openmetadata.schema.api.data.MoveContextFileRequest;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileType;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.sdk.test.util.TestNamespaceExtension;

/** A document and a sub-folder are in the domain of the folder that holds them. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class ContextFileDomainIT {

  private static final String FOLDERS = "v1/contextCenter/drive/folders";
  private static final String FILES = "v1/contextCenter/drive/files";
  private static final String MEMORIES = "v1/contextCenter/memories";
  private static final int OK = 200;
  private static final int FORBIDDEN = 403;

  @Test
  void aNewFileAndSubFolderTakeTheirFoldersDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Folder folder = createFolder(admin, ns.prefix("reports"), null, finance);

    Folder subFolder = createFolder(admin, ns.prefix("monthly"), folder, null);
    ContextFile file = admin.create(FILES, file(ns.prefix("may"), subFolder), ContextFile.class);

    assertEquals(Set.of(finance.getId()), folderDomainIds(admin, subFolder));
    assertEquals(Set.of(finance.getId()), fileDomainIds(admin, file));
  }

  @Test
  void aFileCannotBeAddedToAnotherDomainsFolder(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Folder own = createFolder(admin, ns.prefix("own"), null, finance);
    Folder other = createFolder(admin, ns.prefix("other"), null, retail);
    RestClient member = domainOnlyUser(ns, "member", finance);

    ContextFile allowed = member.create(FILES, file(ns.prefix("allowed"), own), ContextFile.class);
    HttpResponseException refused =
        assertThrows(
            HttpResponseException.class,
            () -> member.create(FILES, file(ns.prefix("refused"), other), ContextFile.class));

    assertEquals(Set.of(finance.getId()), fileDomainIds(admin, allowed));
    assertEquals(FORBIDDEN, refused.getStatusCode(), refused.getMessage());
  }

  @Test
  void aMovedFileTakesItsNewFoldersDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Folder from = createFolder(admin, ns.prefix("from"), null, finance);
    Folder to = createFolder(admin, ns.prefix("to"), null, retail);
    ContextFile file = admin.create(FILES, file(ns.prefix("may"), from), ContextFile.class);

    assertEquals(OK, moveStatus(admin, file, to));

    assertEquals(Set.of(retail.getId()), fileDomainIds(admin, file));
  }

  @Test
  void aFileCannotBeMovedIntoADomainItsEditorDoesNotHold(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Folder from = createFolder(admin, ns.prefix("from"), null, finance);
    Folder to = createFolder(admin, ns.prefix("to"), null, retail);
    RestClient member = domainOnlyUser(ns, "member", finance);
    ContextFile file = member.create(FILES, file(ns.prefix("may"), from), ContextFile.class);

    assertEquals(FORBIDDEN, moveStatus(member, file, to));

    assertEquals(Set.of(finance.getId()), fileDomainIds(admin, file));
  }

  @Test
  void aFoldersNewDomainReachesEverythingInIt(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Folder folder = createFolder(admin, ns.prefix("reports"), null, finance);
    Folder subFolder = createFolder(admin, ns.prefix("monthly"), folder, null);
    ContextFile file = admin.create(FILES, file(ns.prefix("may"), subFolder), ContextFile.class);

    setDomain(admin, folder, retail);

    assertEquals(Set.of(retail.getId()), folderDomainIds(admin, subFolder));
    assertEquals(Set.of(retail.getId()), fileDomainIds(admin, file));
  }

  @Test
  void aFileABotMovesTakesItsNewFoldersDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Folder from = createFolder(admin, ns.prefix("from"), null, finance);
    Folder to = createFolder(admin, ns.prefix("to"), null, retail);
    ContextFile file = admin.create(FILES, file(ns.prefix("may"), from), ContextFile.class);

    assertEquals(OK, moveStatus(RestClient.forToken(BulkApi.botToken()), file, to));

    assertEquals(Set.of(retail.getId()), fileDomainIds(admin, file));
  }

  @Test
  void aMemoryFollowsItsFileIntoTheNewDomain(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Folder from = createFolder(admin, ns.prefix("from"), null, finance);
    Folder to = createFolder(admin, ns.prefix("to"), null, retail);
    ContextFile file = admin.create(FILES, file(ns.prefix("may"), from), ContextFile.class);
    ContextMemory memory =
        admin.create(
            MEMORIES,
            new CreateContextMemory()
                .withName(ns.prefix("grace"))
                .withQuestion("How long is the grace period?")
                .withAnswer("Ten days")
                .withPrimaryEntity(file.getEntityReference()),
            ContextMemory.class);

    assertEquals(OK, moveStatus(admin, file, to));

    assertEquals(
        Set.of(retail.getId()),
        ids(admin.getById(MEMORIES, memory.getId(), "domains", ContextMemory.class).getDomains()));
  }

  @Test
  void anOpenFileDoesNotNameTheFolderItsReaderMayNotOpen(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Folder folder = createFolder(admin, ns.prefix("reports"), null, null);
    ContextFile open = admin.create(FILES, file(ns.prefix("may"), folder), ContextFile.class);
    setDomain(admin, folder, retail);
    RestClient member = domainOnlyUser(ns, "member", finance);

    ContextFile shown = member.getById(FILES, open.getId(), "folder", ContextFile.class);

    assertNull(shown.getFolder());
    assertEquals(
        folder.getId(),
        admin.getById(FILES, open.getId(), "folder", ContextFile.class).getFolder().getId());
  }

  @Test
  void theLastChangeDoesNotNameTheFolderItsReaderMayNotOpen(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Folder closed = createFolder(admin, ns.prefix("reports"), null, createDomain(ns, "retail"));
    Folder shared = createFolder(admin, ns.prefix("shared"), null, finance);
    ContextFile file = admin.create(FILES, file(ns.prefix("may"), closed), ContextFile.class);
    assertEquals(OK, moveStatus(admin, file, shared));
    RestClient member = domainOnlyUser(ns, "member", finance);

    String read = FILES + "/" + file.getId();
    assertTrue(admin.get(read, String.class).contains(closed.getId().toString()));
    assertFalse(member.get(read, String.class).contains(closed.getId().toString()));
  }

  @Test
  void theAnswerToAMoveDoesNotNameTheFolderItsEditorMayNotOpen(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Domain finance = createDomain(ns, "finance");
    Folder closed = createFolder(admin, ns.prefix("reports"), null, null);
    Folder shared = createFolder(admin, ns.prefix("shared"), null, null);
    RestClient owner = domainOnlyUser(ns, "owner", finance);
    EntityReference self = owner.get("v1/users/loggedInUser", User.class).getEntityReference();
    ContextFile file =
        admin.create(
            FILES, file(ns.prefix("may"), closed).withOwners(List.of(self)), ContextFile.class);
    setDomain(admin, closed, createDomain(ns, "retail"));

    ContextFile moved =
        owner.update(
            FILES + "/" + file.getId() + "/move",
            new MoveContextFileRequest().withFolder(shared.getEntityReference()),
            ContextFile.class);

    assertEquals(shared.getId(), moved.getFolder().getId());
    assertFalse(JsonUtils.pojoToJson(moved).contains(closed.getId().toString()));
    assertTrue(
        admin.get(FILES + "/" + file.getId(), String.class).contains(closed.getId().toString()));
  }

  private static Domain createDomain(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Context file domain test"));
  }

  private static RestClient domainOnlyUser(TestNamespace ns, String name, Domain domain) {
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
                .withDomains(List.of(domain.getFullyQualifiedName())));
    return RestClient.forUser(email, new String[] {});
  }

  private static Folder createFolder(RestClient rest, String name, Folder parent, Domain domain)
      throws HttpResponseException {
    CreateFolder create =
        new CreateFolder()
            .withName(name)
            .withParent(parent == null ? null : parent.getFullyQualifiedName())
            .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName()));
    return rest.create(FOLDERS, create, Folder.class);
  }

  private static void setDomain(RestClient rest, Folder folder, Domain domain)
      throws HttpResponseException {
    Folder stored = rest.getById(FOLDERS, folder.getId(), "domains", Folder.class);
    String original = JsonUtils.pojoToJson(stored);
    stored.setDomains(List.of(domain.getEntityReference()));
    rest.patch(FOLDERS, folder.getId(), original, stored, Folder.class);
  }

  private static CreateContextFile file(String name, Folder folder) {
    return new CreateContextFile()
        .withName(name)
        .withFileType(ContextFileType.PDF)
        .withFolder(folder.getFullyQualifiedName())
        .withProcessingStatus(ProcessingStatus.Uploaded);
  }

  private static int moveStatus(RestClient rest, ContextFile file, Folder folder) {
    MoveContextFileRequest request =
        new MoveContextFileRequest().withFolder(folder.getEntityReference());
    try (Response response = rest.rawPut(FILES + "/" + file.getId() + "/move", request)) {
      return response.getStatus();
    }
  }

  private static Set<UUID> folderDomainIds(RestClient rest, Folder folder)
      throws HttpResponseException {
    return ids(rest.getById(FOLDERS, folder.getId(), "domains", Folder.class).getDomains());
  }

  private static Set<UUID> fileDomainIds(RestClient rest, ContextFile file)
      throws HttpResponseException {
    return ids(rest.getById(FILES, file.getId(), "domains", ContextFile.class).getDomains());
  }

  private static Set<UUID> ids(List<EntityReference> references) {
    return references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
