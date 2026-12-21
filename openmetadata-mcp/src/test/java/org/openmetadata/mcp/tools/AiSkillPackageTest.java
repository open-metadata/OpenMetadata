package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.mcp.AiSkillResource;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.service.exception.EntityNotFoundException;

class AiSkillPackageTest {
  @Test
  void maximumLengthNamesAndEscapedManifestEntriesFitTheMinimumBudget() {
    var files =
        IntStream.range(0, 32)
            .mapToObj(
                i ->
                    new AISkillFile()
                        .withPath("r/".repeat(126) + i)
                        .withContent("\u0000".repeat(16_384))
                        .withKind("\u0001".repeat(64)))
            .toList();
    String fqn = "🦉".repeat(256);
    var release = new AiSkillPackage(fqn, skill(files), 25_000);
    int offset = 0;
    do {
      var page = release.project(Map.of("skillFileOffset", offset));
      var resource =
          AiSkillResource.RELEASE_MANIFEST.contents((String) page.get("manifestUri"), page);
      assertThat(McpResponseTrim.serializedLength(resource)).isLessThanOrEqualTo(25_000);
      int count = ((List<?>) page.get("files")).size();
      assertThat(count).isBetween(1, 4);
      offset += count;
      if (offset < files.size()) {
        assertThat(page).containsEntry("nextOffset", offset).containsKey("nextUri");
      } else {
        assertThat(page).doesNotContainKeys("nextOffset", "nextUri");
      }
    } while (offset < files.size());
    assertThat(offset).isEqualTo(files.size());
  }

  @Test
  void onlyAnExactStoredPathHasAReadableBody() {
    var files =
        List.of(
            new AISkillFile().withPath("refs/guide.md").withContent(""),
            new AISkillFile().withPath("external.txt").withSizeBytes(100));
    var release = new AiSkillPackage("review", skill(files));
    for (String path :
        List.of(
            "external.txt",
            "refs/../refs/guide.md",
            "REFS/guide.md",
            "https://example.invalid/guide")) {
      assertThatThrownBy(() -> release.project(Map.of("skillFilePath", path)))
          .isInstanceOf(EntityNotFoundException.class);
    }
    assertThat(release.project(Map.of("skillFilePath", "refs/guide.md")))
        .containsEntry("text", "")
        .containsEntry("sizeBytes", 0)
        .containsEntry(
            "digest", "sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
  }

  @Test
  void emptyPackageHasAnEmptyFileListAndNoContinuation() {
    var release = new AiSkillPackage("review", skill(null));
    assertThat(release.project(Map.of()))
        .containsEntry("files", List.of())
        .containsKeys("manifestUri", "instructionsUri", "instructionsDigest", "revision")
        .doesNotContainKeys("nextUri", "nextOffset");
    assertThatThrownBy(() -> release.project(Map.of("skillFileOffset", Integer.MAX_VALUE)))
        .isInstanceOf(EntityNotFoundException.class);
  }

  @Test
  void rejectsInvalidOffsetsAndUnpinnedTextContinuations() {
    var release = new AiSkillPackage("review", skill(null));
    var revision = release.project(Map.of()).get("revision");
    assertThat(
            release.project(
                Map.of(
                    "skillFilePath",
                    "SKILL.md",
                    "skillRevision",
                    revision,
                    "skillTextOffset",
                    2.0)))
        .containsEntry("text", "approved");
    for (Object invalid : List.of(1, -1, 15, "bad", 0.5, 4294967296L)) {
      assertThatThrownBy(
              () ->
                  release.project(
                      Map.of(
                          "skillFilePath",
                          "SKILL.md",
                          "skillRevision",
                          revision,
                          "skillTextOffset",
                          invalid)))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(
            () -> release.project(Map.of("skillFilePath", "SKILL.md", "skillTextOffset", 2)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static AISkill skill(List<AISkillFile> files) {
    return new AISkill()
        .withId(UUID.randomUUID())
        .withVersion(0.3)
        .withInstructions("🦉approved")
        .withFiles(files);
  }
}
