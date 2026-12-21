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
import org.openmetadata.schema.system.StepValidation;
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
  static final String POLICY_FILTER_DESCRIPTION =
      "Knowledge Graph reads by users who are not administrators need the RDF store to apply the"
          + " policy filter";
  static final String POLICY_FILTER_PASSED_MESSAGE =
      "The RDF store advertises the Knowledge Graph policy filter.";
  static final String POLICY_FILTER_UNCONFIRMED_MESSAGE =
      "Could not confirm the Knowledge Graph policy filter."
          + " Check that the RDF store is running and reachable, then refresh.";
  static final String POLICY_FILTER_ENFORCEMENT_OFF_HINT =
      " The policy filter is needed before enabling Knowledge Graph enforcement.";
  static final String MISSING_FILTER_WARNING =
      "Knowledge Graph enforcement is saved and on. %s Until then, knowledge graph reads by"
          + " users who are not administrators answer 503.";
  static final String UNVERIFIED_FILTER_WARNING =
      "Knowledge Graph enforcement is saved and on, but the RDF policy filter could not be"
          + " verified. If the filter is missing, knowledge"
          + " graph reads by users who are not administrators answer 503 until it is installed;"
          + " the OpenMetadata Health page reports the Knowledge Graph policy filter.";

  /** What probing the serving store for the policy filter found. */
  public enum PolicyFilterState {
    /** The store advertises the filter. */
    AVAILABLE,
    /** The store answered and does not advertise the filter. */
    MISSING,
    /** The probe could not confirm filter support. */
    UNCONFIRMED
  }

  private KnowledgeGraphAccess() {}

  /**
   * Probes the serving store again, through the same re-probe lock as every read, so a store
   * upgraded since the last probe is seen. Shared by the enforcement toggle and the Health page.
   * {@code repository} must be an enabled serving repository.
   */
  public static PolicyFilterState checkPolicyFilter(final RdfRepository repository) {
    PolicyFilterState state;
    try {
      state =
          repository.refreshPolicyAstSupport()
              ? PolicyFilterState.AVAILABLE
              : PolicyFilterState.MISSING;
    } catch (RuntimeException exception) {
      LOG.debug("Could not confirm whether the RDF store applies the policy filter", exception);
      state = PolicyFilterState.UNCONFIRMED;
    }
    return state;
  }

  /**
   * The Health page entry for the policy filter: passed when the serving store advertises it,
   * failed with guidance when it is missing or unconfirmed while enforcement is on. When
   * enforcement is off the step passes; if the filter is missing or unconfirmed it adds a reminder
   * about the prerequisite.
   */
  public static StepValidation policyFilterValidation(final RdfRepository repository) {
    final StepValidation validation =
        new StepValidation().withDescription(POLICY_FILTER_DESCRIPTION);
    final boolean enforced =
        PolicyEnforcement.isEnforced(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
    final PolicyFilterState state = checkPolicyFilter(repository);
    switch (state) {
      case AVAILABLE -> validation.withPassed(true).withMessage(POLICY_FILTER_PASSED_MESSAGE);
      case MISSING -> validation.withPassed(!enforced).withMessage(missingFilter(repository));
      case UNCONFIRMED -> validation
          .withPassed(!enforced)
          .withMessage(POLICY_FILTER_UNCONFIRMED_MESSAGE);
    }
    if (!enforced && state != PolicyFilterState.AVAILABLE) {
      validation.setMessage(validation.getMessage() + POLICY_FILTER_ENFORCEMENT_OFF_HINT);
    } else if (state == PolicyFilterState.UNCONFIRMED) {
      LOG.warn(POLICY_FILTER_UNCONFIRMED_MESSAGE);
    }
    return validation;
  }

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
    final String warning =
        switch (checkPolicyFilter(repository)) {
          case MISSING -> String.format(MISSING_FILTER_WARNING, missingFilter(repository));
          case UNCONFIRMED -> UNVERIFIED_FILTER_WARNING;
          case AVAILABLE -> null;
        };
    if (warning != null) {
      LOG.warn(warning);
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
