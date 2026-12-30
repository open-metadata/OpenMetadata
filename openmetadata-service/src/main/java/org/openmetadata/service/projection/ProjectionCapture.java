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

package org.openmetadata.service.projection;

import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.HandlerDecorators;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/** Turns projection capture on for the server's JDBI instance. */
public final class ProjectionCapture {
  private ProjectionCapture() {}

  /**
   * Must run before any DAO is attached: a SQL object's handlers are decorated when they are first
   * built, so a DAO attached earlier would keep writing without capture.
   */
  public static ProjectionJournal install(
      final Jdbi jdbi,
      final ConnectionType dialect,
      final Set<ProjectionTarget> targets,
      final boolean strict,
      final Clock clock) {
    Objects.requireNonNull(dialect);
    CaptureWritePolicy.configure(strict, Metrics.globalRegistry);
    final ProjectionJournal journal = new ProjectionJournal(jdbi, clock, targets);
    jdbi.installPlugin(new ProjectionCapturePlugin());
    final HandlerDecorators registered = jdbi.getConfig(HandlerDecorators.class);
    decorators(jdbi, dialect, journal).forEach(registered::register);
    return journal;
  }

  /** The capture decorators in registration order; the last holds every other DAO to the policy. */
  static List<CaptureDecorator> decorators(
      final Jdbi jdbi, final ConnectionType dialect, final ProjectionJournal journal) {
    return List.of(
        new EntityMutationCapture(journal, dialect, ProjectionCapture::entityType),
        new RelationshipMutationCapture(
            new RelationshipSnapshotStore(jdbi, journal, dialect), dialect),
        new TagUsageMutationCapture(new TagUsageSnapshotStore(jdbi, journal), dialect),
        new FieldRelationshipMutationCapture(
            new FieldRelationshipSnapshotStore(jdbi, journal), dialect),
        new ExtensionMutationCapture(journal, new ExtensionSnapshotStore(jdbi, journal, dialect)),
        new EntityTouchCapture(journal, dialect),
        new UncapturedDaoPolicy());
  }

  /**
   * Repositories register their entity types as they are built, after capture is installed, so the
   * type is looked up when a write is captured.
   */
  static String entityType(final Class<?> entityClass) {
    final String type = Entity.getEntityTypeFromClass(entityClass);
    return type != null ? type : entityClass.getSimpleName().toLowerCase(Locale.ROOT);
  }
}
