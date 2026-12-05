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

package org.openmetadata.service.resources.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.security.Principal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.glassfish.jersey.server.model.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolPolicy;
import org.openmetadata.schema.api.mcp.MCPToolStatus;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.apps.bundles.mcp.McpToolRegistry;
import org.openmetadata.service.apps.bundles.mcp.McpToolRegistry.ToolDescriptor;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.SettingsManagedByEnvironmentException;
import org.openmetadata.service.exception.SystemSettingsException;
import org.openmetadata.service.mcp.McpConfigurationStore;
import org.openmetadata.service.mcp.McpConfigurationVersion;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;

class SystemResourceMcpConfigurationTest {
  private static final String ADMIN = "admin";

  private Authorizer authorizer;
  private SecurityContext securityContext;
  private McpConfigurationStore store;
  private SecurityConfigurationManager securityManager;
  private MockedStatic<McpConfigurationStore> storeFactory;
  private MockedStatic<SettingsCache> settingsCache;
  private MockedStatic<SecurityConfigurationManager> securityConfiguration;
  private SystemResource resource;

  @BeforeEach
  void setUp() {
    authorizer = mock(Authorizer.class);
    securityContext = securityContextFor(ADMIN);
    store = mock(McpConfigurationStore.class);
    securityManager = mock(SecurityConfigurationManager.class);
    storeFactory = mockStatic(McpConfigurationStore.class, CALLS_REAL_METHODS);
    storeFactory.when(McpConfigurationStore::create).thenReturn(store);
    settingsCache = mockStatic(SettingsCache.class);
    securityConfiguration = mockStatic(SecurityConfigurationManager.class);
    securityConfiguration
        .when(SecurityConfigurationManager::getInstance)
        .thenReturn(securityManager);
    McpToolRegistry.setTools(
        List.of(
            new ToolDescriptor("search_metadata", "Search Metadata", "Search", true, false),
            new ToolDescriptor("patch_entity", "Patch Entity", "Patch", false, true)));
    resource = new SystemResource(authorizer);
  }

  @AfterEach
  void tearDown() {
    McpToolRegistry.setTools(List.of());
    securityConfiguration.close();
    settingsCache.close();
    storeFactory.close();
  }

