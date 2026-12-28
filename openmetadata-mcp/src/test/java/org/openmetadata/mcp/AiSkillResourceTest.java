package org.openmetadata.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.mcp.tools.DefaultToolContext;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.AISkillRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

class AiSkillResourceTest {
  private static final String FQN = "\"review/+/50% off? #β\"";
  private static final String PATH = "references/β + %2F?#.txt";
  private static final String BODY = "# Review\r\n\nRead the [guide](./guide.md).\n";
  private static final McpTransportContext READER =
      McpTransportContext.create(Map.of("Authorization", "reader"));
  private final AtomicReference<AISkill> published =
      new AtomicReference<>(
          new AISkill()
              .withId(UUID.randomUUID())
              .withVersion(0.2)
              .withInstructions(BODY)
              .withFiles(List.of(new AISkillFile().withPath(PATH).withContent(BODY))));

  @Test
  void templatesAndLatestEntryPointsReturnExactSmallFiles() {
    var handler = handler();
    var templates =
        (McpSchema.ListResourceTemplatesResult)
            request(handler, READER, "resources/templates/list", Map.of()).result();
    assertThat(templates.resourceTemplates())
        .extracting(McpSchema.ResourceTemplate::uriTemplate)
        .containsExactlyInAnyOrder(
            "openmetadata://ai-skill-instructions/{fqn}",
            "openmetadata://ai-skill-manifest/{fqn}/{offset}",
            "openmetadata://ai-skill-file/{fqn}/{path}",
            "openmetadata://ai-skill-release-manifest/{fqn}/{revision}/{offset}",
            "openmetadata://ai-skill-release-file/{fqn}/{revision}/{path}/{offset}");
    var manifest = manifest(handler);
    var alias =
        request(
            handler,
            READER,
            "resources/read",
            Map.of("uri", AiSkillResource.INSTRUCTIONS.uriFor(FQN)));
    var meta =
        JsonUtils.readTree(
                JsonUtils.pojoToJson(((McpSchema.ReadResourceResult) alias.result()).meta()))
            .required("org.openmetadata/skill");
    assertThat(meta.required("manifestUri")).isEqualTo(manifest.required("manifestUri"));
    assertThat(meta.required("digest")).isEqualTo(manifest.required("instructionsDigest"));
    for (String uri :
        List.of(
            AiSkillResource.INSTRUCTIONS.uriFor(FQN),
            manifest.required("instructionsUri").asText())) {
      assertThat(read(handler, uri))
          .isEqualTo(
              McpSchema.TextResourceContents.builder(uri, BODY).mimeType("text/markdown").build());
    }
    for (String uri :
        List.of(AiSkillResource.FILE.uriFor(FQN, PATH), manifest.at("/files/0/uri").asText())) {
      assertThat(read(handler, uri))
          .isEqualTo(
              McpSchema.TextResourceContents.builder(uri, BODY).mimeType("text/plain").build());
    }
    assertThat(JsonUtils.readTree(read(handler, manifest.required("manifestUri").asText()).text()))
        .isEqualTo(manifest);
  }

  @Test
  void boundedReadsReconstructApprovedUtf8AndRejectEverySupersededAddress() throws Exception {
    String instructions = "prefix:" + "🦉\\\"\r\n\u0001x".repeat(8191) + "!";
    assertThat(instructions.length()).isEqualTo(65_536);
    String file = instructions.substring(0, 16_382) + "\r\n";
    var files =
        List.of(
            new AISkillFile().withPath(PATH).withContent(file).withSizeBytes(1),
            new AISkillFile().withPath("b"),
            new AISkillFile().withPath("c"),
            new AISkillFile().withPath("d"),
            new AISkillFile().withPath("e"));
    published.get().withInstructions(instructions).withFiles(files);
    var manager = SecurityConfigurationManager.getInstance();
    var previous = SecurityConfigurationManager.getCurrentMcpConfig();
    try {
      manager.setCurrentMcpConfig(new MCPConfiguration().withMaxResponseChars(25_000));
      var handler = handler();
      var manifest = manifest(handler);
      var entry = manifest.at("/files/0");
      String revision = manifest.required("revision").asText();
      String instructionsUri = manifest.required("instructionsUri").asText();
      String fileUri = entry.required("uri").asText();
      assertToolsResumeSameText(handler, instructionsUri, revision);
      String nextUri = recover(handler, instructionsUri, instructions, revision);
      recover(handler, fileUri, file, revision);
      assertThat(manifest.required("instructionsDigest").asText()).isEqualTo(digest(instructions));
      assertThat(manifest.required("instructionsSizeBytes").asInt())
          .isEqualTo(instructions.getBytes(StandardCharsets.UTF_8).length);
      assertThat(entry.required("digest").asText()).isEqualTo(digest(file));
      assertThat(entry.required("sizeBytes").asInt())
          .isEqualTo(file.getBytes(StandardCharsets.UTF_8).length);
      assertThat(manifest.at("/files/1").hasNonNull("digest")).isFalse();

      assertSupersededReadsFail(handler, manifest, nextUri);
    } finally {
      manager.setCurrentMcpConfig(previous);
    }
  }

