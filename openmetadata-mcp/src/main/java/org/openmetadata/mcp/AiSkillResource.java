package org.openmetadata.mcp;

import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncResourceTemplateSpecification;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.ws.rs.core.UriBuilder;
import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.glassfish.jersey.uri.UriComponent;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/** Catalog resource templates backed by the authenticated detail tool callback. */
public enum AiSkillResource {
  INSTRUCTIONS("ai-skill-instructions", "{fqn}", "Latest approved SKILL.md."),
  MANIFEST(
      "ai-skill-manifest",
      "{fqn}/{offset}",
      "Discover the latest approved revision and its pinned links."),
  FILE("ai-skill-file", "{fqn}/{path}", "Latest approved supporting file."),
  RELEASE_MANIFEST(
      "ai-skill-release-manifest",
      "{fqn}/{revision}/{offset}",
      "Manifest page of the specified approved revision."),
  RELEASE_FILE(
      "ai-skill-release-file",
      "{fqn}/{revision}/{path}/{offset}",
      "Approved file text, or a JSON text page with a continuation URI.");

  static final String DETAILS_TOOL = "get_entity_details";
  public static final String PACKAGE_INCLUDE = "skillPackage";
  public static final String FILE_PATH = "skillFilePath";
  public static final String FILE_OFFSET = "skillFileOffset";
  public static final String TEXT_OFFSET = "skillTextOffset";
  public static final String REVISION = "skillRevision";
  public static final String INSTRUCTIONS_PATH = "SKILL.md";

  private final String name;
  private final String uriTemplate;
  private final String description;
  private final int segmentCount;

  AiSkillResource(String name, String path, String description) {
    this.name = name;
    this.uriTemplate = "openmetadata://" + name + "/" + path;
    this.segmentCount = path.split("/").length;
    this.description = description;
  }

  public String uriFor(Object... variables) {
    return UriBuilder.fromUri(uriTemplate).build(variables).toASCIIString();
  }

  SyncResourceTemplateSpecification template(SyncToolSpecification details) {
    var template = McpSchema.ResourceTemplate.builder(uriTemplate, name).description(description);
    if (isManifest()) {
      template.mimeType("application/json");
    }
    return new SyncResourceTemplateSpecification(
        template.build(),
        (context, request) -> {
          String uri = request.uri();
          var call =
              McpSchema.CallToolRequest.builder(DETAILS_TOOL).arguments(arguments(uri)).build();
          return contents(uri, checkedPayload(uri, details.callHandler().apply(context, call)));
        });
  }

  /** The package projection measures this same representation, including escaped JSON resource text. */
  public McpSchema.ReadResourceResult contents(String uri, Map<?, ?> payload) {
    String text;
    String mimeType;
    Map<String, Object> meta = null;
    if (isManifest() || payload.containsKey("nextUri") || payload.containsKey("offset")) {
      text = JsonUtils.pojoToJson(payload);
      mimeType = "application/json";
    } else {
      text = requireText(uri, payload.get("text"));
      mimeType = INSTRUCTIONS_PATH.equals(payload.get("path")) ? "text/markdown" : "text/plain";
      meta =
          Map.of(
              "org.openmetadata/skill",
              Map.of(
                  "revision",
                  payload.get("revision"),
                  "manifestUri",
                  payload.get("manifestUri"),
                  "digest",
                  payload.get("digest"),
                  "sizeBytes",
                  payload.get("sizeBytes")));
    }
    return McpSchema.ReadResourceResult.builder(
            List.of(McpSchema.TextResourceContents.builder(uri, text).mimeType(mimeType).build()))
        .meta(meta)
        .build();
  }

  private boolean isManifest() {
    return this == MANIFEST || this == RELEASE_MANIFEST;
  }

  private Map<String, Object> arguments(String uri) {
    final Map<String, Object> args = new LinkedHashMap<>();
    try {
      URI parsed = URI.create(uri);
      String[] segments = parsed.getRawPath().substring(1).split("/", -1);
      if (parsed.getRawQuery() != null
          || parsed.getRawFragment() != null
          || segments.length != segmentCount
          || Arrays.stream(segments).anyMatch(String::isEmpty)) {
        throw new IllegalArgumentException("Invalid skill URI");
      }
      args.put("entityType", Entity.AI_SKILL);
      args.put("fqn", decode(segments[0]));
      args.put("include", List.of(PACKAGE_INCLUDE));
      switch (this) {
        case INSTRUCTIONS -> args.put(FILE_PATH, INSTRUCTIONS_PATH);
        case FILE -> args.put(FILE_PATH, decode(segments[1]));
        case MANIFEST -> args.put(FILE_OFFSET, offset(segments[1]));
        case RELEASE_MANIFEST -> {
          args.put(REVISION, decode(segments[1]));
          args.put(FILE_OFFSET, offset(segments[2]));
        }
        case RELEASE_FILE -> {
          args.put(REVISION, decode(segments[1]));
          args.put(FILE_PATH, decode(segments[2]));
          args.put(TEXT_OFFSET, offset(segments[3]));
        }
      }
    } catch (IllegalArgumentException e) {
      throw McpError.builder(McpSchema.ErrorCodes.INVALID_PARAMS)
          .message("Invalid skill URI")
          .build();
    }
    return args;
  }

  private static int offset(String segment) {
    int value = Integer.parseInt(segment);
    if (value < 0) {
      throw new IllegalArgumentException("Invalid skill offset");
    }
    return value;
  }

  private static String decode(String rawSegment) {
    // Split before decoding: an encoded slash belongs to the FQN or relative filename.
    return UriComponent.decode(rawSegment, UriComponent.Type.PATH_SEGMENT);
  }

  private static String requireText(String uri, Object value) {
    if (!(value instanceof String text)) {
      throw McpError.RESOURCE_NOT_FOUND.apply(uri);
    }
    return text;
  }

  private static Map<?, ?> checkedPayload(String uri, McpSchema.CallToolResult result) {
    if (!(result.structuredContent() instanceof Map<?, ?> payload)) {
      throw readFailure("Invalid skill detail response");
    }
    if (Boolean.TRUE.equals(result.isError())) {
      if (Integer.valueOf(403).equals(payload.get(McpResponseTrim.STATUS_CODE_KEY))
          || Integer.valueOf(404).equals(payload.get(McpResponseTrim.STATUS_CODE_KEY))) {
        throw McpError.RESOURCE_NOT_FOUND.apply(uri);
      }
      if (Integer.valueOf(400).equals(payload.get(McpResponseTrim.STATUS_CODE_KEY))) {
        throw McpError.builder(McpSchema.ErrorCodes.INVALID_PARAMS)
            .message("Invalid skill request")
            .build();
      }
      throw readFailure("Unable to read skill resource");
    }
    if (Boolean.TRUE.equals(payload.get(McpResponseTrim.TRUNCATED_KEY))) {
      throw readFailure("Skill resource exceeds the configured MCP response limit");
    }
    return payload;
  }

  private static McpError readFailure(String message) {
    return McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR).message(message).build();
  }
}