  @Test
  void getMcpConfigurationReturnsStoredValueWithGeneralSettingsETag() {
    final MCPConfiguration stored = configuration("https://om.example").withReadOnly(true);
    when(store.readSnapshot()).thenReturn(new McpConfigurationStore.Snapshot(stored, stored));

    final Response response = resource.getMCPConfiguration(securityContext);

    assertThat(response.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
    assertThat(response.getEntity()).isEqualTo(stored);
    assertThat(response.getHeaderString(HttpHeaders.ETAG))
        .isEqualTo(
            McpConfigurationVersion.toETag(McpConfigurationVersion.ofGeneralSettings(stored)));

    when(store.readSnapshot())
        .thenReturn(new McpConfigurationStore.Snapshot(null, new MCPConfiguration()));
    assertThat(resource.getMCPConfiguration(securityContext).getStatus())
        .isEqualTo(Response.Status.NOT_FOUND.getStatusCode());
  }

  @Test
  void listMcpToolStatusesReadsStoredPolicyWithToolPolicyETagAndNoSideEffects() {
    final MCPConfiguration stored = new MCPConfiguration().withReadOnly(true);
    when(store.readSnapshot()).thenReturn(new McpConfigurationStore.Snapshot(stored, stored));

    final Response response = resource.getMCPToolStatuses(securityContext);

    verify(authorizer).authorizeAdmin(securityContext);
    verifyNoInteractions(securityManager);
    settingsCache.verifyNoInteractions();
    @SuppressWarnings("unchecked")
    final List<MCPToolStatus> statuses = (List<MCPToolStatus>) response.getEntity();
    assertThat(statuses)
        .extracting(MCPToolStatus::getName, MCPToolStatus::getEnabled)
        .containsExactly(tuple("search_metadata", true), tuple("patch_entity", false));
    assertThat(response.getHeaderString(HttpHeaders.ETAG))
        .isEqualTo(McpConfigurationVersion.toETag(McpConfigurationVersion.ofToolPolicy(stored)));
    assertThat(resource.listMCPToolStatuses(securityContext)).isEqualTo(statuses);
  }

  @Test
  void getMcpToolPolicyReturnsTheDeploymentPolicyWithItsETagWhenNothingIsStored() {
    final MCPConfiguration deployment =
        new MCPConfiguration()
            .withReadOnly(true)
            .withDisabledTools(new LinkedHashSet<>(List.of("sparql_query", "patch_entity")));
    when(store.readSnapshot()).thenReturn(new McpConfigurationStore.Snapshot(null, deployment));

    final Response response = resource.getMCPToolPolicy(securityContext);

    verify(authorizer).authorizeAdmin(securityContext);
    final MCPToolPolicy policy = (MCPToolPolicy) response.getEntity();
    assertThat(policy.getReadOnly()).isTrue();
    assertThat(policy.getDisabledTools()).containsExactly("patch_entity", "sparql_query");
    assertThat(response.getHeaderString(HttpHeaders.ETAG))
        .isEqualTo(McpConfigurationVersion.toETag(McpConfigurationVersion.ofToolPolicy(deployment)))
        .isEqualTo(McpConfigurationVersion.toETag(McpConfigurationVersion.ofToolPolicy(policy)));
  }

  @Test
  void javaCallersKeepTheirSignaturesAndSaveWithoutAPrecondition() {
    final MCPToolPolicy policy =
        new MCPToolPolicy().withReadOnly(false).withDisabledTools(Set.of("patch_entity"));
    when(store.updateToolPolicy(policy, null, ADMIN)).thenReturn(policy);
    final MCPConfiguration requested = configuration("https://om.example");
    final JsonNode requestBody = JsonUtils.valueToTree(requested);
    when(store.updateConfiguration(eq(requestBody), eq(requested), isNull(), eq(ADMIN)))
        .thenReturn(requested);

    assertThat(resource.updateMCPToolPolicy(securityContext, policy)).isSameAs(policy);
    assertThat(resource.updateMCPConfigurationPayload(securityContext, requestBody).getStatus())
        .isEqualTo(Response.Status.OK.getStatusCode());
    verify(securityManager, times(2)).reloadSecuritySystem();
    assertThatThrownBy(() -> resource.updateMCPToolPolicy(securityContext, (MCPToolPolicy) null))
        .isInstanceOf(BadRequestException.class);
  }

  @Test
  void updateMcpToolPolicyForwardsIfMatchSavesReloadsAndReturnsNewETag() {
    final JsonNode requestBody =
        JsonUtils.readTree("{\"readOnly\":true,\"disabledTools\":[\"search_metadata\"]}");
    final MCPToolPolicy saved =
        new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of("search_metadata"));
    when(store.updateToolPolicy(any(MCPToolPolicy.class), eq("v1"), eq(ADMIN))).thenReturn(saved);

    final Response response =
        resource.updateMCPToolPolicy(securityContext, "W/\"v1\"", requestBody);

    assertThat(response.getEntity()).isSameAs(saved);
    assertThat(response.getHeaderString(HttpHeaders.ETAG))
        .isEqualTo(McpConfigurationVersion.toETag(McpConfigurationVersion.ofToolPolicy(saved)));
    final InOrder order = inOrder(authorizer, store, securityManager);
    order.verify(authorizer).authorizeAdmin(securityContext);
    order.verify(store).updateToolPolicy(any(MCPToolPolicy.class), eq("v1"), eq(ADMIN));
    order.verify(securityManager).reloadSecuritySystem();
  }

  @Test
  void updateMcpToolPolicyRejectsBodiesWithoutReadOnlyAndNonAdmins() {
    assertThatThrownBy(() -> resource.updateMCPToolPolicy(securityContext, null, null))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("boolean readOnly");
    final JsonNode withoutReadOnly = JsonUtils.readTree("{\"disabledTools\":[]}");
    assertThatThrownBy(() -> resource.updateMCPToolPolicy(securityContext, null, withoutReadOnly))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("boolean readOnly");
    verifyNoInteractions(store, securityManager);

    doThrow(new AuthorizationException("Admin only"))
        .when(authorizer)
        .authorizeAdmin(securityContext);
    assertThatThrownBy(
            () ->
                resource.updateMCPToolPolicy(
                    securityContext, null, JsonUtils.readTree("{\"readOnly\":false}")))
        .isInstanceOf(AuthorizationException.class);
  }

