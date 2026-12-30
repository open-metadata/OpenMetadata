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
package org.openmetadata.service.apps.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.quartz.Scheduler;
import org.quartz.SchedulerMetaData;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.impl.jdbcjobstore.PostgreSQLDelegate;
import org.quartz.impl.jdbcjobstore.StdJDBCDelegate;
import org.quartz.simpl.RAMJobStore;

class AppSchedulerPropertiesTest {

  private static final String POSTGRES_DRIVER = "org.postgresql.Driver";

  @Test
  void localSchedulerKeepsJobsInMemoryAndStaysOutOfTheCluster() throws Exception {
    Properties properties = AppScheduler.quartzProperties(POSTGRES_DRIVER, false);
    properties.put("org.quartz.scheduler.instanceName", "AppSchedulerPropertiesTest");
    Scheduler scheduler = new StdSchedulerFactory(properties).getScheduler();
    try {
      SchedulerMetaData metaData = scheduler.getMetaData();
      assertEquals(RAMJobStore.class, metaData.getJobStoreClass());
      assertFalse(metaData.isJobStoreClustered());
    } finally {
      scheduler.shutdown();
    }
  }

  @Test
  void clusteredSchedulerUsesTheSharedJdbcStore() {
    Properties properties = AppScheduler.quartzProperties(POSTGRES_DRIVER, true);

    assertEquals(JobStoreTX.class.getName(), properties.get("org.quartz.jobStore.class"));
    assertEquals("true", properties.get("org.quartz.jobStore.isClustered"));
    assertEquals("QRTZ_", properties.get("org.quartz.jobStore.tablePrefix"));
  }

  @Test
  void clusteredSchedulerPicksTheDelegateForTheDatabase() {
    assertEquals(
        StdJDBCDelegate.class.getName(),
        AppScheduler.quartzProperties(ConnectionType.MYSQL.label, true)
            .get("org.quartz.jobStore.driverDelegateClass"));
    assertEquals(
        PostgreSQLDelegate.class.getName(),
        AppScheduler.quartzProperties(POSTGRES_DRIVER, true)
            .get("org.quartz.jobStore.driverDelegateClass"));
  }
}
