package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Model-checks every TLA+ specification under {@code specs/tla/} with TLC, so the specs run with the
 * backend unit tests. The pom fetches the pinned, SHA-256-checked {@code tla2tools.jar} and passes its
 * path in the {@code tla2tools.jar} system property.
 * TLC runs in a child JVM because it keeps static state and calls {@code System.exit}.
 */
class TlaSpecificationsTest {
  private static final String TLA_JAR_PROPERTY = "tla2tools.jar";
  private static final Duration TLC_TIMEOUT = Duration.ofMinutes(5);
  private static final String TLC_SUCCESS = "Model checking completed. No error has been found.";

  private static Path tlaJar;

  @BeforeAll
  static void locateTlc() {
    tlaJar = configuredTlaJar();
  }

  @TestFactory
  Stream<DynamicTest> everySpecificationHoldsItsInvariants(@TempDir final Path metaDirectory)
      throws IOException {
    final Path specsRoot = specsRoot();
    final List<Path> configs = modelConfigs(specsRoot);
    assertTrue(!configs.isEmpty(), "no TLA+ model configs under " + specsRoot);
    return configs.stream()
        .map(
            config ->
                DynamicTest.dynamicTest(
                    specsRoot.relativize(config).toString(),
                    () -> assertModelChecks(config, metaDirectory)));
  }

  private static void assertModelChecks(final Path config, final Path metaDirectory)
      throws IOException, InterruptedException {
    final String fileName = config.getFileName().toString();
    final Path spec = config.resolveSibling(fileName.replace(".cfg", ".tla"));
    final Path workDirectory = Files.createTempDirectory(metaDirectory, "tlc");
    final Path log = workDirectory.resolve("tlc.log");
    final Process tlc =
        tlcCommand(spec, config, workDirectory).redirectOutput(log.toFile()).start();
    final boolean finished = tlc.waitFor(TLC_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    if (!finished) {
      tlc.destroyForcibly();
    }
    final String output = Files.readString(log, StandardCharsets.UTF_8);
    assertTrue(finished, "TLC did not finish " + spec + " within " + TLC_TIMEOUT + ":\n" + output);
    assertEquals(0, tlc.exitValue(), "TLC rejected " + spec + ":\n" + output);
    assertTrue(output.contains(TLC_SUCCESS), "TLC did not complete " + spec + ":\n" + output);
  }

  private static ProcessBuilder tlcCommand(
      final Path spec, final Path config, final Path metaDirectory) {
    // One worker and a capped heap: TLC runs beside the surefire forks, and "-workers auto" with
    // the default heap took every core and over a GB, starving 4-vCPU CI runners until GitHub lost
    // them. TLC spills its state queue and fingerprint set to disk, so a larger model slows down
    // instead of failing.
    return new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx512m",
            "-XX:+UseParallelGC",
            "-cp",
            tlaJar.toString(),
            "tlc2.TLC",
            "-deadlock",
            "-workers",
            "1",
            "-metadir",
            metaDirectory.toString(),
            "-config",
            config.toString(),
            spec.toString())
        .directory(spec.getParent().toFile())
        .redirectErrorStream(true);
  }

  private static List<Path> modelConfigs(final Path specsRoot) throws IOException {
    try (Stream<Path> files = Files.walk(specsRoot)) {
      return files.filter(file -> file.toString().endsWith(".cfg")).sorted().toList();
    }
  }

  private static Path specsRoot() {
    Path directory = Path.of(System.getProperty("user.dir")).toAbsolutePath();
    while (directory != null && !Files.isDirectory(directory.resolve("specs/tla"))) {
      directory = directory.getParent();
    }
    assertTrue(directory != null, "specs/tla not found above " + System.getProperty("user.dir"));
    return directory.resolve("specs/tla");
  }

  private static Path configuredTlaJar() {
    final String configured = System.getProperty(TLA_JAR_PROPERTY);
    assertTrue(
        configured != null && Files.isRegularFile(Path.of(configured)),
        "TLC jar not found at '" + configured + "'; run the test through Maven, which fetches it");
    return Path.of(configured);
  }
}
