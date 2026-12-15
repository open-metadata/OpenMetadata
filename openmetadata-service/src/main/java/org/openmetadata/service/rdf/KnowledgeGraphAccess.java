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

import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;

/**
 * Decides whether a knowledge-graph read carries the caller's Policy AST to Fuseki: only for a
 * non-admin user scope, and only while knowledge-graph enforcement is on in {@code rbacPreferences}
 * (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
 */
public final class KnowledgeGraphAccess {
  private KnowledgeGraphAccess() {}

  public static boolean filtersFor(AccessScope scope) {
    return scope.requiresUserPolicyPushdown()
        && PolicyEnforcement.isEnforced(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }
}
