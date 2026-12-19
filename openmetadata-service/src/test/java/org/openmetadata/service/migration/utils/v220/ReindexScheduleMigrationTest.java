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
package org.openmetadata.service.migration.utils.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppSchedule;
import org.openmetadata.schema.entity.app.ScheduleTimeline;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

class ReindexScheduleMigrationTest {
  private static final String SHIPPED_CRON = "30 0 * * 0";

  @Test
  void aShippedWeeklyScheduleMovesToOnDemandRuns() {
    final ObjectNode application = application(ScheduleTimeline.CUSTOM, SHIPPED_CRON);

    assertTrue(ReindexScheduleMigration.retireShippedSchedule(application, SHIPPED_CRON));

    final App migrated = JsonUtils.readValue(application.toString(), App.class);
    assertEquals(ScheduleTimeline.NONE, migrated.getAppSchedule().getScheduleTimeline());
    assertNull(migrated.getAppSchedule().getCronExpression());
    assertEquals("SearchIndexingApplication", migrated.getName());
    assertFalse(ReindexScheduleMigration.retireShippedSchedule(application, SHIPPED_CRON));
  }

  @ParameterizedTest
  @CsvSource({"CUSTOM,0 3 * * *", "CUSTOM,0 0 * * 6", "WEEKLY,", "WEEKLY,30 0 * * 0", "NONE,"})
  void aScheduleAnOperatorChoseIsKept(final ScheduleTimeline timeline, final String cron) {
    final ObjectNode application = application(timeline, cron);
    final ObjectNode before = application.deepCopy();

    assertFalse(ReindexScheduleMigration.retireShippedSchedule(application, SHIPPED_CRON));
    assertEquals(before, application);
  }

  @Test
  void anApplicationWithoutAScheduleIsKept() {
    final ObjectNode application = (ObjectNode) JsonUtils.readTree("{\"name\":\"RdfIndexApp\"}");

    assertFalse(ReindexScheduleMigration.retireShippedSchedule(application, SHIPPED_CRON));
    assertFalse(application.has("appSchedule"));
  }

  @Test
  void aWeeklyScheduleChosenAgainAfterTheUpgradeIsKept() {
    final Handle handle = mock(Handle.class);
    final MigrationDAO migrationDAO = mock(MigrationDAO.class);
    when(migrationDAO.getSqlQuery(eq("2.2.0"), anyString())).thenReturn("already applied");

    ReindexScheduleMigration.retireOnce(migrationDAO, "2.2.0", handle, ConnectionType.MYSQL);

    verifyNoInteractions(handle);
  }

  @Test
  void aFailureContinuesTheUpgradeAndIsTriedAgain() {
    final Handle handle = mock(Handle.class);
    final MigrationDAO migrationDAO = mock(MigrationDAO.class);
    when(handle.createQuery(anyString())).thenThrow(new IllegalStateException("database down"));

    ReindexScheduleMigration.retireOnce(migrationDAO, "2.2.0", handle, ConnectionType.MYSQL);

    verify(migrationDAO, never()).upsertServerMigrationSQL(anyString(), anyString(), anyString());
  }

  private static ObjectNode application(final ScheduleTimeline timeline, final String cron) {
    return (ObjectNode)
        JsonUtils.readTree(
            JsonUtils.pojoToJson(
                new App()
                    .withName("SearchIndexingApplication")
                    .withAppSchedule(
                        new AppSchedule()
                            .withScheduleTimeline(timeline)
                            .withCronExpression(cron))));
  }
}
