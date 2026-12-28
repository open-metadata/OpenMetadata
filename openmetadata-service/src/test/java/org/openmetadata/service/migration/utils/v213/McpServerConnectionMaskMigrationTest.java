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

package org.openmetadata.service.migration.utils.v213;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

class McpServerConnectionMaskMigrationTest {

  private static final String STORED_SERVER =
      """
      {"name": "github",
       "description": "keeps its text",
       "connectionConfig": {
         "command": "npx",
         "args": ["--token=argument-secret", "server-github"],
         "env": {"GITHUB_TOKEN": "env-secret", "MODE": "read"},
         "url": "https://user:url-secret@example.com/mcp",
         "timeout": 3000},
       "changeDescription": {"fieldsUpdated": [
         {"name": "connectionConfig", "oldValue": "{\\"env\\":{\\"GITHUB_TOKEN\\":\\"old-secret\\"}}",
          "newValue": {"env": {"GITHUB_TOKEN": "env-secret"}}},
         {"name": "description", "oldValue": "before", "newValue": "keeps its text"}]},
       "incrementalChangeDescription": {"fieldsAdded": [
         {"name": "connectionConfig.env", "newValue": "added-secret"}]}}
      """;

  @Test
  void aStoredServerKeepsOnlyTheMaskOfEachConnectionValue() {
    final ObjectNode server = (ObjectNode) JsonUtils.readTree(STORED_SERVER);

    assertTrue(McpServerConnectionMaskMigration.maskServer(server));

    final String masked = server.toString();
    for (String secret :
        new String[] {
          "argument-secret",
          "server-github",
          "env-secret",
          "read",
          "url-secret",
          "old-secret",
          "added-secret"
        }) {
      assertFalse(masked.contains(secret), secret);
    }
    assertEquals("*********", server.at("/connectionConfig/env/GITHUB_TOKEN").asText());
    assertEquals("npx", server.at("/connectionConfig/command").asText());
    assertEquals(3000, server.at("/connectionConfig/timeout").asInt());
    assertEquals("before", server.at("/changeDescription/fieldsUpdated/1/oldValue").asText());
  }

  @Test
  void aServerAlreadyMaskedIsLeftAsItIs() {
    final ObjectNode server = (ObjectNode) JsonUtils.readTree(STORED_SERVER);
    McpServerConnectionMaskMigration.maskServer(server);
    final String once = server.toString();

    assertFalse(McpServerConnectionMaskMigration.maskServer(server));
    assertEquals(once, server.toString());
    assertFalse(
        McpServerConnectionMaskMigration.maskServer(
            (ObjectNode) JsonUtils.readTree("{\"name\": \"no-connection\"}")));
  }
}
