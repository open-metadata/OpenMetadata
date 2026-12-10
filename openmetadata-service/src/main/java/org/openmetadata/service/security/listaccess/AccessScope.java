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

import jakarta.ws.rs.core.SecurityContext;
import java.util.Objects;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Explicit caller access scope required by read paths (Search and RDF) so unfiltered system reads
 * are distinguishable at compile time from user-scoped reads and null scopes are rejected
 * fail-closed (ADR:2026-12-01-search-and-rdf-reads-enforce-explicit-access-scope).
 */
public sealed interface AccessScope permits AccessScope.User, AccessScope.System {

  /** Bounded set of reviewed internal workflows permitted to execute unfiltered system reads. */
  enum SystemReason {
    SEARCH_REINDEXING,
    GLOSSARY_ASSET_SYNC,
    INTERNAL_ENTITY_LOOKUP,
    DI_PIPELINE_STATUS,
    KPI_EVALUATION,
    TEST_CASE_AGGREGATION,
    WORKFLOW_TRIGGER,
    PERSONA_CONTEXT,
    INHERITED_FIELD_SEARCH,
    VECTOR_MAINTENANCE,
    LINEAGE_COUNTS,
    INTERNAL_AGGREGATION,
    INTERNAL_QUALITY_LINEAGE,
    DATA_INSIGHT_SYSTEM_CHART,
    RDF_INTERNAL_READ,
    UNIT_TEST
  }

  /** User-scoped read bound to an authenticated {@link SubjectContext}. */
  record User(SubjectContext subject) implements AccessScope {
    public User {
      Objects.requireNonNull(subject, "subject must not be null");
    }
  }

  /** Unfiltered internal system read with an explicit bounded {@link SystemReason}. */
  record System(SystemReason reason) implements AccessScope {
    public System {
      Objects.requireNonNull(reason, "system scope reason must not be null");
    }
  }

  static AccessScope forUser(SubjectContext subject) {
    return new User(subject);
  }

  static AccessScope forSecurityContext(SecurityContext securityContext) {
    Objects.requireNonNull(securityContext, "securityContext must not be null");
    return new User(DefaultAuthorizer.getSubjectContext(securityContext));
  }

  static AccessScope system(SystemReason reason) {
    return new System(reason);
  }

  /** The caller behind a user scope; {@code null} for a system read. */
  default SubjectContext subjectOrNull() {
    return this instanceof User user ? user.subject() : null;
  }

  /** Whether non-admin Policy AST pushdown must be evaluated for this scope. */
  default boolean requiresUserPolicyPushdown() {
    return this instanceof User user && !user.subject().isAdmin();
  }
}
