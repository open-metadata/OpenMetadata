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

package org.openmetadata.service.clients.pipeline.config.types;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.ApplicationPipeline;
import org.openmetadata.schema.metadataIngestion.OpenMetadataAppConfig;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.fernet.Fernet;

class ApplicationWorkflowConfigTest {

  private static final String TEST_FERNET_KEY = "GhtAEzEb5WD6bTLvwa24JA6ePHxfVLDjb8X4hMShmVY=";

  @AfterEach
  void clearKey() {
    Fernet.getInstance().setFernetKey((String) null);
  }

  @Test
  void runnersGetTheApplicationConfigDecrypted() {
    Fernet.getInstance().setFernetKey(TEST_FERNET_KEY);
    String password = Fernet.getInstance().encrypt("exporter-password");
    String token = Fernet.getInstance().encrypt("private-token");
    IngestionPipeline pipeline =
        applicationPipeline(
            Map.of(
                "type",
                "MetadataExporter",
                "connectionConfig",
                Map.of("hostPort", "warehouse:443", "password", password),
                "hosts",
                List.of(Map.of("password", password))),
            Map.of("token", token));
    String stored = JsonUtils.pojoToJson(pipeline);

    OpenMetadataAppConfig config =
        new ApplicationWorkflowConfig().buildOMApplicationConfig(pipeline);

    assertEquals(
        Map.of(
            "type",
            "MetadataExporter",
            "connectionConfig",
            Map.of("hostPort", "warehouse:443", "password", "exporter-password"),
            "hosts",
            List.of(Map.of("password", "exporter-password"))),
        config.getAppConfig());
    assertEquals(Map.of("token", "private-token"), config.getAppPrivateConfig());
    assertEquals(stored, JsonUtils.pojoToJson(pipeline));
  }

  @Test
  void withoutAKeyTheApplicationConfigIsHandedOnAsStored() {
    String token = "fernet:not-decryptable-here";
    IngestionPipeline pipeline =
        applicationPipeline(Map.of("password", token, "port", 443), Map.of("token", token));

    OpenMetadataAppConfig config =
        new ApplicationWorkflowConfig().buildOMApplicationConfig(pipeline);

    assertEquals(Map.of("password", token, "port", 443), config.getAppConfig());
    assertEquals(Map.of("token", token), config.getAppPrivateConfig());
  }

  private static IngestionPipeline applicationPipeline(Object appConfig, Object privateConfig) {
    return new IngestionPipeline()
        .withName("exporter")
        .withPipelineType(PipelineType.APPLICATION)
        .withSourceConfig(
            new SourceConfig()
                .withConfig(
                    new ApplicationPipeline()
                        .withSourcePythonClass("exporter.App")
                        .withAppConfig(appConfig)
                        .withAppPrivateConfig(privateConfig)));
  }
}
