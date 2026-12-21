package org.openmetadata.service.search.indexes;

import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.secrets.masker.McpServerMasker;

public class McpServerIndex implements TaggableIndex, LineageIndex {
  final McpServer mcpServer;

  public McpServerIndex(McpServer mcpServer) {
    this.mcpServer = McpServerMasker.mask(JsonUtils.deepCopy(mcpServer, McpServer.class));
  }

  @Override
  public Object getEntity() {
    return mcpServer;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.MCP_SERVER;
  }

  @Override
  public Set<String> getRetiredFields() {
    return Set.of("usedByApplications");
  }

  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    AIGovernanceIndexProjection.project(
        doc, mcpServer.getGovernanceMetadata(), mcpServer.getServerType());

    return doc;
  }
}
