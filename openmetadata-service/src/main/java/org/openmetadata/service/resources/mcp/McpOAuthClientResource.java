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
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.mcp.OAuthClient;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OAuthDAOs;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;

@Path("/v1/mcp/clients")
@Tag(name = "MCP OAuth Clients", description = "Administer registered MCP OAuth clients.")
@Produces(MediaType.APPLICATION_JSON)
@Collection(name = "mcpOAuthClients")
@Slf4j
public class McpOAuthClientResource {
  private final Authorizer authorizer;
  private final OAuthDAOs.OAuthClientDAO clients;

  public McpOAuthClientResource(final Authorizer authorizer) {
    this(authorizer, Entity.getCollectionDAO().oauthClientDAO());
  }

  McpOAuthClientResource(final Authorizer authorizer, final OAuthDAOs.OAuthClientDAO clients) {
    this.authorizer = authorizer;
    this.clients = clients;
  }

  @GET
  @Operation(
      operationId = "listMcpOAuthClients",
      summary = "List MCP clients without credentials (admin only)")
  public OAuthClientList list(
      @Context final SecurityContext context,
      @QueryParam("after") @DefaultValue("") final String after,
      @QueryParam("limit") @DefaultValue("100") final int limit) {
    authorizer.authorizeAdmin(context);
    if (limit < 1 || limit > 1000 || after == null || after.length() > 255) {
      throw new BadRequestException("limit must be 1–1000 and after must be a client ID");
    }
    // One extra row says whether another page follows, so the last page offers no Next.
    final List<OAuthClient> rows = clients.listClients(after, limit + 1);
    final boolean hasMore = rows.size() > limit;
    final List<OAuthClient> page = hasMore ? rows.subList(0, limit) : rows;
    return new OAuthClientList(
        page, hasMore ? page.getLast().getClientId() : null, clients.countClients());
  }

  /**
   * A page of clients and the count of all of them. {@code paging.after} is the plain client ID
   * to pass back as {@code after}, set only when another page follows.
   */
  public static class OAuthClientList extends ResultList<OAuthClient> {
    public OAuthClientList() {}

    OAuthClientList(final List<OAuthClient> data, final String after, final int total) {
      super(data);
      setPaging(new Paging().withAfter(after).withTotal(total));
    }
  }

  @DELETE
  @Path("/{clientId}/tokens")
  @Operation(
      operationId = "revokeMcpOAuthClientTokens",
      summary =
          "Revoke a client's tokens and pending grants without removing its registration (admin only)")
  public Response revokeTokens(
      @Context final SecurityContext context, @PathParam("clientId") final String clientId) {
    authorizer.authorizeAdmin(context);
    if (!clients.revokeGrants(clientId)) {
      throw new NotFoundException("MCP OAuth client not found");
    }
    LOG.info(
        "Administrator {} revoked grants for MCP OAuth client {}",
        context.getUserPrincipal().getName(),
        clientId);
    return Response.noContent().build();
  }

  @DELETE
  @Path("/{clientId}")
  @Operation(
      operationId = "deleteMcpOAuthClient",
      summary = "Remove an MCP client and revoke all its grants (admin only)")
  public Response delete(
      @Context final SecurityContext context, @PathParam("clientId") final String clientId) {
    authorizer.authorizeAdmin(context);
    if (clients.deleteWithGrants(clientId) == 0) {
      throw new NotFoundException("MCP OAuth client not found");
    }
    LOG.info(
        "Administrator {} removed MCP OAuth client {} and its grants",
        context.getUserPrincipal().getName(),
        clientId);
    return Response.noContent().build();
  }
}