  @Test
  void updateConfigurationSavesThroughStoreWithIfMatchAndMapsStoreFailures() {
    assertThat(Resource.from(SystemResource.class)).isNotNull();
    final MCPConfiguration requested = configuration("https://om.example");
    final JsonNode requestBody = JsonUtils.valueToTree(requested);
    when(store.updateConfiguration(eq(requestBody), eq(requested), eq("v7"), eq(ADMIN)))
        .thenReturn(requested);
    when(store.updateConfiguration(eq(requestBody), eq(requested), isNull(), eq(ADMIN)))
        .thenReturn(requested);

    final Response ok =
        resource.updateMCPConfigurationPayload(securityContext, "\"v7\"", requestBody);
    assertThat(ok.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
    assertThat(ok.getHeaderString(HttpHeaders.ETAG))
        .isEqualTo(
            McpConfigurationVersion.toETag(McpConfigurationVersion.ofGeneralSettings(requested)));
    assertThat(resource.updateMCPConfiguration(securityContext, requested).getStatus())
        .isEqualTo(Response.Status.OK.getStatusCode());
    verify(securityManager, times(2)).reloadSecuritySystem();

    assertThat(resource.updateMCPConfigurationPayload(securityContext, null, null).getStatus())
        .isEqualTo(Response.Status.BAD_REQUEST.getStatusCode());
    assertThat(resource.updateMCPConfiguration(securityContext, null).getStatus())
        .isEqualTo(Response.Status.BAD_REQUEST.getStatusCode());

    when(store.updateConfiguration(any(), any(), any(), eq(ADMIN)))
        .thenThrow(new BadRequestException("Invalid MCP configuration: maxResponseChars"));
    assertThatThrownBy(
            () -> resource.updateMCPConfigurationPayload(securityContext, null, requestBody))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("maxResponseChars");

    when(store.updateConfiguration(any(), any(), any(), eq(ADMIN)))
        .thenThrow(new PreconditionFailedException("MCP configuration changed concurrently"));
    assertThatThrownBy(
            () -> resource.updateMCPConfigurationPayload(securityContext, null, requestBody))
        .isInstanceOf(PreconditionFailedException.class);

    when(store.updateConfiguration(any(), any(), any(), eq(ADMIN)))
        .thenThrow(
            new SettingsManagedByEnvironmentException(
                SettingsType.MCP_CONFIGURATION, "MCP_CONFIG_SOURCE", List.of("/")));
    assertThatThrownBy(
            () -> resource.updateMCPConfigurationPayload(securityContext, null, requestBody))
        .isInstanceOf(SettingsManagedByEnvironmentException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"mcpConfiguration", "MCPCONFIGURATION"})
  void genericSettingsWritesRouteThroughMcpConfigurationStoreAndResetRemainsUnsupported(
      String settingName) {
    final MCPConfiguration requested = configuration("https://om.example").withReadOnly(true);
    final Settings mcpSettings =
        new Settings().withConfigType(SettingsType.MCP_CONFIGURATION).withConfigValue(requested);
    when(store.replaceViaSettingsApi(eq(requested), eq(ADMIN))).thenReturn(requested);

    final Response putResponse =
        resource.createOrUpdateSetting(mock(UriInfo.class), securityContext, mcpSettings);
    assertThat(putResponse.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
    verify(store).replaceViaSettingsApi(requested, ADMIN);

    final JsonPatch patch = Json.createPatchBuilder().replace("/readOnly", false).build();
    when(store.patchViaSettingsApi(eq(patch), eq(ADMIN))).thenReturn(requested.withReadOnly(false));
    final Response patchResponse =
        resource.patch(mock(UriInfo.class), securityContext, settingName, patch);
    assertThat(patchResponse.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
    verify(store).patchViaSettingsApi(patch, ADMIN);

    final Settings notAnObject =
        new Settings().withConfigType(SettingsType.MCP_CONFIGURATION).withConfigValue("text");
    assertThatThrownBy(
            () -> resource.createOrUpdateSetting(mock(UriInfo.class), securityContext, notAnObject))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("JSON object");

    assertThatThrownBy(
            () -> resource.resetSettingToDefault(mock(UriInfo.class), securityContext, settingName))
        .isInstanceOf(SystemSettingsException.class);
  }

  private static SecurityContext securityContextFor(final String userName) {
    final Principal principal = mock(Principal.class);
    when(principal.getName()).thenReturn(userName);
    final SecurityContext context = mock(SecurityContext.class);
    when(context.getUserPrincipal()).thenReturn(principal);
    return context;
  }

  private static MCPConfiguration configuration(final String baseUrl) {
    return new MCPConfiguration().withBaseUrl(baseUrl).withAllowedOrigins(List.of(baseUrl));
  }
}
