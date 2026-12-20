package org.openmetadata.it.util;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.ClassDescriptor;
import org.junit.jupiter.api.ClassOrderer;
import org.junit.jupiter.api.ClassOrdererContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts a CI shard's classes in the order its plan lists them, longest first, so the slowest
 * classes begin while every worker is free instead of starting last and running alone. The CI
 * planner writes the order (select_java_it_shard.py); without the file the order is JUnit's own.
 * Classes the file does not name keep their relative order after the named ones.
 */
public class ShardClassOrderer implements ClassOrderer {

  private static final Logger LOG = LoggerFactory.getLogger(ShardClassOrderer.class);

  static final String ORDER_FILE_PROPERTY = "integrationTests.classOrderFile";

  @Override
  public void orderClasses(ClassOrdererContext context) {
    final Map<String, Integer> rank =
        context
            .getConfigurationParameter(ORDER_FILE_PROPERTY)
            .map(ShardClassOrderer::read)
            .orElse(Map.of());
    if (!rank.isEmpty()) {
      LOG.info(
          "Starting {} test classes in the shard plan's order",
          context.getClassDescriptors().size());
      context
          .getClassDescriptors()
          .sort(Comparator.comparingInt((ClassDescriptor d) -> rankOf(rank, d)));
    }
  }

  private static int rankOf(Map<String, Integer> rank, ClassDescriptor descriptor) {
    return rank.getOrDefault(descriptor.getTestClass().getName(), Integer.MAX_VALUE);
  }

  static Map<String, Integer> read(String orderFile) {
    final Map<String, Integer> rank = new HashMap<>();
    if (!orderFile.isBlank()) {
      try {
        for (String name :
            Files.readString(Path.of(orderFile), StandardCharsets.UTF_8).split(",")) {
          rank.putIfAbsent(name.strip(), rank.size());
        }
      } catch (IOException e) {
        throw new UncheckedIOException("Cannot read the shard class order " + orderFile, e);
      }
    }
    rank.remove("");
    return rank;
  }
}
