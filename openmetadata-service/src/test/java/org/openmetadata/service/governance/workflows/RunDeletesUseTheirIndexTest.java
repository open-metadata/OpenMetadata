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
package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flowable.engine.impl.cfg.StandaloneProcessEngineConfiguration;
import org.junit.jupiter.api.Test;

class RunDeletesUseTheirIndexTest {
  private static final String HINT = "/*+ INDEX(r) */ ";
  private static final Map<String, String> FLOWABLE_MAPPERS =
      Map.of(
          "deleteActivityInstancesByProcessInstanceId",
              "org/flowable/db/mapping/entity/ActivityInstance.xml",
          "deleteTasksByExecutionId", "org/flowable/task/service/db/mapping/entity/Task.xml",
          "deleteVariableInstancesByExecutionId",
              "org/flowable/variable/service/db/mapping/entity/VariableInstance.xml",
          "deleteVariableInstancesByTaskId",
              "org/flowable/variable/service/db/mapping/entity/VariableInstance.xml",
          "deleteIdentityLinksByTaskId",
              "org/flowable/identitylink/service/db/mapping/entity/IdentityLink.xml",
          "deleteIdentityLinksByProcessInstanceId",
              "org/flowable/identitylink/service/db/mapping/entity/IdentityLink.xml",
          "deleteEventSubscriptionsByExecutionId",
              "org/flowable/eventsubscription/service/db/mapping/entity/EventSubscription.xml");

  private final RunDeletesUseTheirIndex factory = new RunDeletesUseTheirIndex(false);

  @Test
  void aRunEndingDeleteRunsItsIndexedCopy() {
    assertEquals(
        "deleteVariableInstancesByExecutionIdUsingItsIndex",
        factory.mapStatement("deleteVariableInstancesByExecutionId"));
  }

  @Test
  void theEngineCanStillAddItsServicesMappersAfterInstall() {
    StandaloneProcessEngineConfiguration configuration = new StandaloneProcessEngineConfiguration();
    RunDeletesUseTheirIndex.install(configuration);
    configuration.getCustomMybatisXMLMappers().addAll(Set.of("a/service/Mapper.xml"));
    assertEquals(
        Set.of(RunDeletesUseTheirIndex.MAPPER, "a/service/Mapper.xml"),
        configuration.getCustomMybatisXMLMappers());
    assertInstanceOf(RunDeletesUseTheirIndex.class, configuration.getDbSqlSessionFactory());
  }

  @Test
  void everyOtherStatementRunsAsFlowableWroteIt() {
    assertEquals("deleteExecution", factory.mapStatement("deleteExecution"));
  }

  @Test
  void everyCopyIsFlowablesDeleteWithOnlyTheIndexHintAdded() throws IOException {
    assertEquals(FLOWABLE_MAPPERS.keySet(), RunDeletesUseTheirIndex.STATEMENTS);
    String copies = resource(RunDeletesUseTheirIndex.MAPPER);
    for (Map.Entry<String, String> flowable : FLOWABLE_MAPPERS.entrySet()) {
      String copy = deleteBody(copies, flowable.getKey() + RunDeletesUseTheirIndex.SUFFIX);
      assertTrue(copy.startsWith("delete " + HINT), copy);
      assertEquals(deleteBody(resource(flowable.getValue()), flowable.getKey()), withoutHint(copy));
    }
  }

  private static String withoutHint(String copy) {
    return copy.replace(HINT, "").replace(" r where r.", " where ");
  }

  private static String deleteBody(String mapper, String id) {
    Matcher delete =
        Pattern.compile("<delete id=\"" + id + "\"[^>]*>(.*?)</delete>", Pattern.DOTALL)
            .matcher(mapper);
    assertTrue(delete.find(), id);
    return delete.group(1).strip().replaceAll("\\s+", " ");
  }

  private static String resource(String path) throws IOException {
    try (InputStream in =
        RunDeletesUseTheirIndexTest.class.getClassLoader().getResourceAsStream(path)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
