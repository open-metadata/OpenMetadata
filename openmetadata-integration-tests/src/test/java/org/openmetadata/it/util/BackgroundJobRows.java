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

package org.openmetadata.it.util;

import com.fasterxml.jackson.databind.JsonNode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/** Direct reads and writes of background_jobs rows, for checks the REST API cannot make. */
public final class BackgroundJobRows {
  private BackgroundJobRows() {}

  /** Inserts a RUNNING job, which no worker claims, with its last heartbeat at updatedAt. */
  public static long insertRunning(
      String jobType, String jobArgs, String createdBy, long updatedAt) {
    return insert(jobType, jobArgs, createdBy, "RUNNING", updatedAt, null);
  }

  /** Inserts a PENDING job that no worker claims before runAt. */
  public static long insertPending(String jobType, String jobArgs, String createdBy, long runAt) {
    return insert(jobType, jobArgs, createdBy, "PENDING", System.currentTimeMillis(), runAt);
  }

  private static long insert(
      String jobType,
      String jobArgs,
      String createdBy,
      String status,
      long updatedAt,
      Long runAt) {
    String jsonArgs =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES
            ? "CAST(:jobArgs AS jsonb)"
            : "CAST(:jobArgs AS JSON)";
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createUpdate(
                        "INSERT INTO background_jobs "
                            + "(jobType, methodName, jobArgs, status, createdBy, createdAt, updatedAt, runAt) "
                            + "VALUES (:jobType, 'BackgroundJobRows', "
                            + jsonArgs
                            + ", :status, :createdBy, :updatedAt, :updatedAt, :runAt)")
                    .bind("jobType", jobType)
                    .bind("jobArgs", jobArgs)
                    .bind("status", status)
                    .bind("createdBy", createdBy)
                    .bind("updatedAt", updatedAt)
                    .bind("runAt", runAt)
                    .executeAndReturnGeneratedKeys("id")
                    .mapTo(Long.class)
                    .one());
  }

  public static JsonNode storedJobArgs(long id) {
    return JsonUtils.readTree(storedColumn(id, "jobArgs"));
  }

  public static String storedStatus(long id) {
    return storedColumn(id, "status");
  }

  public static void delete(long id) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate("DELETE FROM background_jobs WHERE id = :id")
                    .bind("id", id)
                    .execute());
  }

  private static String storedColumn(long id, String column) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT " + column + " FROM background_jobs WHERE id = :id")
                    .bind("id", id)
                    .mapTo(String.class)
                    .one());
  }
}
