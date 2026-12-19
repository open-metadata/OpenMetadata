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

package org.openmetadata.service.rdf;

import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.FailureContext;
import org.openmetadata.schema.entity.app.SuccessContext;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.AppExtensionTimeSeries;
import org.openmetadata.service.security.listaccess.AccessScope;

@Slf4j
public final class RdfProjectionStateResolver {
  static final String RDF_INDEX_APP = "RdfIndexApp";
  static final int RUN_PAGE_SIZE = 10;
  // Every status read pages back through skipped runs; past this many it reports REBUILDING.
  static final int MAX_RUN_PAGES = 5;
  private static final String PROJECTION_UNCHANGED = "projectionUnchanged";

  /**
   * Persisted authorization-projection schema version stamped on full {@code RdfIndexApp} runs (and
   * preserved across subsequent non-destructive partial reindexes). Version 1 guarantees flattened
   * {@code om:policyTagFQN} triples and {@code om:serviceEnvironment} literals are materialized for
   * Fuseki Policy AST pushdown.
   */
  public static final String AUTH_PROJECTION_VERSION = "authProjectionVersion";

  public static final int CURRENT_AUTH_PROJECTION_VERSION = 1;

  private record ParsedRun(
      RdfProjectionState statusState, boolean authProjectionCurrent, AppRunRecord run) {}

  private final AppExtensionTimeSeries runStore;
  private final BooleanSupplier isDegraded;

  public RdfProjectionStateResolver(final AppExtensionTimeSeries runStore) {
    this(runStore, RdfProjectionHealth::isDegraded);
  }

  public RdfProjectionStateResolver(
      final AppExtensionTimeSeries runStore, final BooleanSupplier isDegraded) {
    this.runStore = runStore;
    this.isDegraded = isDegraded;
  }

  /** Resolves the state from the server's own run store; the production wiring. */
  public static RdfProjectionState resolveConfigured() {
    return new RdfProjectionStateResolver(Entity.getCollectionDAO().appExtensionTimeSeriesDao())
        .resolve();
  }

  /**
   * Resolves projection readiness for {@code scope}: non-admin scopes that require Fuseki Policy
   * AST pushdown also enforce {@link #CURRENT_AUTH_PROJECTION_VERSION}, whereas admin/system scopes
   * require only a healthy completed projection.
   */
  public static RdfProjectionState resolveConfiguredForScope(final AccessScope scope) {
    return new RdfProjectionStateResolver(Entity.getCollectionDAO().appExtensionTimeSeriesDao())
        .resolveForScope(scope);
  }

  public RdfProjectionState resolve() {
    return resolve(true);
  }

  public RdfProjectionState resolveForScope(final AccessScope scope) {
    return resolve(scope == null || KnowledgeGraphAccess.filtersFor(scope));
  }

  private RdfProjectionState resolve(final boolean requireAuthProjectionVersion) {
    final Optional<ParsedRun> latest =
        latestProjectingRun(RdfProjectionStateResolver::leftProjectionUnchanged);
    final RdfProjectionState resolved;
    if (latest.isEmpty()) {
      resolved = RdfProjectionState.REBUILDING;
    } else {
      final ParsedRun run = latest.get();
      final RdfProjectionState persistedState =
          run.statusState() == RdfProjectionState.READY
                  && requireAuthProjectionVersion
                  && !run.authProjectionCurrent()
              ? RdfProjectionState.DEGRADED
              : run.statusState();
      resolved = applyRuntimeHealth(persistedState);
    }
    return resolved;
  }

  /**
   * Returns true when the newest completed projecting run prior to the currently executing run
   * already stamped {@link #CURRENT_AUTH_PROJECTION_VERSION}, allowing non-destructive partial
   * reindexes to preserve versioned readiness without flipping an upgraded graph back to degraded.
   */
  public boolean hasPriorCurrentAuthProjection(final Long excludeStartTime) {
    return latestProjectingRun(
            run -> leftProjectionUnchanged(run) || isCurrentRun(run, excludeStartTime))
        .map(run -> run.statusState() == RdfProjectionState.READY && run.authProjectionCurrent())
        .orElse(false);
  }

  /** The newest run that touched the projection; empty when none did. */
  public Optional<AppRunRecord> latestProjectingRun() {
    return latestProjectingRun(RdfProjectionStateResolver::leftProjectionUnchanged)
        .map(ParsedRun::run);
  }

  /**
   * A run that ended before indexing (the reindex lock held or unavailable, or deferred behind a
   * search reindex) or that found RDF off never touched the projection, so the state comes from the
   * newest run that did.
   */
  private Optional<ParsedRun> latestProjectingRun(final Predicate<AppRunRecord> skipRun) {
    Optional<ParsedRun> state;
    List<String> page;
    int offset = 0;
    int pages = 0;
    do {
      page =
          runStore.listAppExtensionByName(
              RDF_INDEX_APP, RUN_PAGE_SIZE, offset, AppExtension.ExtensionType.STATUS.toString());
      state =
          page.stream()
              .map(runJson -> parse(runJson, skipRun))
              .flatMap(Optional::stream)
              .findFirst();
      offset += RUN_PAGE_SIZE;
      pages++;
    } while (state.isEmpty() && page.size() == RUN_PAGE_SIZE && pages < MAX_RUN_PAGES);
    return state;
  }

