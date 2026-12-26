package org.openmetadata.it.governance.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.teams.Role;

/** An agent is not told the folder of what its caller may open when the folder is closed to them. */
@ExtendWith(TestNamespaceExtension.class)
class McpSearchArticleFolderIT extends McpTestBase {
  private static final String PAGES = "contextCenter/pages";
  private static final String FOLDERS = "contextCenter/drive/folders";
  private static final String FILES = "contextCenter/drive/files";
  private static final Duration INDEXED_WITHIN = Duration.ofSeconds(60);
  private static final Duration INDEX_POLL = Duration.ofSeconds(1);

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
  }

  @Test
  void aFolderOfAnotherDomainIsNotNamed(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Signs the caller's token with the harness key, which a deployed cluster rejects");
    String retail = createDomain(ns.shortPrefix("retail"));
    String finance = createDomain(ns.shortPrefix("finance"));
    String articleTitle = "Refunds " + ns.shortPrefix("article");
    String folderTitle = "Returns " + ns.shortPrefix("folder");
    JsonNode folder =
        createPage(
            Map.of(
                "name", ns.shortPrefix("folder"),
                "displayName", folderTitle,
                "pageType", "Folder",
                "page", Map.of(),
                "domains", List.of(retail)));
    JsonNode article =
        createPage(
            Map.of(
                "name", ns.shortPrefix("article"),
                "displayName", articleTitle,
                "pageType", "Article",
                "page", Map.of(),
                "parent", Map.of("id", folder.path("id").asText(), "type", "page")));
    removeDomains(PAGES, article);
    String member = createMember(ns.shortPrefix("member"), finance);
    Map<String, Object> search =
        McpTestUtils.createToolCallRequest(
            "search_metadata",
            Map.of("query", articleTitle, "entityType", "page", "fields", "parent", "size", 5));

    // The folder is a hit of its own while search does not apply policies, so only the article's
    // own hit says whether it names the folder.
    Awaitility.await("article " + article.path("id").asText() + " is found with its folder")
        .atMost(INDEXED_WITHIN)
        .pollInterval(INDEX_POLL)
        .untilAsserted(
            () ->
                assertThat(hitOf(article, executeMcpRequest(search)).path("parent"))
                    .isEqualTo(folder.path("name")));

    JsonNode found = hitOf(article, executeMcpRequest(search, "Bearer " + tokenFor(member)));
    assertThat(found.path("displayName").asText()).isEqualTo(articleTitle);
    assertThat(found.has("parent")).isFalse();
    assertThat(detailsOf("page", article, "Bearer " + tokenFor(member)))
        .contains(articleTitle)
        .doesNotContain(folder.path("id").asText(), folderTitle);
  }

  @Test
  void aDocumentFolderOfAnotherDomainIsNotNamed(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Signs the caller's token with the harness key, which a deployed cluster rejects");
    String folderTitle = "Returns " + ns.shortPrefix("folder");
    JsonNode folder =
        post(
            FOLDERS,
            Map.of(
                "name", ns.shortPrefix("folder"),
                "displayName", folderTitle,
                "domains", List.of(createDomain(ns.shortPrefix("retail")))),
            JsonNode.class);
    String folderFqn = folder.path("fullyQualifiedName").asText();
    JsonNode subFolder =
        post(FOLDERS, Map.of("name", ns.shortPrefix("sub"), "parent", folderFqn), JsonNode.class);
    JsonNode file =
        post(
            FILES,
            Map.of("name", ns.shortPrefix("file"), "fileType", "PDF", "folder", folderFqn),
            JsonNode.class);
    removeDomains(FOLDERS, subFolder);
    removeDomains(FILES, file);
    String member = createMember(ns.shortPrefix("member"), createDomain(ns.shortPrefix("finance")));

    assertFolderIsHidden("folder", subFolder, folder, member);
    assertFolderIsHidden("contextFile", file, folder, member);
  }

  /** An admin is told the folder, so its absence for the member is the masking. */
  private void assertFolderIsHidden(
      String entityType, JsonNode entity, JsonNode folder, String member) throws Exception {
    String[] folderNames = {folder.path("id").asText(), folder.path("displayName").asText()};
    assertThat(detailsOf(entityType, entity, authToken)).contains(folderNames);
    assertThat(detailsOf(entityType, entity, "Bearer " + tokenFor(member)))
        .contains(entity.path("name").asText())
        .doesNotContain(folderNames);
  }

  private static void removeDomains(String path, JsonNode entity) throws Exception {
    patch(path + "/" + entity.path("id").asText(), "[{\"op\":\"remove\",\"path\":\"/domains\"}]");
  }

  private static String createDomain(String name) throws Exception {
    return post(
            "domains",
            Map.of(
                "name", name, "domainType", "Aggregate", "description", "Folder names in search"),
            JsonNode.class)
        .path("fullyQualifiedName")
        .asText();
  }

  private static JsonNode createPage(Map<String, Object> page) throws Exception {
    return post(PAGES, page, JsonNode.class);
  }

  private static String createMember(String name, String domain) throws Exception {
    Role domainOnly = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    post(
        "users",
        Map.of(
            "name",
            name,
            "email",
            name + "@test.openmetadata.org",
            "roles",
            List.of(domainOnly.getId()),
            "domains",
            List.of(domain)),
        JsonNode.class);
    return name;
  }

  private String detailsOf(String entityType, JsonNode entity, String token) throws Exception {
    Map<String, Object> details =
        McpTestUtils.createToolCallRequest(
            "get_entity_details",
            Map.of("entityType", entityType, "fqn", entity.path("fullyQualifiedName").asText()));
    return executeMcpRequest(details, token).toString();
  }

  private static JsonNode hitOf(JsonNode article, JsonNode response) throws Exception {
    String text = response.path("result").path("content").path(0).path("text").asText();
    return StreamSupport.stream(OBJECT_MAPPER.readTree(text).path("results").spliterator(), false)
        .filter(hit -> hit.path("name").equals(article.path("name")))
        .findFirst()
        .orElse(MissingNode.getInstance());
  }
}
