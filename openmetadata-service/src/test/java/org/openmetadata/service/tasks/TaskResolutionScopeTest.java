package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class TaskResolutionScopeTest {

  @Test
  void aTaskIsResolvingOnlyInsideItsScope() {
    final UUID taskId = UUID.randomUUID();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertTrue(TaskResolutionScope.isResolving(taskId));
      assertFalse(TaskResolutionScope.isResolving(UUID.randomUUID()));
    }
    assertFalse(TaskResolutionScope.isResolving(taskId));
  }

  @Test
  void aNestedScopeForTheSameTaskLeavesItToTheOuterOne() {
    final UUID taskId = UUID.randomUUID();
    try (TaskResolutionScope outer = TaskResolutionScope.open(taskId)) {
      try (TaskResolutionScope inner = TaskResolutionScope.open(taskId)) {
        assertTrue(TaskResolutionScope.isResolving(taskId));
      }
      assertTrue(TaskResolutionScope.isResolving(taskId));
    }
    assertFalse(TaskResolutionScope.isResolving(taskId));
  }

  @Test
  void resolvingOneTaskInsideAnotherKeepsBoth() {
    final UUID first = UUID.randomUUID();
    final UUID second = UUID.randomUUID();
    try (TaskResolutionScope outer = TaskResolutionScope.open(first)) {
      try (TaskResolutionScope inner = TaskResolutionScope.open(second)) {
        assertTrue(TaskResolutionScope.isResolving(first));
        assertTrue(TaskResolutionScope.isResolving(second));
      }
      assertTrue(TaskResolutionScope.isResolving(first));
      assertFalse(TaskResolutionScope.isResolving(second));
    }
  }

  @Test
  void anotherThreadDoesNotSeeTheScope() {
    final UUID taskId = UUID.randomUUID();
    try (TaskResolutionScope ignored = TaskResolutionScope.open(taskId)) {
      assertFalse(
          CompletableFuture.supplyAsync(() -> TaskResolutionScope.isResolving(taskId)).join());
    }
  }
}