  private static void assertToolsResumeSameText(
      McpStatelessServerHandler handler, String instructionsUri, String revision) {
    var content = tool(handler, Map.of("include", List.of("content"))).required("content");
    assertThat(content.required("nextUri").asText()).isEqualTo(instructionsUri);
    var toolPage =
        tool(
            handler,
            Map.of(
                "include",
                List.of("skillPackage"),
                "skillFilePath",
                "SKILL.md",
                "skillRevision",
                revision));
    var aliasPage =
        JsonUtils.readTree(read(handler, AiSkillResource.INSTRUCTIONS.uriFor(FQN)).text());
    assertThat(toolPage).isEqualTo(aliasPage);
    var resumed =
        tool(
            handler,
            Map.of(
                "include",
                List.of("skillPackage"),
                "skillFilePath",
                "SKILL.md",
                "skillRevision",
                revision,
                "skillTextOffset",
                toolPage.required("nextOffset").asInt()));
    assertThat(resumed)
        .isEqualTo(JsonUtils.readTree(read(handler, toolPage.required("nextUri").asText()).text()));
  }

  private void assertSupersededReadsFail(
      McpStatelessServerHandler handler, JsonNode manifest, String nextUri) {
    published.get().withVersion(0.5).withInstructions("replacement instructions");
    for (String stale :
        List.of(
            manifest.required("instructionsUri").asText(),
            manifest.at("/files/0/uri").asText(),
            nextUri,
            manifest.required("manifestUri").asText(),
            manifest.required("nextUri").asText())) {
      var response = request(handler, READER, "resources/read", Map.of("uri", stale));
      assertThat(response.error().code()).isEqualTo(-32002);
      assertThat(response.result()).isNull();
    }
    assertThat(read(handler, AiSkillResource.INSTRUCTIONS.uriFor(FQN)).text())
        .isEqualTo("replacement instructions");
    published.get().withVersion(0.2).withId(UUID.randomUUID());
    assertThat(
            request(
                    handler,
                    READER,
                    "resources/read",
                    Map.of("uri", manifest.at("/files/0/uri").asText()))
                .error()
                .code())
        .isEqualTo(-32002);
  }

  private static String recover(
      McpStatelessServerHandler handler, String uri, String expected, String revision)
      throws Exception {
    StringBuilder body = new StringBuilder();
    String firstContinuation = null;
    int pages = 0;
    do {
      var contents = read(handler, uri);
      assertThat(contents.mimeType()).isEqualTo("application/json");
      var page = JsonUtils.readTree(contents.text());
      assertThat(page.required("revision").asText()).isEqualTo(revision);
      assertThat(page.required("digest").asText()).isEqualTo(digest(expected));
      String text = page.required("text").asText();
      assertThat(text).isNotEmpty();
      assertThat(
              Character.isLowSurrogate(text.charAt(0))
                  || Character.isHighSurrogate(text.charAt(text.length() - 1)))
          .isFalse();
      body.append(text);
      uri = page.path("nextUri").textValue();
      if (uri != null) {
        assertThat(page.required("nextOffset").asInt()).isEqualTo(body.length());
      }
      if (pages++ == 0) {
        firstContinuation = uri;
      }
      assertThat(pages).isLessThan(100);
    } while (uri != null);
    assertThat(pages).isGreaterThan(1);
    assertThat(body.toString()).isEqualTo(expected);
    return firstContinuation;
  }

