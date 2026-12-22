package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.ClassDescriptor;
import org.junit.jupiter.api.ClassOrdererContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

class ShardClassOrdererTest {

  static class Alpha {}

  static class Beta {}

  static class Gamma {}

  static class Unplanned {}

  @TempDir Path dir;

  private static ClassDescriptor descriptor(Class<?> type) {
    final ClassDescriptor descriptor = Mockito.mock(ClassDescriptor.class);
    Mockito.doReturn(type).when(descriptor).getTestClass();
    return descriptor;
  }

  private static List<Class<?>> order(Optional<String> orderFile, Class<?>... classes) {
    final List<ClassDescriptor> descriptors = new ArrayList<>();
    for (Class<?> type : classes) {
      descriptors.add(descriptor(type));
    }
    final ClassOrdererContext context = Mockito.mock(ClassOrdererContext.class);
    Mockito.doReturn(descriptors).when(context).getClassDescriptors();
    Mockito.when(context.getConfigurationParameter(ShardClassOrderer.ORDER_FILE_PROPERTY))
        .thenReturn(orderFile);
    new ShardClassOrderer().orderClasses(context);
    return descriptors.stream().<Class<?>>map(ClassDescriptor::getTestClass).toList();
  }

  @Test
  void startsClassesInThePlanOrderAndKeepsUnplannedOnesLast() throws IOException {
    final Path file = dir.resolve("it-tests.txt");
    Files.writeString(
        file, String.join(",", Gamma.class.getName(), Alpha.class.getName(), Beta.class.getName()));

    assertEquals(
        List.of(Gamma.class, Alpha.class, Beta.class, Unplanned.class),
        order(Optional.of(file.toString()), Unplanned.class, Alpha.class, Beta.class, Gamma.class));
  }

  @Test
  void leavesJUnitsOrderWithoutAPlan() {
    assertEquals(
        List.of(Beta.class, Alpha.class), order(Optional.empty(), Beta.class, Alpha.class));
    assertEquals(List.of(Beta.class, Alpha.class), order(Optional.of(""), Beta.class, Alpha.class));
  }
}
