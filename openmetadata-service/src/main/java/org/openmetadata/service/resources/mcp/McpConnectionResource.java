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

package org.openmetadata.service.resources.mcp;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.mcp.McpConnectionList;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.IdentityEndpoint;

@Path("/v1/mcp/connections")
@Tag(name = "MCP Connections", description = "See who uses MCP, through which client, and end it.")
@Produces(MediaType.APPLICATION_JSON)
@Collection(name = "mcpConnections")
@Slf4j
public class McpConnectionResource {
  private final Authorizer authorizer;
  private final McpConnectionService connections;

  public McpConnectionResource(final Authorizer authorizer) {
    this(authorizer, new McpConnectionService());
  }

  McpConnectionResource(final Authorizer authorizer, final McpConnectionService connections) {
    this.authorizer = authorizer;
    this.connections = connections;
  }

  @GET
  @Operation(
      operationId = "listMcpConnections",
      summary = "List who uses MCP and through which client (admin only)")
  public McpConnectionList list(
      @Context final SecurityContext context,
      @Parameter(description = "Window start (epoch millis). Defaults to 30 days ago.")
          @QueryParam("startTs")
          final Long startTs,
      @Parameter(description = "Window end, exclusive (epoch millis). Defaults to now.")
          @QueryParam("endTs")
          final Long endTs,
      @QueryParam("limit") @DefaultValue("25") @Min(1) @Max(1000) final int limit,
      @QueryParam("offset") @DefaultValue("0") @Min(0) final int offset) {
    authorizer.authorizeAdmin(context);
    return connections.list(startTs, endTs, limit, offset);
  }

  @DELETE
  @Path("/{userName}")
  @IdentityEndpoint
  @Operation(
      operationId = "revokeMcpUserGrants",
      summary = "End all MCP OAuth grants of a user; the user can sign in again (admin only)")
  public Response revokeUser(
      @Context final SecurityContext context, @PathParam("userName") final String userName) {
    authorizer.authorizeAdmin(context);
    connections.revokeUser(userName);
    LOG.info(
        "Administrator {} revoked the MCP OAuth grants of user {}",
        context.getUserPrincipal().getName(),
        userName);
    return Response.noContent().build();
  }

  @DELETE
  @Path("/{userName}/clients/{clientId}")
  @IdentityEndpoint
  @Operation(
      operationId = "revokeMcpUserClientGrant",
      summary = "End a user's MCP OAuth grant on one client (admin only)")
  public Response revokeUserOnClient(
      @Context final SecurityContext context,
      @PathParam("userName") final String userName,
      @PathParam("clientId") final String clientId) {
    authorizer.authorizeAdmin(context);
    connections.revokeUserOnClient(userName, clientId);
    LOG.info(
        "Administrator {} revoked the MCP OAuth grant of user {} on client {}",
        context.getUserPrincipal().getName(),
        userName,
        clientId);
    return Response.noContent().build();
  }
}
