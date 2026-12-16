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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.slf4j.LoggerFactory;

/** The startup check of the Knowledge Graph policy filter reports what it cannot confirm. */
class RdfRepositoryPolicyFilterCheckTest {

  @Test
  void aStoreThatCannotBeReachedIsReportedAsAWarning() {
    final RdfStorageInterface storage = mock(RdfStorageInterface.class);
    when(storage.supportsPolicyAst())
        .thenThrow(new IllegalStateException("Could not verify Fuseki dataset configuration"));

    assertEquals(1, policyFilterWarnings(storage).size());
  }

  @Test
  void aStoreThatAnswersIsNotReportedByTheRepository() {
    final RdfStorageInterface storage = mock(RdfStorageInterface.class);
    when(storage.supportsPolicyAst()).thenReturn(true);

    assertEquals(List.of(), policyFilterWarnings(storage));
  }

  private static List<ILoggingEvent> policyFilterWarnings(final RdfStorageInterface storage) {
    final RdfRepository repository =
        new RdfRepository(new RdfConfiguration().withEnabled(true), storage, null);
    final Logger logger = (Logger) LoggerFactory.getLogger(RdfRepository.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      repository.checkPolicyFilter();
      return appender.list.stream()
          .filter(event -> event.getLevel() == Level.WARN)
          .filter(event -> event.getFormattedMessage().contains("policy filter"))
          .toList();
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }
}
