package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Model-checks every TLA+ specification under {@code specs/tla/} with TLC, so the specs run with the
 * backend unit tests. TLC releases are not on Maven Central, so the pinned {@code tla2tools.jar} is
 * downloaded once, verified against its SHA-256 and cached under {@code ~/.cache/openmetadata-tla}.
 * TLC runs in a child JVM because it keeps static state and calls {@code System.exit}.
 */
class TlaSpecificationsTest {
  private static final String TLA_VERSION = "1.7.4";
  private static final String TLA_SHA256 =
      "936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88";
  private static final URI TLA_URL =
      URI.create(
          "https://github.com/tlaplus/tlaplus/releases/download/v"
              + TLA_VERSION
              + "/tla2tools.jar");
  private static final Duration TLC_TIMEOUT = Duration.ofMinutes(5);
  private static final String TLC_SUCCESS = "Model checking completed. No error has been found.";

  private static Path tlaJar;

  @BeforeAll
  static void provisionTlc() throws IOException, InterruptedException {
    tlaJar = cachedTlaJar();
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
    return new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-XX:+UseParallelGC",
            "-cp",
            tlaJar.toString(),
            "tlc2.TLC",
            "-deadlock",
            "-workers",
            "auto",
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

  private static Path cachedTlaJar() throws IOException, InterruptedException {
    final Path cacheDirectory =
        Path.of(System.getProperty("user.home"), ".cache", "openmetadata-tla");
    final Path jar = cacheDirectory.resolve("tla2tools-" + TLA_VERSION + ".jar");
    if (!Files.isRegularFile(jar) || !TLA_SHA256.equals(sha256(jar))) {
      download(cacheDirectory, jar);
    }
    return jar;
  }

  private static void download(final Path cacheDirectory, final Path jar)
      throws IOException, InterruptedException {
    Files.createDirectories(cacheDirectory);
    final Path partial = Files.createTempFile(cacheDirectory, "tla2tools", ".part");
    final HttpClient client =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    final HttpResponse<Path> response =
        client.send(
            HttpRequest.newBuilder(TLA_URL).build(), HttpResponse.BodyHandlers.ofFile(partial));
    assertEquals(200, response.statusCode(), "downloading " + TLA_URL);
    assertEquals(TLA_SHA256, sha256(partial), "SHA-256 of " + TLA_URL);
    Files.move(partial, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  private static String sha256(final Path file) throws IOException {
    try (InputStream input = Files.newInputStream(file)) {
      final MessageDigest digest = sha256Digest();
      final byte[] buffer = new byte[8192];
      int read = input.read(buffer);
      while (read != -1) {
        digest.update(buffer, 0, read);
        read = input.read(buffer);
      }
      return HexFormat.of().formatHex(digest.digest());
    }
  }

  private static MessageDigest sha256Digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("every JVM provides SHA-256", impossible);
    }
  }
}
