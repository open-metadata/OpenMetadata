package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jobs.BackgroundJobException;
import org.openmetadata.service.jobs.BackgroundJobTypes;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.jobs.JobHandler;

class TestCaseResultScopeRefreshJobTest {
  @Test
  void aFailedSourceDoesNotKeepLaterSourcesFromRefreshing() {
    final JobDAO jobs = mock(JobDAO.class);
    final EntityReference failed =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    final EntityReference healthy =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    final BackgroundJob job =
        new BackgroundJob()
            .withId(1L)
            .withJobArgs(Map.of("sources", List.of(failed, healthy), "attempt", 1));
    try (var entities = mockStatic(Entity.class);
        var resultScopes = mockStatic(TestCaseResultDomains.class)) {
      entities.when(Entity::getJobDAO).thenReturn(jobs);
      resultScopes
          .when(() -> TestCaseResultDomains.refresh(any(), eq(failed)))
          .thenThrow(new IOException("Could not write result scope"));

      assertThrows(
          BackgroundJobException.class, () -> new TestCaseResultScopeRefreshJob().runJob(job));
      resultScopes.verify(() -> TestCaseResultDomains.refresh(any(), eq(healthy)));
      final ArgumentCaptor<String> retry = ArgumentCaptor.forClass(String.class);
      verify(jobs)
          .insertJob(
              eq(BackgroundJobTypes.TEST_RESULT_SCOPE_REFRESH),
              any(JobHandler.class),
              retry.capture(),
              eq("system"),
              anyLong());
      final var args = JsonUtils.readTree(retry.getValue());
      assertEquals(2, args.path("attempt").asInt());
      assertEquals(1, args.path("sources").size());
      assertEquals(failed.getId().toString(), args.path("sources").path(0).path("id").asText());
    }
  }
}
