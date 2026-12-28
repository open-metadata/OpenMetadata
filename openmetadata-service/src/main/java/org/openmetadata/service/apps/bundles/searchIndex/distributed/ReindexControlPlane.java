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

package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory.PoolWorkload;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchReindexLockDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;

/**
 * The database writes that show a reindex is alive — renewing its lock, touching the job, and
 * heartbeating its partitions — on a connection pool of their own.
 *
 * <p>On the request pool these writes waited behind the reindex's own reads. A reindex that held
 * most connections on a saturated database stalled its own heartbeat until the lock expired. Here
 * a write either completes within {@link #QUERY_TIMEOUT_SECONDS} or fails and is retried on the
 * next loop. See ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.
 *
 * <p>Until {@link #initialize} runs (unit tests, ops commands) the same DAOs come from the
 * request pool, as before.
 */
@Slf4j
public final class ReindexControlPlane {

  static final String POOL_NAME = "reindex-control";

  /** Lock refresh, job touch and partition heartbeat each run on one thread per server. */
  static final int POOL_MAX_SIZE = 3;

  /** A heartbeat that cannot finish in this time is already late; fail it and try again. */
  static final int QUERY_TIMEOUT_SECONDS = 10;

  private static volatile ReindexControlPlane pooled;
  private static volatile HikariDataSource pooledDataSource;

  private final SearchReindexLockDAO lockDAO;
  private final SearchIndexJobDAO jobDAO;
  private final SearchIndexPartitionDAO partitionDAO;

  private ReindexControlPlane(
      SearchReindexLockDAO lockDAO,
      SearchIndexJobDAO jobDAO,
      SearchIndexPartitionDAO partitionDAO) {
    this.lockDAO = lockDAO;
    this.jobDAO = jobDAO;
    this.partitionDAO = partitionDAO;
  }

  /** Builds the dedicated pool. Called once at server startup; later calls change nothing. */
  public static synchronized void initialize(HikariCPDataSourceFactory dataSourceFactory) {
    if (pooled == null) {
      final HikariDataSource dataSource =
          dataSourceFactory.buildSubsystemPool(
              POOL_NAME, POOL_MAX_SIZE, null, PoolWorkload.SHORT_STATEMENTS);
      final Jdbi jdbi = controlPlaneJdbi(dataSource, dataSourceFactory.getDriverClass());
      pooledDataSource = dataSource;
      pooled =
          new ReindexControlPlane(
              jdbi.onDemand(SearchReindexLockDAO.class),
              jdbi.onDemand(SearchIndexJobDAO.class),
              jdbi.onDemand(SearchIndexPartitionDAO.class));
      LOG.info("Reindex lock and heartbeat writes use their own connection pool '{}'", POOL_NAME);
    }
  }

  private static Jdbi controlPlaneJdbi(HikariDataSource dataSource, String driverClass) {
    final Jdbi jdbi = Jdbi.create(dataSource);
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.getConfig(SqlObjects.class)
        .setSqlLocator(new ConnectionAwareAnnotationSqlLocator(driverClass));
    final SqlStatements statements = jdbi.getConfig(SqlStatements.class);
    statements.setUnusedBindingAllowed(true);
    statements.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
    return jdbi;
  }

  /** Serves the given DAOs as the control plane until the returned handle is closed. */
  static synchronized AutoCloseable useForTesting(
      SearchReindexLockDAO lockDAO,
      SearchIndexJobDAO jobDAO,
      SearchIndexPartitionDAO partitionDAO) {
    final ReindexControlPlane previous = pooled;
    pooled = new ReindexControlPlane(lockDAO, jobDAO, partitionDAO);
    return () -> pooled = previous;
  }

  /** Closes the dedicated pool on server shutdown. */
  public static synchronized void shutdown() {
    pooled = null;
    if (pooledDataSource != null) {
      pooledDataSource.close();
      pooledDataSource = null;
    }
  }

  /** Whether lock and heartbeat writes run on their own pool rather than the request pool. */
  public static boolean usesDedicatedPool() {
    return pooled != null;
  }

  /** The dedicated control plane when initialized, otherwise the request pool's DAOs. */
  public static ReindexControlPlane of(CollectionDAO collectionDAO) {
    ReindexControlPlane current = pooled;
    return current != null
        ? current
        : new ReindexControlPlane(
            collectionDAO.searchReindexLockDAO(),
            collectionDAO.searchIndexJobDAO(),
            collectionDAO.searchIndexPartitionDAO());
  }

  public SearchReindexLockDAO lockDAO() {
    return lockDAO;
  }

  public SearchIndexJobDAO jobDAO() {
    return jobDAO;
  }

  public SearchIndexPartitionDAO partitionDAO() {
    return partitionDAO;
  }
}
