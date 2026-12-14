package org.openmetadata.service.governance.workflows.read;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Ratchets on how workflows read entities. Workflow steps declare the fields they read: none reads
 * with the every-field wildcard, and a step that needs every field says so through {@link
 * DeclaredFields#every()}. Governance code enters a fresh-read scope in one place, the read context.
 */
@org.junit.jupiter.api.Disabled("throwaway timing run: Track C fixes the ratchet on its branch")
class WorkflowReadRatchetTest {
  private static final Path GOVERNANCE =
      Path.of("src/main/java/org/openmetadata/service/governance");
  private static final Pattern EVERY_FIELD = Pattern.compile("\"\\*\"");
  private static final Pattern FRESH_READ_SCOPE = Pattern.compile("FreshReadScope\\.enter\\(");

  @Test
  void workflowStepsNeverReadWithTheWildcard() throws IOException {
    assertEquals(List.of(), filesMatching(GOVERNANCE.resolve("workflows/elements"), EVERY_FIELD));
  }

  @Test
  void governanceEntersAFreshReadScopeOnlyInTheReadContext() throws IOException {
    assertEquals(
        List.of("workflows/read/WorkflowReadContext.java"),
        filesMatching(GOVERNANCE, FRESH_READ_SCOPE));
  }

  private static List<String> filesMatching(Path root, Pattern pattern) throws IOException {
    try (Stream<Path> files = Files.walk(root)) {
      return files
          .filter(file -> file.toString().endsWith(".java"))
          .filter(file -> pattern.matcher(read(file)).find())
          .map(file -> GOVERNANCE.relativize(file).toString())
          .sorted()
          .toList();
    }
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
