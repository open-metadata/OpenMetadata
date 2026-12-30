/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.resources.ai;

import static org.openmetadata.service.util.EntityUtil.getEntityReference;

import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.service.Entity;
import org.openmetadata.service.mapper.EntityMapper;

public class McpServerMapper implements EntityMapper<McpServer, CreateMcpServer> {
  @Override
  public McpServer createToEntity(CreateMcpServer create, String user) {
    RegistryWriteContract.SERVER.validateCreate(create);
    return copy(new McpServer(), create, user)
        .withService(getEntityReference(Entity.MCP_SERVICE, create.getService()))
        .withServerType(create.getServerType())
        .withTransportType(create.getTransportType())
        .withProtocolVersion(create.getProtocolVersion())
        .withDevelopmentStage(create.getDevelopmentStage())
        .withServerInfo(create.getServerInfo())
        .withConnectionConfig(create.getConnectionConfig())
        .withCapabilities(create.getCapabilities())
        .withTools(create.getTools())
        .withResources(create.getResources())
        .withPrompts(create.getPrompts())
        .withGovernanceMetadata(create.getGovernanceMetadata())
        .withDataAccessSummary(create.getDataAccessSummary())
        .withUsageMetrics(create.getUsageMetrics())
        .withSecurityMetrics(create.getSecurityMetrics())
        .withSourceCode(create.getSourceCode())
        .withDeploymentUrl(create.getDeploymentUrl())
        .withDocumentation(create.getDocumentation());
  }
}
