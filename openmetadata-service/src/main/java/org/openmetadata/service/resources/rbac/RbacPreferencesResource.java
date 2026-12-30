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
package org.openmetadata.service.resources.rbac;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import org.openmetadata.schema.api.configuration.RbacPreferencesUpdate;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;

/**
 * Where roles and policies are enforced when metadata is returned: search, the knowledge graph and
 * list endpoints (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
 */
@Path("/v1/rbac/preferences")
@Tag(
    name = "RBAC Preferences",
    description = "Where roles and policies are enforced when metadata is returned.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "rbacPreferences")
public class RbacPreferencesResource {
  private static final String KEY = SettingsType.RBAC_PREFERENCES.value();
  private final Authorizer authorizer;

  public RbacPreferencesResource(Authorizer authorizer) {
    this.authorizer = authorizer;
  }

  @GET
  @Operation(
      operationId = "getRbacPreferences",
      summary = "Get RBAC preferences",
      description = "Which surfaces enforce the caller's roles and policies. Admin only.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "RBAC preferences",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = RbacPreferences.class)))
      })
  public RbacPreferences get(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    return PolicyEnforcement.current();
  }

  @PUT
  @Operation(
      operationId = "updateRbacPreferences",
      summary = "Replace RBAC preferences",
      description =
          "Replace every toggle. A surface left out is not enforced. A toggle is stored even when"
              + " its surface cannot enforce it yet; the answer then carries a warning. Admin only.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Stored RBAC preferences, with warnings when a toggle cannot take effect",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = RbacPreferencesUpdate.class))),
        @ApiResponse(responseCode = "400", description = "Invalid preferences")
      })
  public RbacPreferencesUpdate update(
      @Context SecurityContext securityContext, @Valid @NotNull RbacPreferences preferences) {
    authorizer.authorizeAdmin(securityContext);
    return answer(preferences, store(preferences));
  }

  @PATCH
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(
      operationId = "patchRbacPreferences",
      summary = "Patch RBAC preferences",
      description =
          "Change toggles with JsonPatch, for example "
              + "[{\"op\":\"replace\",\"path\":\"/policyEnforcement/search/enabled\",\"value\":true}]. "
              + "A toggle is stored even when its surface cannot enforce it yet; the answer then"
              + " carries a warning. Admin only.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"),
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Stored RBAC preferences, with warnings when a toggle cannot take effect",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = RbacPreferencesUpdate.class))),
        @ApiResponse(responseCode = "400", description = "Invalid patch"),
        @ApiResponse(
            responseCode = "412",
            description = "The preferences changed while the patch was applied; read and retry")
      })
  public RbacPreferencesUpdate patch(
      @Context SecurityContext securityContext,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples =
                          @ExampleObject(
                              "[{\"op\":\"replace\",\"path\":\"/policyEnforcement/listApis/enabled\",\"value\":true}]")))
          @NotNull
          JsonPatch patch) {
    authorizer.authorizeAdmin(securityContext);
    String expectedJson = storedJson();
    RbacPreferences patched =
        JsonUtils.applyPatch(
            PolicyEnforcement.complete(JsonUtils.readValue(expectedJson, RbacPreferences.class)),
            patch,
            RbacPreferences.class);
    return answer(
        patched,
        Entity.getSystemRepository().replaceSettingIfCurrent(setting(patched), expectedJson));
  }

  private static RbacPreferencesUpdate answer(
      final RbacPreferences stored, final List<String> warnings) {
    return new RbacPreferencesUpdate()
        .withPolicyEnforcement(stored.getPolicyEnforcement())
        .withWarnings(nullOrEmpty(warnings) ? null : warnings);
  }

  private static String storedJson() {
    String stored = Entity.getCollectionDAO().systemDAO().getConfigJsonWithKey(KEY);
    if (stored == null) {
      store(PolicyEnforcement.defaults());
      stored = Entity.getCollectionDAO().systemDAO().getConfigJsonWithKey(KEY);
    }
    return stored;
  }

  private static Settings setting(RbacPreferences preferences) {
    return new Settings()
        .withConfigType(SettingsType.RBAC_PREFERENCES)
        .withConfigValue(preferences);
  }

  private static List<String> store(RbacPreferences preferences) {
    return Entity.getSystemRepository().updateSetting(setting(preferences));
  }
}
