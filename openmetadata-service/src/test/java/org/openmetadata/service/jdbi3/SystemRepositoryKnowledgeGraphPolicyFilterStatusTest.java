/*
 *  Copyright 2026 Collate.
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.system.StepValidation;
import org.openmetadata.schema.system.ValidationResponse;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;

/**
 * The Health Check page reports whether the Knowledge Graph store applies the policy filter, and
 * only when RDF is enabled.
 */
class SystemRepositoryKnowledgeGraphPolicyFilterStatusTest {
  private static final String ENTRY = SystemRepository.KNOWLEDGE_GRAPH_POLICY_FILTER_VALIDATION_KEY;

  @Test
  void theEntryPassesWhenTheStoreAdvertisesTheFilter() {
    RdfRepository repository = serving();
    when(repository.refreshPolicyAstSupport()).thenReturn(true);

    StepValidation entry = entryFor(repository);

    assertTrue(entry.getPassed());
    assertNotNull(entry.getMessage());
    assertNotNull(entry.getDescription());
  }

  @Test
  void theEntryFailsWithWhatToInstallWhenTheFilterIsMissing() {
    RdfRepository repository = serving();
    when(repository.refreshPolicyAstSupport()).thenReturn(false);

    StepValidation entry = entryFor(repository);

    assertFalse(entry.getPassed());
    assertEquals(RdfPolicyFilterUnavailableException.FUSEKI_MESSAGE, entry.getMessage());
  }

  @Test
  void theEntryFailsAsCouldNotConfirmWhenTheStoreDoesNotAnswer() {
    RdfRepository repository = serving();
    when(repository.refreshPolicyAstSupport())
        .thenThrow(new IllegalStateException("Could not verify Fuseki dataset configuration"));

    StepValidation entry = entryFor(repository);

    assertFalse(entry.getPassed());
    assertTrue(entry.getMessage().startsWith("Could not confirm"), entry.getMessage());
  }

  @Test
  void theEntryProbesTheStoreAgainOnEveryStatusRead() {
    RdfRepository repository = serving();
    when(repository.refreshPolicyAstSupport()).thenReturn(false, true);

    assertFalse(entryFor(repository).getPassed());
    assertTrue(entryFor(repository).getPassed());
  }

  @Test
  void thereIsNoEntryWhenRdfIsDisabled() {
    RdfRepository repository = serving();
    when(repository.isEnabled()).thenReturn(false);

    ValidationResponse validation = new ValidationResponse();
    SystemRepository.addKnowledgeGraphPolicyFilterValidation(validation, repository);

    assertFalse(validation.getAdditionalProperties().containsKey(ENTRY));
    verify(repository, never()).refreshPolicyAstSupport();
  }

  @Test
  void thereIsNoEntryWhenRdfWasNeverInitialized() {
    ValidationResponse validation = new ValidationResponse();
    SystemRepository.addKnowledgeGraphPolicyFilterValidation(validation, null);

    assertFalse(validation.getAdditionalProperties().containsKey(ENTRY));
  }

  private static RdfRepository serving() {
    RdfRepository repository = mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getConfig())
        .thenReturn(new RdfConfiguration().withStorageType(RdfConfiguration.StorageType.FUSEKI));
    return repository;
  }

  private static StepValidation entryFor(RdfRepository repository) {
    ValidationResponse validation = new ValidationResponse();
    try (MockedStatic<PolicyEnforcement> ignored =
        PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH)) {
      SystemRepository.addKnowledgeGraphPolicyFilterValidation(validation, repository);
    }
    return assertInstanceOf(StepValidation.class, validation.getAdditionalProperties().get(ENTRY));
  }
}
