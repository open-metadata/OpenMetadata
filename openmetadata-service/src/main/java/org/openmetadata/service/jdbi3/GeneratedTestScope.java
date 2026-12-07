/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import java.util.Objects;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.service.exception.BadRequestException;

/**
 * Marks the code that may write the {@code generatedBy} of a test case and the fields that
 * {@code generatedBy} freezes: a suggestion that creates such a test and the reconcile that keeps
 * it in step with its shape (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 * Any other write that sets {@code generatedBy}, or changes the test definition, the entity link or
 * the parameter values of a test that has it, is a 400.
 */
public final class GeneratedTestScope {
  static final String SET_BY_SERVER =
      "generatedBy is set by the server when a suggestion creates a test from a shape, and cannot be sent or changed";
  static final String FROM_A_SHAPE =
      "This test comes from a shape: its test definition, entity link and parameter values change"
          + " only when the shape or the table bindings change. Its description, owners and tags"
          + " can be edited, and it can be deleted";

  private static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> Boolean.FALSE);

  private GeneratedTestScope() {}

  /** True when the calling thread is inside the scope of a write that may set the fields. */
  public static boolean isActive() {
    return Boolean.TRUE.equals(ACTIVE.get());
  }

  /** Enters the scope. Close the returned handle to restore the previous state. */
  public static Handle enter() {
    final boolean previous = ACTIVE.get();
    ACTIVE.set(Boolean.TRUE);
    return () -> ACTIVE.set(previous);
  }

  @FunctionalInterface
  public interface Handle extends AutoCloseable {
    @Override
    void close();
  }

  /** Refuses a create that carries {@code generatedBy} outside the scope. */
  static void requireUnsetOnCreate(final TestCase test) {
    if (test.getGeneratedBy() != null && !isActive()) {
      throw BadRequestException.of(SET_BY_SERVER);
    }
  }

  /** Refuses a change to {@code generatedBy} or to what it freezes outside the scope. */
  static void requireUnchanged(final TestCase original, final TestCase updated) {
    if (isActive()) {
      return;
    }
    if (!Objects.equals(original.getGeneratedBy(), updated.getGeneratedBy())) {
      throw BadRequestException.of(SET_BY_SERVER);
    }
    requireFrozenFieldsUnchanged(original, updated);
  }

  /**
   * Refuses a change to what the stored test's {@code generatedBy} freezes. A PUT body cannot carry
   * {@code generatedBy}, so the stored test says whether the test comes from a shape.
   */
  static void requireFrozenFieldsUnchanged(final TestCase original, final TestCase updated) {
    if (!isActive()
        && original.getGeneratedBy() != null
        && frozenFieldsChanged(original, updated)) {
      throw BadRequestException.of(FROM_A_SHAPE);
    }
  }

  private static boolean frozenFieldsChanged(final TestCase original, final TestCase updated) {
    return !Objects.equals(original.getEntityLink(), updated.getEntityLink())
        || !Objects.equals(original.getParameterValues(), updated.getParameterValues())
        || !sameDefinition(original, updated);
  }

  private static boolean sameDefinition(final TestCase original, final TestCase updated) {
    return original.getTestDefinition() == null
        ? updated.getTestDefinition() == null
        : updated.getTestDefinition() != null && sameReference(original, updated);
  }

  /** A PUT names its definition by name until the write resolves it, so it has no id yet. */
  private static boolean sameReference(final TestCase original, final TestCase updated) {
    final var stored = original.getTestDefinition();
    final var incoming = updated.getTestDefinition();
    return incoming.getId() == null
        ? Objects.equals(stored.getFullyQualifiedName(), incoming.getFullyQualifiedName())
        : Objects.equals(stored.getId(), incoming.getId());
  }
}
