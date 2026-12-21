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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.system.StepValidation;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.slf4j.LoggerFactory;

/**
 * The policy filter checks take the serving repository they are given; they look nothing up
 * themselves. The enforcement toggle and the Health page use the same forced re-probe.
 */
class KnowledgeGraphAccessTest {

  @Test
  void switchingGraphEnforcementOnWarnsWhenTheGivenRepositoryLacksTheFilter() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport()).thenReturn(false);

    final List<String> warnings =
        KnowledgeGraphAccess.enablementWarnings(
            repository, graphEnforcement(false), graphEnforcement(true));

    assertEquals(
        List.of(
            String.format(
                KnowledgeGraphAccess.MISSING_FILTER_WARNING,
                RdfPolicyFilterUnavailableException.FUSEKI_MESSAGE)),
        warnings);
  }

  @Test
  void aToggleThatIsAlreadyOnDoesNotProbeTheGivenRepository() {
    final RdfRepository repository = servingRepository();

    final List<String> warnings =
        KnowledgeGraphAccess.enablementWarnings(
            repository, graphEnforcement(true), graphEnforcement(true));

    assertEquals(List.of(), warnings);
    verify(repository, never()).refreshPolicyAstSupport();
  }

  @Test
  void withoutARepositoryThereIsNothingToWarnAbout() {
    assertEquals(
        List.of(),
        KnowledgeGraphAccess.enablementWarnings(
            null, graphEnforcement(false), graphEnforcement(true)));
  }

  @Test
  void theHealthEntryPassesWhenTheStoreAdvertisesTheFilter() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport()).thenReturn(true);

    final StepValidation entry = healthEntry(repository, true);

    assertTrue(entry.getPassed());
    assertEquals(KnowledgeGraphAccess.POLICY_FILTER_PASSED_MESSAGE, entry.getMessage());
    assertEquals(KnowledgeGraphAccess.POLICY_FILTER_DESCRIPTION, entry.getDescription());
  }

  @Test
  void theHealthEntryFailsWithWhatToInstallWhenTheFilterIsMissing() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport()).thenReturn(false);

    final StepValidation entry = healthEntry(repository, true);

    assertFalse(entry.getPassed());
    assertEquals(RdfPolicyFilterUnavailableException.FUSEKI_MESSAGE, entry.getMessage());
  }

  @Test
  void theHealthEntryForAStoreOtherThanFusekiDoesNotNameTheFusekiImage() {
    final RdfRepository repository = servingRepository();
    when(repository.getConfig())
        .thenReturn(new RdfConfiguration().withStorageType(RdfConfiguration.StorageType.QLEVER));
    when(repository.refreshPolicyAstSupport()).thenReturn(false);

    final StepValidation entry = healthEntry(repository, true);

    assertFalse(entry.getPassed());
    assertEquals(RdfPolicyFilterUnavailableException.STORE_MESSAGE, entry.getMessage());
  }

  @Test
  void theHealthEntryFailsAsUnconfirmedWhenTheStoreDoesNotAnswer() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport())
        .thenThrow(new IllegalStateException("Could not verify Fuseki dataset configuration"));

    final StepValidation entry = healthEntry(repository, true);

    assertFalse(entry.getPassed());
    assertEquals(KnowledgeGraphAccess.POLICY_FILTER_UNCONFIRMED_MESSAGE, entry.getMessage());
  }

  @Test
  void theToggleWarningAndTheHealthEntryProbeTheStoreAgain() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport()).thenReturn(true);

    KnowledgeGraphAccess.enablementWarnings(
        repository, graphEnforcement(false), graphEnforcement(true));
    healthEntry(repository, true);

    verify(repository, times(2)).refreshPolicyAstSupport();
  }

  @Test
  void theHealthEntryPassesWithGuidanceWhenEnforcementIsOff() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport())
        .thenReturn(false)
        .thenThrow(new IllegalStateException("Could not verify Fuseki dataset configuration"));

    for (int attempt = 0; attempt < 2; attempt++) {
      final StepValidation entry = healthEntry(repository, false);
      assertTrue(entry.getPassed());
      assertTrue(entry.getMessage().contains("before enabling"), entry.getMessage());
    }
  }

  @Test
  void theHealthEntryAddsNoHintWhenEnforcementIsOffAndTheFilterIsConfirmed() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport()).thenReturn(true);

    final StepValidation entry = healthEntry(repository, false);

    assertTrue(entry.getPassed());
    assertEquals(KnowledgeGraphAccess.POLICY_FILTER_PASSED_MESSAGE, entry.getMessage());
  }

  @Test
  void anUnconfirmedEnablementWarningIsLoggedOnce() {
    final RdfRepository repository = servingRepository();
    when(repository.refreshPolicyAstSupport()).thenThrow(new IllegalStateException("Unavailable"));
    final Logger logger = (Logger) LoggerFactory.getLogger(KnowledgeGraphAccess.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      final List<String> warnings =
          KnowledgeGraphAccess.enablementWarnings(
              repository, graphEnforcement(false), graphEnforcement(true));
      assertEquals(List.of(KnowledgeGraphAccess.UNVERIFIED_FILTER_WARNING), warnings);
      assertEquals(
          warnings,
          appender.list.stream()
              .filter(event -> event.getLevel() == Level.WARN)
              .map(ILoggingEvent::getFormattedMessage)
              .toList());
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  private static StepValidation healthEntry(RdfRepository repository, boolean enforced) {
    try (MockedStatic<PolicyEnforcement> ignored =
        enforced
            ? PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH)
            : PolicyEnforcementStubs.enforcing()) {
      return KnowledgeGraphAccess.policyFilterValidation(repository);
    }
  }

  private static RdfRepository servingRepository() {
    final RdfRepository repository = mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getConfig())
        .thenReturn(new RdfConfiguration().withStorageType(RdfConfiguration.StorageType.FUSEKI));
    return repository;
  }

  private static RbacPreferences graphEnforcement(final boolean enabled) {
    final RbacPreferences preferences = PolicyEnforcement.defaults();
    preferences.getPolicyEnforcement().getKnowledgeGraph().setEnabled(enabled);
    return preferences;
  }
}
