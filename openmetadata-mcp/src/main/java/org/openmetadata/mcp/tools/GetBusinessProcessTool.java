package org.openmetadata.mcp.tools;

import static org.openmetadata.schema.type.MetadataOperation.VIEW_BASIC;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.mcp.tools.BusinessProcessOutline.DocumentInfo;
import org.openmetadata.mcp.tools.BusinessProcessOutline.Link;
import org.openmetadata.mcp.tools.BusinessProcessOutline.Options;
import org.openmetadata.mcp.util.McpParams;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.businessprocess.BpmnGraph;
import org.openmetadata.service.businessprocess.BusinessProcessDocuments;
import org.openmetadata.service.businessprocess.ElementLinks;
import org.openmetadata.service.jdbi3.BusinessProcessRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

/**
 * Reads the published document of a business process and the links to the catalog that its
 * publish made public. The draft is never read, so an agent sees what people have approved.
 */
public class GetBusinessProcessTool implements McpTool {
  private static final String FORMAT_OUTLINE = "outline";
  private static final String FORMAT_BPMN = "bpmn";

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer, CatalogSecurityContext securityContext, Map<String, Object> params) {
    String fqn = CommonUtils.requireNonBlank(params.get("fqn"), "fqn");
    String format = McpParams.getString(params, "format", FORMAT_OUTLINE);
    if (!Set.of(FORMAT_OUTLINE, FORMAT_BPMN).contains(format)) {
      throw new IllegalArgumentException(
          "Parameter 'format' must be '%s' or '%s'. Received: %s"
              .formatted(FORMAT_OUTLINE, FORMAT_BPMN, format));
    }
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.BUSINESS_PROCESS, VIEW_BASIC),
        new ResourceContext<>(Entity.BUSINESS_PROCESS, null, fqn));
    BusinessProcess process =
        (BusinessProcess)
            CommonUtils.readEntityForCaller(
                Entity.BUSINESS_PROCESS, fqn, "document", Include.NON_DELETED, securityContext);
    BusinessProcessDocumentSummary summary = process.getDocument();
    if (summary == null) {
      throw new IllegalArgumentException(
          "Business process '%s' has no published document yet. It is drawn and published in the"
                  .formatted(fqn)
              + " OpenMetadata UI.");
    }
    DocumentInfo document =
        new DocumentInfo(
            summary.getSha256(),
            summary.getSizeBytes(),
            summary.getRevision(),
            summary.getExporter(),
            summary.getHasDiagram());
    BusinessProcessRepository repository =
        (BusinessProcessRepository) Entity.getEntityRepository(Entity.BUSINESS_PROCESS);
    long cap = McpResponseTrim.maxResponseChars();
    if (FORMAT_BPMN.equals(format)) {
      byte[] bytes = repository.document(process.getId(), null).orElseThrow().bytes();
      return BusinessProcessOutline.bpmn(
          fqn, document, BusinessProcessDocuments.text(bytes, summary.getEncoding()), cap);
    }
    BpmnGraph graph = repository.graph(process).orElseThrow();
    List<BusinessProcessElementLink> linked = repository.links(process.getId());
    Set<UUID> hidden =
        new ViewPermissionFilter(authorizer)
            .hiddenIds(
                securityContext,
                linked.stream().map(BusinessProcessElementLink::getEntity).toList());
    var shown = ElementLinks.shown(linked, hidden);
    Options options =
        new Options(
            McpParams.getString(params, "processId", null),
            McpParams.getString(params, "focus", null),
            McpParams.getInt(params, "hops", BusinessProcessOutline.DEFAULT_HOPS),
            McpParams.getBoolean(params, "includeDocumentation", true));
    return BusinessProcessOutline.answer(
        fqn,
        document,
        BusinessProcessOutline.of(graph, links(shown.getLinks()), options),
        shown.getHiddenLinks(),
        cap,
        options);
  }

  private static List<Link> links(List<BusinessProcessElementLink> visible) {
    return visible.stream().map(GetBusinessProcessTool::link).toList();
  }

  private static Link link(BusinessProcessElementLink link) {
    EntityReference entity = link.getEntity();
    return new Link(
        link.getElementId(),
        entity.getType(),
        entity.getFullyQualifiedName() != null ? entity.getFullyQualifiedName() : entity.getName(),
        Boolean.TRUE.equals(link.getDeleted()));
  }

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      Limits limits,
      CatalogSecurityContext securityContext,
      Map<String, Object> params) {
    throw new UnsupportedOperationException(
        "GetBusinessProcessTool does not support limits enforcement.");
  }
}
