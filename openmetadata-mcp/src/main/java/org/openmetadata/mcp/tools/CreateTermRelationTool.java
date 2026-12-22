package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.resources.lineage.LineageEdgeAccess;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.RestUtil;

final class CreateTermRelationTool {
  private static final String SOURCE_TERM_FQN = "sourceTermFqn";
  private static final String TARGET_TERM_FQN = "targetTermFqn";
  private static final String RELATION_TYPE = "relationType";
  private static final Set<String> SUPPORTED_PARAMETERS =
      Set.of(SOURCE_TERM_FQN, TARGET_TERM_FQN, RELATION_TYPE);

  Map<String, Object> execute(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params) {
    CommonUtils.rejectUnsupportedParameters(params, SUPPORTED_PARAMETERS);
    final McpToolParameters parameters = McpToolParameters.from(params);
    final String sourceFqn = parameters.requiredString(SOURCE_TERM_FQN);
    final String targetFqn = parameters.requiredString(TARGET_TERM_FQN);
    final String relationType = parameters.requiredString(RELATION_TYPE);
    final EntityReference source = term(sourceFqn);
    final EntityReference target = term(targetFqn);
    if (source.getId().equals(target.getId())) {
      throw new IllegalArgumentException("A term cannot be related to itself");
    }
    authorize(authorizer, securityContext, source, target);
    return addRelation(securityContext.getUserPrincipal().getName(), source, target, relationType);
  }

  private static EntityReference term(final String fqn) {
    return Entity.getEntityReferenceByName(Entity.GLOSSARY_TERM, fqn, Include.NON_DELETED);
  }

  // REST checks only the edit on the source. An agent links terms it looked up, so it must also be
  // able to see both.
  private static void authorize(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final EntityReference source,
      final EntityReference target) {
    LineageEdgeAccess.authorizeReference(
        authorizer, securityContext, source, MetadataOperation.VIEW_ALL);
    LineageEdgeAccess.authorizeReference(
        authorizer, securityContext, target, MetadataOperation.VIEW_ALL);
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.GLOSSARY_TERM, MetadataOperation.EDIT_ALL),
        new ResourceContext<>(
            Entity.GLOSSARY_TERM, source.getId(), null, ResourceContextInterface.Operation.PUT));
  }

  private static Map<String, Object> addRelation(
      final String userName,
      final EntityReference source,
      final EntityReference target,
      final String relationType) {
    final TermRelation relation =
        new TermRelation()
            .withTerm(target)
            .withRelationType(relationType)
            .withProvenance(RelationProvenance.AI_SUGGESTED);
    final GlossaryTermRepository repository =
        (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM);
    final RestUtil.PutResponse<GlossaryTerm> response =
        repository.addTermRelation(null, userName, source.getId(), relation);
    refuseStoredOpposite(response, relation);
    McpChangeEventUtil.publishChangeEvent(response.getEntity(), response.getChangeType(), userName);
    return confirmation(response);
  }

  // The repository treats a type and its inverse as one relation, so asking for narrower where
  // broader is stored writes nothing. Answering "unchanged" would say narrower is already there.
  static void refuseStoredOpposite(
      final RestUtil.PutResponse<GlossaryTerm> response, final TermRelation requested) {
    if (EventType.ENTITY_NO_CHANGE.equals(response.getChangeType())
        && response.getPendingChangeRequestId() == null) {
      final List<String> stored =
          listOrEmpty(response.getEntity().getRelatedTerms()).stream()
              .filter(relation -> requested.getTerm().getId().equals(relation.getTerm().getId()))
              .map(TermRelation::getRelationType)
              .toList();
      if (!stored.contains(requested.getRelationType())) {
        throw new IllegalArgumentException(
            "Not added: the terms are already related the opposite way, as %s. Remove that relationship first."
                .formatted(stored));
      }
    }
  }

  // The term's other relations are left out: the caller may not be allowed to view their terms.
  static Map<String, Object> confirmation(final RestUtil.PutResponse<GlossaryTerm> response) {
    final GlossaryTerm term = response.getEntity();
    final Map<String, Object> result = new LinkedHashMap<>();
    result.put("id", term.getId());
    result.put("fullyQualifiedName", term.getFullyQualifiedName());
    result.put("version", term.getVersion());
    result.put(
        "_operation",
        EventType.ENTITY_NO_CHANGE.equals(response.getChangeType()) ? "unchanged" : "updated");
    return McpResponseUtils.markHeld(result, response.getPendingChangeRequestId());
  }
}
