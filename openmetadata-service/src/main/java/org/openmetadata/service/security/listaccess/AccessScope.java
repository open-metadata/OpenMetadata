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
package org.openmetadata.service.security.listaccess;

import io.micrometer.core.instrument.Metrics;
import jakarta.ws.rs.core.SecurityContext;
import java.util.Objects;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Explicit caller access scope required by Search and RDF read boundaries so every query either
 * carries a non-null {@link SubjectContext} for Policy AST pushdown or explicitly declares a
 * documented system/background reason to run unfiltered.
 */
public sealed interface AccessScope permits AccessScope.User, AccessScope.System {
  Logger LOG = LoggerFactory.getLogger(AccessScope.class);
  String SYSTEM_SCOPE_METRIC = "search.access_scope.system";

  /** Caller-scoped access that enforces the subject's RBAC policies (unless admin). */
  record User(SubjectContext subject) implements AccessScope {
    public User {
      Objects.requireNonNull(subject, "subject must not be null");
    }
  }

  /**
   * Explicit system/background access (for example, reindexing, readiness probes, or ontology
   * loading) that intentionally runs without user-level Policy AST pushdown. Each creation is
   * counted by {@link #SYSTEM_SCOPE_METRIC} and debug-logged so system bypasses are auditable.
   */
  record System(String reason) implements AccessScope {
    public System {
      Objects.requireNonNull(reason, "reason must not be null");
      if (reason.isBlank()) {
        throw new IllegalArgumentException("System AccessScope requires a non-blank reason");
      }
      Metrics.counter(SYSTEM_SCOPE_METRIC, "reason", reason).increment();
      LOG.debug("Created system AccessScope with reason='{}'", reason);
    }
  }

  static AccessScope forUser(SubjectContext subject) {
    return new User(subject);
  }

  static AccessScope forSecurityContext(SecurityContext securityContext) {
    Objects.requireNonNull(securityContext, "securityContext must not be null");
    return new User(DefaultAuthorizer.getSubjectContext(securityContext));
  }

  static AccessScope system(String reason) {
    return new System(reason);
  }

  default boolean isSystem() {
    return this instanceof System;
  }

  default SubjectContext subjectOrNull() {
    SubjectContext subject = null;
    if (this instanceof User user) {
      subject = user.subject();
    }
    return subject;
  }

  /** Whether non-admin Policy AST pushdown must be evaluated for this scope. */
  default boolean requiresUserPolicyPushdown() {
    boolean required = false;
    if (this instanceof User user) {
      required = !user.subject().isAdmin();
    }
    return required;
  }
}