  private static String digest(String text) throws Exception {
    return "sha256:"
        + HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void forbiddenAndMissingReadsHaveTheSamePublicError() throws Exception {
    var handler = handler();
    String uri = manifest(handler).required("instructionsUri").asText();
    var denied = request(handler, McpTransportContext.EMPTY, "resources/read", Map.of("uri", uri));
    published.set(null);
    var missing = request(handler, READER, "resources/read", Map.of("uri", uri));
    assertThat(denied.result()).isNull();
    assertThat(denied.error().code()).isEqualTo(-32002);
    assertThat(missing.error().code()).isEqualTo(denied.error().code());
  }

  @Test
  void aRevisionCannotBeSilentlyIgnoredByOtherDetailIncludes() {
    var response =
        request(
            handler(),
            READER,
            "tools/call",
            Map.of(
                "name",
                "get_entity_details",
                "arguments",
                Map.of(
                    "entityType",
                    Entity.AI_SKILL,
                    "fqn",
                    FQN,
                    "include",
                    List.of("content"),
                    "skillRevision",
                    "old")));
    var result = (McpSchema.CallToolResult) response.result();
    assertThat(result.isError()).isTrue();
    assertThat(JsonUtils.getMap(result.structuredContent())).containsEntry("statusCode", 400);
  }

  @Test
  void malformedResourceNamesAreRejectedBeforeReadingTheSkill() {
    var handler = handler();
    for (String uri :
        List.of(
            "openmetadata://ai-skill-instructions/review?other",
            "openmetadata://ai-skill-instructions/review#part",
            "openmetadata://ai-skill-instructions/bad%",
            "openmetadata://ai-skill-release-file/review/r/ref/-1",
            "openmetadata://ai-skill-manifest/review/2147483648")) {
      assertThat(request(handler, READER, "resources/read", Map.of("uri", uri)).error().code())
          .isEqualTo(McpSchema.ErrorCodes.INVALID_PARAMS);
    }
  }

  private static JsonNode tool(McpStatelessServerHandler handler, Map<String, Object> options) {
    var args = new LinkedHashMap<>(options);
    args.put("entityType", Entity.AI_SKILL);
    args.put("fqn", FQN);
    var response =
        request(
            handler, READER, "tools/call", Map.of("name", "get_entity_details", "arguments", args));
    assertThat(response.error()).isNull();
    var result = (McpSchema.CallToolResult) response.result();
    assertThat(result.isError()).isFalse();
    return JsonUtils.readTree(JsonUtils.pojoToJson(result.structuredContent()));
  }

  private JsonNode manifest(McpStatelessServerHandler handler) {
    return JsonUtils.readTree(read(handler, AiSkillResource.MANIFEST.uriFor(FQN, 0)).text());
  }

  private static McpSchema.TextResourceContents read(
      McpStatelessServerHandler handler, String uri) {
    var response = request(handler, READER, "resources/read", Map.of("uri", uri));
    assertThat(response.error()).isNull();
    var result = (McpSchema.ReadResourceResult) response.result();
    assertThat(McpResponseTrim.serializedLength(result))
        .isLessThanOrEqualTo(McpResponseTrim.maxResponseChars());
    assertThat(result.contents()).hasSize(1);
    return (McpSchema.TextResourceContents) result.contents().getFirst();
  }

  private McpStatelessServerHandler handler() {
    var caller = mock(CatalogSecurityContext.class);
    when(caller.getUserPrincipal()).thenReturn(() -> "reader");
    var allowed = mock(Authorizer.class);
    var denied = mock(Authorizer.class);
    doThrow(new AuthorizationException("forbidden")).when(denied).authorize(any(), any(), any());
    var repository = mock(AISkillRepository.class);
    when(repository.getFields("")).thenReturn(Fields.EMPTY_FIELDS);
    when(repository.getByName(
            isNull(), eq(FQN), any(Fields.class), any(RelationIncludes.class), eq(true)))
        .thenAnswer(invocation -> published.get());
    when(repository.getPublishedSkill(any(UUID.class))).thenAnswer(invocation -> published.get());
    McpStatelessServerTransport transport = mock(McpStatelessServerTransport.class);
    McpServer server =
        new McpServer() {
          @Override
          protected SyncToolSpecification getTool(McpSchema.Tool tool) {
            return new SyncToolSpecification(
                tool,
                (context, call) -> {
                  try (var entities = mockStatic(Entity.class)) {
                    entities
                        .when(() -> Entity.getEntityRepository(Entity.AI_SKILL))
                        .thenReturn(repository);
                    var authorizer =
                        "reader".equals(context.get("Authorization")) ? allowed : denied;
                    return new DefaultToolContext()
                        .callTool(authorizer, null, call.name(), caller, call);
                  }
                });
          }
        };
    var sdk =
        server.buildServer(transport, server.buildServerCapabilities(), MCPConfiguration::new);
    server.addToolsToServer(
        sdk,
        McpUtils.getToolProperties("json/data/mcp/tools.json").stream()
            .filter(tool -> tool.name().equals("get_entity_details"))
            .toList());
    var captor = ArgumentCaptor.forClass(McpStatelessServerHandler.class);
    verify(transport).setMcpHandler(captor.capture());
    return captor.getValue();
  }

  private static McpSchema.JSONRPCResponse request(
      McpStatelessServerHandler handler,
      McpTransportContext context,
      String method,
      Map<String, Object> params) {
    return handler.handleRequest(context, new McpSchema.JSONRPCRequest(method, 1, params)).block();
  }
}
