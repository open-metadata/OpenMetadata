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
package org.openmetadata.service.apps.bundles.insights.workflows.dataAssets;

import static es.co.elastic.clients.elasticsearch._types.ErrorResponse.of;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.apps.logging.AppRunLogAppender.MDC_APP_RUN_ID;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import es.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.hc.core5.http.MessageConstraintException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.ServiceFilter;
import org.openmetadata.service.apps.bundles.insights.search.DataInsightsSearchInterface;
import org.openmetadata.service.exception.SearchIndexException;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import os.org.opensearch.client.opensearch._types.ErrorResponse;
import os.org.opensearch.client.opensearch._types.OpenSearchException;

class DataAssetsWorkflowDeleteTest {
  private static final long SNAPSHOT_TIMESTAMP = 1_700_000_000_000L;
  private static final String STREAM = "catalog-di-data-assets-table";
  private static final String PRIVATE_FILTER = "private-service";
  private static final String PRIVATE_RESPONSE = "private-response-value";

  private enum DeleteStep {
    RETENTION,
    REPLACEMENT,
    FILTERED_REPLACEMENT
  }

  private record DeleteFailure(
      DeleteStep step,
      Exception cause,
      String operation,
      String status,
      String causeType,
      String reason) {

    @Override
    public String toString() {
      return operation + " / HTTP status " + status;
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("snapshotDeleteFailures")
  void snapshotDeleteFailureReportsSafeOperationContext(DeleteFailure testCase) throws IOException {
    SearchClient client = mock(SearchClient.class);
    DataAssetsWorkflow workflow = newWorkflow(testCase, client);
    Logger logger = (Logger) LoggerFactory.getLogger(DataAssetsWorkflow.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try (var runId = MDC.putCloseable(MDC_APP_RUN_ID, "1700000000000")) {
      SearchIndexException failure =
          assertThrows(
              SearchIndexException.class, () -> workflow.deletePreviousSnapshots(STREAM, STREAM));
      assertSame(testCase.cause(), failure.getCause());
      assertSafeDeleteFailure(testCase, failure, appender.list);
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  private static Stream<DeleteFailure> snapshotDeleteFailures() {
    return Stream.of(
        new DeleteFailure(
            DeleteStep.RETENTION,
            new IOException(
                PRIVATE_RESPONSE, new MessageConstraintException("Maximum header count exceeded")),
            "retention delete",
            "unavailable",
            "MessageConstraintException",
            "Maximum header count exceeded"),
        new DeleteFailure(
            DeleteStep.REPLACEMENT,
            new OpenSearchException(
                ErrorResponse.of(
                    r -> r.status(429).error(e -> e.type("rejected").reason(PRIVATE_RESPONSE)))),
            "current-window delete",
            "429",
            "OpenSearchException",
            "OpenSearchException"),
        new DeleteFailure(
            DeleteStep.REPLACEMENT,
            new ElasticsearchException(
                "delete_by_query",
                of(r -> r.status(403).error(e -> e.type("forbidden").reason(PRIVATE_RESPONSE)))),
            "current-window delete",
            "403",
            "ElasticsearchException",
            "ElasticsearchException"),
        new DeleteFailure(
            DeleteStep.FILTERED_REPLACEMENT,
            new IOException(),
            "service-filtered current-window delete",
            "unavailable",
            "IOException",
            "IOException"));
  }

  private static DataAssetsWorkflow newWorkflow(DeleteFailure testCase, SearchClient client)
      throws IOException {
    DataAssetsConfig config = new DataAssetsConfig().withEnabled(true);
    switch (testCase.step()) {
      case RETENTION -> doThrow(testCase.cause())
          .when(client)
          .deleteByRangeQuery(
              eq(STREAM), eq("@timestamp"), isNull(), isNull(), isNull(), anyLong());
      case REPLACEMENT -> doThrow(testCase.cause())
          .when(client)
          .deleteByRangeQuery(
              eq(STREAM), eq("@timestamp"), isNull(), anyLong(), isNull(), anyLong());
      case FILTERED_REPLACEMENT -> {
        config.withServiceFilter(new ServiceFilter().withServiceName(PRIVATE_FILTER));
        doThrow(testCase.cause())
            .when(client)
            .deleteByRangeAndTerm(
                eq(STREAM),
                eq("@timestamp"),
                isNull(),
                anyLong(),
                isNull(),
                anyLong(),
                eq("service.name.keyword"),
                eq(PRIVATE_FILTER));
      }
    }
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getSearchClient()).thenReturn(client);
    return new DataAssetsWorkflow(
        config,
        SNAPSHOT_TIMESTAMP,
        100,
        Optional.empty(),
        Set.of(),
        null,
        repository,
        mock(DataInsightsSearchInterface.class));
  }

  private static void assertSafeDeleteFailure(
      DeleteFailure testCase, SearchIndexException failure, List<ILoggingEvent> events) {
    String message = failure.getIndexingError().getMessage();
    assertEquals(testCase.reason(), failure.getIndexingError().getReason());
    assertTrue(message.contains(testCase.operation()) && message.contains(STREAM), message);
    assertTrue(message.contains("status " + testCase.status()), message);
    assertFalse(message.contains(PRIVATE_RESPONSE) || message.contains(PRIVATE_FILTER), message);
    assertEquals(1, events.size(), "Expected one actionable failure log");
    ILoggingEvent event = events.getFirst();
    IThrowableProxy loggedCause = event.getThrowableProxy();
    assertNotNull(loggedCause, "Expected a safe stack in the failure log");
    String log = event.getFormattedMessage() + ThrowableProxyUtil.asString(loggedCause);
    assertTrue(
        log.contains("1700000000000")
            && log.contains(testCase.operation())
            && log.contains(STREAM)
            && log.contains("status " + testCase.status()),
        log);
    assertTrue(log.contains(testCase.causeType()), log);
    assertTrue(loggedCause.getStackTraceElementProxyArray().length > 0, log);
    assertFalse(log.contains(PRIVATE_RESPONSE) || log.contains(PRIVATE_FILTER), log);
  }
}
