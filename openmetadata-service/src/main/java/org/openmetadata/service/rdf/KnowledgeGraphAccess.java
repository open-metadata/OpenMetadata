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
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;

/**
 * Decides whether a knowledge-graph read carries the caller's Policy AST to Fuseki: only for a
 * non-admin user scope, and only while knowledge-graph enforcement is on in {@code rbacPreferences}
 * (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
 */
@Slf4j
public final class KnowledgeGraphAccess {
  static final String MISSING_FILTER_WARNING =
      "Knowledge Graph enforcement is saved and on, but %s Until then, knowledge graph reads by"
          + " users who are not administrators answer 503.";
  static final String UNVERIFIED_FILTER_WARNING =
      "Knowledge Graph enforcement is saved and on, but the RDF policy filter could not be"
          + " verified because the RDF store did not answer. If the filter is missing, knowledge"
          + " graph reads by users who are not administrators answer 503 until it is installed;"
          + " GET /v1/rdf/status reports policyAstSupported.";

  private KnowledgeGraphAccess() {}

  /**
   * What the administrator who switches Knowledge Graph enforcement on needs to know, also logged;
   * empty when the serving store applies the policy filter. The switch is never refused: with
   * enforcement off, graph reads are not filtered for anyone, so the setting is stored and
   * non-admin graph reads fail closed with 503 until the store can filter them. The store is probed
   * only when enforcement goes from off to on. {@code repository} is the serving repository, or
   * {@code null} when RDF is not initialized.
   */
  public static List<String> enablementWarnings(
      final RdfRepository repository,
      final RbacPreferences current,
      final RbacPreferences updated) {
    final PolicyEnforcement.Surface graph = PolicyEnforcement.Surface.KNOWLEDGE_GRAPH;
    String warning = null;
    if (graph.enabledIn(updated)
        && !graph.enabledIn(current)
        && repository != null
        && repository.isEnabled()) {
      warning = policyFilterWarning(repository);
    }
    return warning == null ? List.of() : List.of(warning);
  }

  private static String policyFilterWarning(final RdfRepository repository) {
    String warning = null;
    try {
      if (!repository.refreshPolicyAstSupport()) {
        warning = String.format(MISSING_FILTER_WARNING, missingFilter(repository));
        LOG.warn(warning);
      }
    } catch (RuntimeException exception) {
      warning = UNVERIFIED_FILTER_WARNING;
      LOG.warn(warning, exception);
    }
    return warning;
  }

  private static String missingFilter(final RdfRepository repository) {
    return repository.getConfig() != null
            && repository.getConfig().getStorageType() == RdfConfiguration.StorageType.FUSEKI
        ? RdfPolicyFilterUnavailableException.FUSEKI_MESSAGE
        : RdfPolicyFilterUnavailableException.STORE_MESSAGE;
  }

  public static boolean filtersFor(AccessScope scope) {
    return scope.requiresUserPolicyPushdown()
        && PolicyEnforcement.isEnforced(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }
}