  /** Builds the failure context of a run, flagging one that ended before touching the projection. */
  public static FailureContext failureContext(
      final IndexingError failure, final boolean projectionUnchanged) {
    final FailureContext context = new FailureContext().withAdditionalProperty("failure", failure);
    if (projectionUnchanged) {
      context.withAdditionalProperty(PROJECTION_UNCHANGED, true);
    }
    return context;
  }

  /** The success context of a run that completed without touching the projection. */
  public static SuccessContext successContextOfUnchangedProjection() {
    return new SuccessContext().withAdditionalProperty(PROJECTION_UNCHANGED, true);
  }

  /**
   * Builds the success context for a projecting run, stamping {@link
   * #CURRENT_AUTH_PROJECTION_VERSION} only when the run covers every entity type so a partial
   * reindex cannot mark a pre-upgrade graph ready for Policy AST enforcement.
   */
  public static SuccessContext successContextForProjection(
      final Object stats, final boolean coversAllEntities) {
    final SuccessContext context = new SuccessContext();
    if (stats != null) {
      context.withAdditionalProperty("stats", stats);
    }
    if (coversAllEntities) {
      context.withAdditionalProperty(AUTH_PROJECTION_VERSION, CURRENT_AUTH_PROJECTION_VERSION);
    }
    return context;
  }

  private RdfProjectionState applyRuntimeHealth(final RdfProjectionState persistedState) {
    return persistedState == RdfProjectionState.READY && isDegraded.getAsBoolean()
        ? RdfProjectionState.DEGRADED
        : persistedState;
  }

  /** Empty for a run skipped by {@code skipRun}. */
  private static Optional<ParsedRun> parse(
      final String runJson, final Predicate<AppRunRecord> skipRun) {
    Optional<ParsedRun> state;
    try {
      final AppRunRecord run = JsonUtils.readValue(runJson, AppRunRecord.class);
      state =
          skipRun.test(run)
              ? Optional.empty()
              : Optional.of(
                  new ParsedRun(
                      fromStatus(run == null ? null : run.getStatus()),
                      hasCurrentAuthProjectionVersion(run),
                      run));
    } catch (JsonParsingException exception) {
      LOG.warn("RDF projection run state is malformed", exception);
      state = Optional.of(new ParsedRun(RdfProjectionState.DEGRADED, false, null));
    }
    return state;
  }

  private static boolean isCurrentRun(final AppRunRecord run, final Long excludeStartTime) {
    final boolean matches;
    if (run == null) {
      matches = false;
    } else if (excludeStartTime != null) {
      matches = excludeStartTime.equals(run.getStartTime());
    } else {
      matches =
          run.getStartTime() == null
              && fromStatus(run.getStatus()) == RdfProjectionState.REBUILDING;
    }
    return matches;
  }

  public static boolean hasCurrentAuthProjectionVersion(final AppRunRecord run) {
    boolean current = false;
    if (run != null
        && run.getSuccessContext() != null
        && run.getSuccessContext().getAdditionalProperties() != null) {
      Object raw = run.getSuccessContext().getAdditionalProperties().get(AUTH_PROJECTION_VERSION);
      if (raw instanceof Number version) {
        current = version.intValue() >= CURRENT_AUTH_PROJECTION_VERSION;
      }
    }
    return current;
  }

  private static boolean leftProjectionUnchanged(final AppRunRecord run) {
    return run != null && (failureFlagsUnchanged(run) || successFlagsUnchanged(run));
  }

  private static boolean failureFlagsUnchanged(final AppRunRecord run) {
    return run.getFailureContext() != null
        && Boolean.TRUE.equals(
            run.getFailureContext().getAdditionalProperties().get(PROJECTION_UNCHANGED));
  }

  private static boolean successFlagsUnchanged(final AppRunRecord run) {
    return run.getSuccessContext() != null
        && Boolean.TRUE.equals(
            run.getSuccessContext().getAdditionalProperties().get(PROJECTION_UNCHANGED));
  }

  static RdfProjectionState fromStatus(final AppRunRecord.Status status) {
    return switch (status) {
      case SUCCESS, COMPLETED -> RdfProjectionState.READY;
      case FAILED, ACTIVE_ERROR, STOPPED -> RdfProjectionState.DEGRADED;
      case null -> RdfProjectionState.REBUILDING;
      case STARTED, RUNNING, ACTIVE, STOP_IN_PROGRESS, PENDING -> RdfProjectionState.REBUILDING;
    };
  }
}
