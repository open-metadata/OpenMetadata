package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.mcp.AiSkillResource.INSTRUCTIONS_PATH;
import static org.openmetadata.mcp.AiSkillResource.RELEASE_FILE;
import static org.openmetadata.mcp.AiSkillResource.RELEASE_MANIFEST;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.mcp.AiSkillResource;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.service.exception.EntityNotFoundException;

record AiSkillPackage(String fqn, AISkill published, int budget) {
  private static final int MANIFEST_PAGE_SIZE = 4;

  AiSkillPackage(String fqn, AISkill published) {
    this(fqn, published, McpResponseTrim.maxResponseChars());
  }

  private String revision() {
    // A reused FQN can identify a different skill with the same submitted version.
    return published.getId() + "-" + published.getVersion();
  }

  Map<String, Object> project(Map<String, Object> params) {
    if (params.containsKey(AiSkillResource.REVISION)
        && !revision().equals(params.get(AiSkillResource.REVISION))) {
      throw EntityNotFoundException.byMessage("Skill release not found");
    }
    Map<String, Object> result;
    if (params.containsKey(AiSkillResource.FILE_PATH)) {
      if (!(params.get(AiSkillResource.FILE_PATH) instanceof String path)
          || params.containsKey(AiSkillResource.FILE_OFFSET)) {
        throw new IllegalArgumentException("Expected a skill file path without a manifest offset");
      }
      int offset = offsetParam(params, AiSkillResource.TEXT_OFFSET);
      if (offset > 0 && !params.containsKey(AiSkillResource.REVISION)) {
        throw new IllegalArgumentException("A text continuation requires skillRevision");
      }
      result = body(path, offset);
    } else if (params.containsKey(AiSkillResource.TEXT_OFFSET)) {
      throw new IllegalArgumentException("skillTextOffset requires skillFilePath");
    } else {
      result = manifest(offsetParam(params, AiSkillResource.FILE_OFFSET));
    }
    return result;
  }

  private static int offsetParam(Map<String, Object> params, String name) {
    // Narrowing Number.intValue() would turn a fractional or overflowing cursor into a different
    // page.
    int offset;
    try {
      offset = new BigDecimal(String.valueOf(params.getOrDefault(name, 0))).intValueExact();
    } catch (NumberFormatException | ArithmeticException e) {
      throw new IllegalArgumentException("Invalid " + name, e);
    }
    if (offset < 0) {
      throw new IllegalArgumentException("Invalid " + name);
    }
    return offset;
  }

  private String fileUri(String path, int offset) {
    return RELEASE_FILE.uriFor(fqn, revision(), path, offset);
  }

  private String manifestUri(int offset) {
    return RELEASE_MANIFEST.uriFor(fqn, revision(), offset);
  }

  Map<String, Object> instructionsLocator() {
    return Map.of(
        "revision", revision(), "nextUri", fileUri(INSTRUCTIONS_PATH, 0), "nextOffset", 0);
  }

  private Map<String, Object> manifest(int offset) {
    List<AISkillFile> files = listOrEmpty(published.getFiles());
    if (offset > 0 && offset >= files.size()) {
      throw EntityNotFoundException.byMessage("Skill manifest page not found");
    }
    var page = manifestHeader(offset);
    var entries =
        files.subList(offset, Math.min(files.size(), offset + MANIFEST_PAGE_SIZE)).stream()
            .map(this::entry)
            .toList();
    int count = entries.size();
    do {
      page.put("files", entries.subList(0, count));
      int end = offset + count;
      if (end < files.size()) {
        page.put("nextOffset", end);
        page.put("nextUri", manifestUri(end));
      }
      count--;
    } while (count > 0 && !fits(RELEASE_MANIFEST, manifestUri(offset), page));
    return page;
  }

  private Map<String, Object> manifestHeader(int offset) {
    var page = new LinkedHashMap<String, Object>();
    page.put("revision", revision());
    page.put("manifestUri", manifestUri(offset));
    page.put("instructionsUri", fileUri(INSTRUCTIONS_PATH, 0));
    var instructions = Integrity.of(published.getInstructions());
    page.put("instructionsSizeBytes", instructions.sizeBytes());
    page.put("instructionsDigest", instructions.digest());
    return page;
  }

  private Map<String, Object> entry(AISkillFile file) {
    var entry = new LinkedHashMap<String, Object>();
    entry.put("path", file.getPath());
    entry.put("kind", file.getKind());
    if (file.getContent() != null) {
      var integrity = Integrity.of(file.getContent());
      entry.put("sizeBytes", integrity.sizeBytes());
      entry.put("digest", integrity.digest());
      entry.put("uri", fileUri(file.getPath(), 0));
    }
    return entry;
  }

  private Map<String, Object> body(String path, int offset) {
    String text = fileText(path);
    if (offset > 0 && (offset >= text.length() || Character.isLowSurrogate(text.charAt(offset)))) {
      throw new IllegalArgumentException("Invalid skill text offset");
    }
    var page = fileHeader(path, text);
    if (offset > 0) {
      page.put("offset", offset);
    }
    page.put("text", text.substring(offset));
    String uri = fileUri(path, offset);
    int end = text.length();
    while (!fits(RELEASE_FILE, uri, page)) {
      end = offset + (end - offset) / 2;
      if (end > offset && Character.isLowSurrogate(text.charAt(end))) {
        end--;
      }
      if (end <= offset) {
        throw new IllegalStateException("Skill response budget cannot fit one character");
      }
      page.put("text", text.substring(offset, end));
      page.put("nextOffset", end);
      page.put("nextUri", fileUri(path, end));
    }
    return page;
  }

  private String fileText(String path) {
    return INSTRUCTIONS_PATH.equals(path)
        ? published.getInstructions()
        : listOrEmpty(published.getFiles()).stream()
            .filter(file -> path.equals(file.getPath()))
            .findFirst()
            .map(AISkillFile::getContent)
            .orElseThrow(() -> EntityNotFoundException.byName(path));
  }

  private Map<String, Object> fileHeader(String path, String text) {
    var integrity = Integrity.of(text);
    var page = new LinkedHashMap<String, Object>();
    page.put("revision", revision());
    page.put("manifestUri", manifestUri(0));
    page.put("path", path);
    page.put("sizeBytes", integrity.sizeBytes());
    page.put("digest", integrity.digest());
    return page;
  }

  private boolean fits(AiSkillResource resource, String uri, Map<String, Object> page) {
    return McpResponseTrim.serializedLength(page) <= budget
        && McpResponseTrim.serializedLength(resource.contents(uri, page)) <= budget;
  }

  private record Integrity(int sizeBytes, String digest) {
    static Integrity of(String text) {
      byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
      return new Integrity(bytes.length, "sha256:" + DigestUtils.sha256Hex(bytes));
    }
  }
}
