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

package org.openmetadata.service.util;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;

/**
 * The operations CLI starts the in-memory app scheduler, never the clustered one: a clustered node
 * would claim the server's scheduled triggers and run other apps in the CLI process.
 * ADR:2026-12-07-cli-app-scheduler-does-not-join-the-cluster
 */
@AnalyzeClasses(
    packages = "org.openmetadata.service.util",
    importOptions = ImportOption.DoNotIncludeTests.class)
class OperationsAppSchedulerArchitectureTest {

  @ArchTest
  static final ArchRule operationsNeverJoinTheSchedulerCluster =
      noClasses()
          .that()
          .areAssignableTo(OpenMetadataOperations.class)
          .should()
          .callMethod(
              AppScheduler.class,
              "initialize",
              OpenMetadataApplicationConfig.class,
              CollectionDAO.class,
              SearchRepository.class);

  @ArchTest
  static final ArchRule operationsStartTheLocalScheduler =
      classes()
          .that()
          .areAssignableTo(OpenMetadataOperations.class)
          .should()
          .callMethod(
              AppScheduler.class,
              "initializeLocal",
              OpenMetadataApplicationConfig.class,
              CollectionDAO.class,
              SearchRepository.class);
}
