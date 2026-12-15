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

import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;

/**
 * Decides whether a knowledge-graph read carries the caller's Policy AST to Fuseki: only for a
 * non-admin user scope, and only while knowledge-graph enforcement is on in {@code rbacPreferences}
 * (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
 */
public final class KnowledgeGraphAccess {
  private KnowledgeGraphAccess() {}

  public static void validateEnablement(
      final RbacPreferences current, final RbacPreferences updated) {
    final PolicyEnforcement.Surface graph = PolicyEnforcement.Surface.KNOWLEDGE_GRAPH;
    if (graph.enabledIn(updated) && !graph.enabledIn(current)) {
      final RdfRepository repository = RdfRepository.getInstanceOrNull();
      if (repository != null
          && repository.isEnabled()
          && repository.getConfig().getStorageType() == RdfConfiguration.StorageType.FUSEKI) {
        requirePolicyAstSupport(repository);
      }
    }
  }

  private static void requirePolicyAstSupport(final RdfRepository repository) {
    final boolean supported;
    try {
      supported = repository.refreshPolicyAstSupport();
    } catch (RuntimeException exception) {
      throw new BadRequestException(
          "Could not verify the RDF policy filter. Check the RDF connection before enabling Knowledge Graph access control.",
          exception);
    }
    if (!supported) {
      throw new BadRequestException(RdfPolicyFilterUnavailableException.FUSEKI_MESSAGE);
    }
  }

  public static boolean filtersFor(AccessScope scope) {
    return scope.requiresUserPolicyPushdown()
        && PolicyEnforcement.isEnforced(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }
}
