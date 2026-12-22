/*
 *  Copyright 2025 Collate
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

package org.openmetadata.mcp.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage.TokenKind;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.mcp.McpAppConstants;
import org.openmetadata.service.jdbi3.CollectionDAO;

class McpUsageRecorderTest {

  private CollectionDAO.AppExtensionTimeSeries dao;
  private MockedStatic<Entity> entityStatic;

  @BeforeEach
  void setUp() {
    dao = mock(CollectionDAO.AppExtensionTimeSeries.class);
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    when(collectionDAO.appExtensionTimeSeriesDao()).thenReturn(dao);

    entityStatic = Mockito.mockStatic(Entity.class);
    entityStatic.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
  }

  @AfterEach
  void tearDown() {
    entityStatic.close();
  }

  @Test
  void recordWritesUsageRowWhenAppRegistered() {
    UUID appId = UUID.randomUUID();
    stubMcpApp(appId, McpAppConstants.MCP_APP_NAME);

    long before = System.currentTimeMillis();
    McpUsageRecorder.record("search_metadata", callerNamed("alice"), true, null, null);
    long after = System.currentTimeMillis();

    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> ext = ArgumentCaptor.forClass(String.class);
    verify(dao, times(1)).insert(json.capture(), ext.capture());
    assertThat(ext.getValue()).isEqualTo("limits");

    McpToolCallUsage decoded = JsonUtils.readValue(json.getValue(), McpToolCallUsage.class);
    assertThat(decoded.getAppId()).isEqualTo(appId);
    assertThat(decoded.getAppName()).isEqualTo(McpAppConstants.MCP_APP_NAME);
    assertThat(decoded.getToolName()).isEqualTo("search_metadata");
    assertThat(decoded.getUserName()).isEqualTo("alice");
    assertThat(decoded.getSuccess()).isTrue();
    assertThat(decoded.getExtension()).isEqualTo(AppExtension.ExtensionType.LIMITS);
    assertThat(decoded.getTimestamp()).isBetween(before, after);
  }

  /**
   * The {@code apps_extension_time_series} table has generated columns {@code appId},
   * {@code appName}, and {@code timestamp} that read from the JSON payload using those exact
   * property names. If the serialized field names ever drift (rename, missing field) the rows
   * still insert but the columns become null, breaking every read query. Lock the on-the-wire
   * names so the contract is checked at build time rather than via a failing prod query.
   */
  @Test
  void serializedJsonContainsGeneratedColumnFieldNames() {
    stubMcpApp(UUID.randomUUID(), McpAppConstants.MCP_APP_NAME);

    McpUsageRecorder.record("any_tool", callerNamed("alice"), true, null, null);

    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(dao).insert(json.capture(), eq("limits"));
    String raw = json.getValue();
    assertThat(raw).contains("\"appId\":");
    assertThat(raw).contains("\"appName\":");
    assertThat(raw).contains("\"timestamp\":");
    assertThat(raw).contains("\"extension\":\"limits\"");
  }

  @Test
  void recordSkipsWhenMcpApplicationNotInitialized() {
    stubMcpAppLookup(null);

    McpUsageRecorder.record("any_tool", callerNamed("alice"), true, null, null);

    verify(dao, never()).insert(anyString(), anyString());
  }

  @Test
  void recordSwallowsDaoException() {
    stubMcpApp(UUID.randomUUID(), McpAppConstants.MCP_APP_NAME);
    doThrow(new RuntimeException("db down")).when(dao).insert(anyString(), eq("limits"));

    McpUsageRecorder.record("create_entity", callerNamed("alice"), false, null, null);

    verify(dao, times(1)).insert(anyString(), eq("limits"));
  }

  @Test
  void recordCapturesFailureFlag() {
    stubMcpApp(UUID.randomUUID(), McpAppConstants.MCP_APP_NAME);

    McpUsageRecorder.record("patch_entity", callerNamed("bob"), false, null, null);

    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(dao).insert(json.capture(), eq("limits"));
    McpToolCallUsage decoded = JsonUtils.readValue(json.getValue(), McpToolCallUsage.class);
    assertThat(decoded.getSuccess()).isFalse();
  }

  @Test
  void recordCapturesPhase3Metadata() {
    stubMcpApp(UUID.randomUUID(), McpAppConstants.MCP_APP_NAME);

    McpUsageRecorder.record(
        "create_entity",
        new McpCaller("bob", "Claude Desktop", null, null, null),
        false,
        342L,
        McpToolCallUsage.ErrorCategory.AUTH);

    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(dao).insert(json.capture(), eq("limits"));
    McpToolCallUsage decoded = JsonUtils.readValue(json.getValue(), McpToolCallUsage.class);
    assertThat(decoded.getLatencyMs()).isEqualTo(342L);
    assertThat(decoded.getErrorCategory()).isEqualTo(McpToolCallUsage.ErrorCategory.AUTH);
    assertThat(decoded.getClientName()).isEqualTo("Claude Desktop");
  }

  @Test
  void recordStoresTheCredentialOfTheCall() {
    stubMcpApp(UUID.randomUUID(), McpAppConstants.MCP_APP_NAME);

    McpUsageRecorder.record(
        "search_metadata",
        new McpCaller("alice", "Claude Desktop", TokenKind.BOT, null, "ingestion-bot"),
        true,
        null,
        null);

    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(dao).insert(json.capture(), eq("limits"));
    McpToolCallUsage decoded = JsonUtils.readValue(json.getValue(), McpToolCallUsage.class);
    assertThat(decoded.getTokenKind()).isEqualTo(TokenKind.BOT);
    assertThat(decoded.getOauthClientId()).isNull();
    assertThat(decoded.getActingBotUser()).isEqualTo("ingestion-bot");
  }

  @Test
  void recordStoresTheClientOfAnOAuthCall() {
    stubMcpApp(UUID.randomUUID(), McpAppConstants.MCP_APP_NAME);

    McpUsageRecorder.record(
        "search_metadata",
        new McpCaller("alice", "Claude Desktop", TokenKind.O_AUTH, "client-1", null),
        true,
        null,
        null);

    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(dao).insert(json.capture(), eq("limits"));
    McpToolCallUsage decoded = JsonUtils.readValue(json.getValue(), McpToolCallUsage.class);
    assertThat(decoded.getTokenKind()).isEqualTo(TokenKind.O_AUTH);
    assertThat(decoded.getOauthClientId()).isEqualTo("client-1");
    assertThat(decoded.getActingBotUser()).isNull();
  }

  private static McpCaller callerNamed(String userName) {
    return new McpCaller(userName, null, null, null, null);
  }

  private void stubMcpApp(UUID appId, String appName) {
    stubMcpAppLookup(new App().withId(appId).withName(appName));
  }

  private void stubMcpAppLookup(App app) {
    entityStatic
        .when(
            () ->
                Entity.findEntityByNameOrNull(
                    Entity.APPLICATION, McpAppConstants.MCP_APP_NAME, Include.ALL))
        .thenReturn(app);
  }
}
