package org.openmetadata.service.resources.businessprocesses;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.BusinessProcessLinkChange;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.businessprocess.ElementLinks.Key;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** The access rules of a business process that are more than one operation on the process. */
final class BusinessProcessAccess {
  static final String PUBLISH_RULE =
      "Only an admin, an owner of the business process, a member of a team that owns it, "
          + "or an owner of one of its domains can publish it";

  private BusinessProcessAccess() {}

  /**
   * Publishing replaces what every viewer, agent and asset page sees, so the right to edit is not
   * enough for it: the people accountable for the process, or for a domain it belongs to, publish.
   */
  static void requirePublisher(SecurityContext securityContext, ResourceContextInterface process) {
    SubjectContext subject = DefaultAuthorizer.getSubjectContext(securityContext);
    boolean isPublisher =
        subject.isAdmin()
            || subject.isOwner(process.getOwners())
            || ownsADomain(subject, process.getDomains());
    if (!isPublisher) {
      throw new AuthorizationException(PUBLISH_RULE);
    }
  }

  private static boolean ownsADomain(SubjectContext subject, List<EntityReference> domains) {
    List<Domain> loaded =
        Entity.getEntities(listOrEmpty(domains), Entity.FIELD_OWNERS, Include.NON_DELETED);
    return loaded.stream().anyMatch(domain -> subject.isOwner(domain.getOwners()));
  }

  /**
   * A link shows the business process on the linked entity's own page, as a lineage edge shows its
   * other end, so adding or removing one needs EditLineage on that entity.
   */
  static void requireEditLineage(
      Authorizer authorizer, SecurityContext securityContext, BusinessProcessLinkChange change) {
    Stream.concat(listOrEmpty(change.getAdd()).stream(), listOrEmpty(change.getRemove()).stream())
        .map(link -> Key.of(link).target())
        .distinct()
        .forEach(
            target ->
                authorizer.authorize(
                    securityContext,
                    new OperationContext(target.type(), MetadataOperation.EDIT_LINEAGE),
                    new ResourceContext<>(target.type(), target.id(), null)));
  }
}
