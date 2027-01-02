package org.openmetadata.service.security.policyevaluator;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.security.SecurityUtil.sameIdentifier;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.Function;
import org.openmetadata.schema.entity.services.ServiceAttributes;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.resources.tags.TagLabelUtil;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Note that the methods in the class become available for SpEL expressions for authoring expressions such as
 * "noOwner()" or "!noOwner()"
 */
@Slf4j
public class RuleEvaluator {
  private final PolicyContext policyContext;
  private final SubjectContext subjectContext;
  private final ResourceContextInterface resourceContext;

  private final boolean expressionValidation;
  private final boolean isUpdate;

  private final Set<String> proposedRoles;

  public RuleEvaluator(boolean isUpdate) {
    this(isUpdate, Set.of());
  }

  RuleEvaluator(boolean isUpdate, Set<String> proposedRoles) {
    this.proposedRoles = Set.copyOf(proposedRoles);
    this.policyContext = null;
    this.subjectContext = null;
    this.resourceContext = null;
    this.expressionValidation = true;
    this.isUpdate = isUpdate;
  }

  public RuleEvaluator(
      PolicyContext policyContext,
      SubjectContext subjectContext,
      ResourceContextInterface resourceContext) {
    this.policyContext = policyContext;
    this.subjectContext = subjectContext;
    this.resourceContext = resourceContext;
    this.proposedRoles = Set.of();
    this.expressionValidation = false;
    this.isUpdate = false;
  }

  @Function(
      name = "noOwner",
      input = "none",
      description = "Returns true if the entity being accessed has no owner",
      examples = {"noOwner()", "!noOwner", "noOwner() || isOwner()"})
  @SuppressWarnings("unused")
  public boolean noOwner() {
    if (expressionValidation) {
      return false;
    }
    return resourceContext != null && nullOrEmpty(resourceContext.getOwners());
  }

  @Function(
      name = "isOwner",
      input = "none",
      description = "Returns true if the logged in user is the owner of the entity being accessed",
      examples = {"isOwner()", "!isOwner", "noOwner() || isOwner()"})
  public boolean isOwner() {
    if (expressionValidation) {
      return false;
    }
    if (subjectContext == null || resourceContext == null) {
      return false;
    }
    return subjectContext.isOwner(resourceContext.getOwners());
  }

  @Function(
      name = "matchAnyServiceEntityType",
      input = "Service entity types",
      description = "Checks the resource's service entity type, independent of connector type.",
      examples = {"matchAnyServiceEntityType('databaseService', 'dashboardService')"})
  public boolean matchAnyServiceEntityType(String... types) {
    boolean matched = false;
    if (expressionValidation) {
      if (types.length == 0 || !Entity.getServiceEntityTypes().containsAll(Arrays.asList(types))) {
        throw new IllegalArgumentException("Expected registered service entity types");
      }
    } else if (resourceContext != null) {
      final EntityReference service = resourceContext.getServiceReference();
      matched =
          service != null
              && service.getType() != null
              && Arrays.asList(types).contains(service.getType());
    }
    return matched;
  }

  @Function(
      name = "isServiceOwner",
      input = "none",
      description = "Returns true if the caller owns the service that contains this resource.",
      examples = {"isServiceOwner()", "!isServiceOwner()"})
  public boolean isServiceOwner() {
    boolean ownsService = false;
    if (!expressionValidation && subjectContext != null && resourceContext != null) {
      final EntityReference reference = resourceContext.getServiceReference();
      if (reference != null
          && reference.getType() != null
          && Entity.getServiceEntityTypes().contains(reference.getType())) {
        // Explicit pipeline owners can differ from the owners of the service supplying credentials.
        final EntityInterface<?> service =
            Entity.getEntityOrNull(reference, Entity.FIELD_OWNERS, NON_DELETED);
        ownsService = service != null && subjectContext.isOwner(service.getOwners());
      }
    }
    return ownsService;
  }

  @Function(
      name = "isReviewer",
      input = "none",
      description = "Returns true if the logged in user is a reviewer of the entity being accessed",
      examples = {"isReviewer()", "!isReviewer"})
  public boolean isReviewer() {
    if (expressionValidation) {
      return false;
    }
    // On CREATE the entity is caller-supplied and not yet persisted, so its fields (e.g. reviewers)
    // cannot be trusted to grant authorization. Only evaluate against already persisted entities.
    if (subjectContext == null
        || resourceContext == null
        || resourceContext instanceof CreateResourceContext
        || resourceContext.getEntity() == null) {
      return false;
    }
    return subjectContext.isReviewer(resourceContext.getEntity().getReviewers());
  }

  @Function(
      name = "isTaskFiler",
      input = "none",
      description =
          "Returns true if the logged in user filed (created) the task being accessed. "
              + "Only applies when the resource is a task.",
      examples = {"isTaskFiler()", "!isTaskFiler()"})
  public boolean isTaskFiler() {
    Task task = currentTask();
    boolean filer = false;
    if (task != null && task.getCreatedBy() != null) {
      filer = subjectContext.isOwner(List.of(task.getCreatedBy()));
    }
    return filer;
  }

  @Function(
      name = "isTaskAssignee",
      input = "none",
      description =
          "Returns true if the logged in user (or one of their teams) is an assignee of the "
              + "task being accessed. Only applies when the resource is a task.",
      examples = {"isTaskAssignee()", "!isTaskAssignee()"})
  public boolean isTaskAssignee() {
    Task task = currentTask();
    return task != null && subjectContext.isOwner(task.getAssignees());
  }

  @Function(
      name = "isTaskReviewer",
      input = "none",
      description =
          "Returns true if the logged in user (or one of their teams) is a reviewer of the "
              + "task being accessed. Only applies when the resource is a task.",
      examples = {"isTaskReviewer()", "!isTaskReviewer()"})
  public boolean isTaskReviewer() {
    Task task = currentTask();
    return task != null && subjectContext.isOwner(task.getReviewers());
  }

  private Task currentTask() {
    Task task = null;
    if (!expressionValidation && subjectContext != null && resourceContext != null) {
      EntityInterface<?> entity = resourceContext.getEntity();
      if (entity instanceof Task t) {
        task = t;
      }
    }
    return task;
  }

  @Function(
      name = "hasDomain",
      input = "none",
      description =
          "Returns true if the logged in user has domain access to the entity being accessed. "
              + "For entities with domains (explicit or inherited), the user must have at least one matching domain. "
              + "For entities without domains, users without domains can access them. "
              + "Creating an entity needs a domain of its container and every domain the request names.",
      examples = {"hasDomain()", "!hasDomain()"})
  public boolean hasDomain() {
    boolean allowed = false;
    if (!expressionValidation
        && subjectContext != null
        && resourceContext != null
        && subjectContext.user() != null) {
      if (resourceContext instanceof CreateResourceContext<?> create) {
        allowed = hasDomainForCreate(create);
      } else {
        // Lists are filtered after loading. A hypothetical asset already supplies its own domains.
        final boolean list =
            !(resourceContext instanceof PreviewResource)
                && (resourceContext.getEntity() == null
                    || resourceContext.getEntity().getId() == null);
        allowed = list || subjectContext.hasDomains(resourceContext.getDomains());
      }
    }
    return allowed;
  }

  /**
   * Creating needs a domain of the container the entity goes into and every domain the request
   * names, so a domain the caller supplies cannot stand in for the container's
   * (ADR:2026-11-03-a-create-is-authorized-against-its-stored-container).
   */
  private boolean hasDomainForCreate(CreateResourceContext<?> createResourceContext) {
    if (!subjectContext.hasDomains(createResourceContext.getContainerDomains())) {
      return false;
    }
    for (EntityReference requested : createResourceContext.getRequestedDomains()) {
      if (!subjectContext.hasDomains(List.of(requested))) {
        return false;
      }
    }
    return true;
  }

  @Function(
      name = "noDomain",
      input = "none",
      description =
          "Returns true if the entity being accessed has no domains assigned (empty or null domain list)",
      examples = {"noDomain()", "!noDomain()"})
  public boolean noDomain() {
    if (expressionValidation) {
      return false;
    }
    if (resourceContext == null) {
      return false;
    }
    // Returns true only if entity has no domains
    return nullOrEmpty(resourceContext.getDomains());
  }

  @Function(
      name = "matchAnyDomain",
      input = "List of comma separated Domain fully qualified names",
      description =
          "Returns true if the entity being accessed belongs to at least one of the domains given "
              + "as input. Matches the exact domain FQN; sub-domains are not included.",
      examples = {"matchAnyDomain('Finance')", "matchAnyDomain('Finance', 'Finance.Payments')"})
  @SuppressWarnings("unused")
  public boolean matchAnyDomain(String... domainFQNs) {
    if (expressionValidation) {
      for (String domainFQN : domainFQNs) {
        validateEntityReference(Entity.DOMAIN, domainFQN);
      }
      return false;
    }
    if (resourceContext == null) {
      return false;
    }
    List<EntityReference> domains = resourceContext.getDomains();
    if (nullOrEmpty(domains)) {
      LOG.debug("No Domains found for resource");
      return false;
    }
    LOG.debug(
        "matchAnyDomain {} resourceDomains {}",
        Arrays.toString(domainFQNs),
        Arrays.toString(domains.toArray()));
    for (String domainFQN : domainFQNs) {
      boolean found = domains.stream().anyMatch(d -> domainFQN.equals(d.getFullyQualifiedName()));
      if (found) {
        return true;
      }
    }
    return false;
  }

  @Function(
      name = "matchAllTags",
      input = "List of comma separated tag or glossary fully qualified names",
      description = "Returns true if the entity being accessed has all the tags given as input",
      examples = {
        "matchAllTags('PersonalData.Personal', 'Tier.Tier1', 'Business Glossary.Clothing')"
      })
  @SuppressWarnings("ununsed")
  public boolean matchAllTags(String... tagFQNs) {
    if (expressionValidation) {
      for (String tagFqn : tagFQNs) {
        validateEntityReference(Entity.TAG, tagFqn);
      }
      return false;
    }
    if (resourceContext == null) {
      return false;
    }
    List<TagLabel> tags = resourceContext.getTags();
    if (nullOrEmpty(tags)) {
      LOG.debug("No Tags found for resource");
      return false;
    }
    LOG.debug(
        "matchAllTags {} resourceTags {}",
        Arrays.toString(tagFQNs),
        Arrays.toString(tags.toArray()));
    for (String tagFQN : tagFQNs) {
      TagLabel found =
          tags.stream().filter(t -> t.getTagFQN().equals(tagFQN)).findAny().orElse(null);
      if (found == null) {
        return false;
      }
    }
    return true;
  }

  @Function(
      name = "matchAnyTag",
      input = "List of comma separated tag or glossary fully qualified names",
      description =
          "Returns true if the entity being accessed has at least one of the tags given as input",
      examples = {
        "matchAnyTag('PersonalData.Personal', 'Tier.Tier1', 'Business Glossary.Clothing')"
      })
  @SuppressWarnings("unused")
  public boolean matchAnyTag(String... tagFQNs) {
    if (expressionValidation) {
      for (String tagFqn : tagFQNs) {
        validateEntityReference(Entity.TAG, tagFqn);
      }
      return false;
    }
    if (resourceContext == null) {
      return false;
    }
    List<TagLabel> tags = resourceContext.getTags();
    if (!nullOrEmpty(tags)) {
      LOG.debug(
          "matchAnyTag {} resourceTags {}",
          Arrays.toString(tagFQNs),
          Arrays.toString(tags.toArray()));
      for (String tagFQN : tagFQNs) {
        TagLabel found =
            tags.stream().filter(t -> t.getTagFQN().equals(tagFQN)).findAny().orElse(null);
        if (found != null) {
          return true;
        }
      }
    }
    return false;
  }

  @Function(
      name = "matchAnyServiceTag",
      input = "List of comma separated tag or glossary fully qualified names",
      description =
          "Returns true if the service that ingested the entity being accessed carries at least "
              + "one of the tags given as input. Pair it with a Deny rule to hide every asset "
              + "ingested by a tagged service. Returns false for entities that are not backed by "
              + "a service (glossary terms, users, teams, domains, tags), so an Allow rule using "
              + "this condition grants nothing for them. When the resource is the service itself, "
              + "its own tags are matched, so the service is hidden along with its assets.",
      examples = {
        "matchAnyServiceTag('Environment.Development')",
        "matchAnyServiceTag('Environment.Development', 'Environment.Staging')"
      })
  @SuppressWarnings("unused")
  public boolean matchAnyServiceTag(String... tagFQNs) {
    if (expressionValidation) {
      for (String tagFqn : tagFQNs) {
        validateEntityReference(Entity.TAG, tagFqn);
      }
      return false;
    }
    if (resourceContext == null || tagFQNs.length == 0) {
      return false;
    }
    List<TagLabel> serviceTags = resourceContext.getServiceTags();
    if (nullOrEmpty(serviceTags)) {
      return false;
    }
    // A HashSet rather than Set.of: a condition may repeat an argument, and Set.of rejects
    // duplicates by throwing, which would surface as a failed authorization rather than a match.
    Set<String> wanted = new HashSet<>(Arrays.asList(tagFQNs));
    return serviceTags.stream().anyMatch(tag -> wanted.contains(tag.getTagFQN()));
  }

  @Function(
      name = "matchAnyServiceType",
      input = "List of comma separated service types",
      description =
          "Returns true if the service that ingested the entity being accessed is of any of the "
              + "given service types. Matching is case-insensitive. Returns false for entities "
              + "that are not backed by a service.",
      examples = {
        "matchAnyServiceType('Snowflake')",
        "matchAnyServiceType('Snowflake', 'BigQuery')"
      })
  @SuppressWarnings("unused")
  public boolean matchAnyServiceType(String... serviceTypes) {
    if (expressionValidation) {
      for (String serviceType : serviceTypes) {
        validateServiceType(serviceType);
      }
      return false;
    }
    if (resourceContext == null || serviceTypes.length == 0) {
      return false;
    }
    String serviceType = resourceContext.getServiceType();
    if (nullOrEmpty(serviceType)) {
      return false;
    }
    // Case-insensitive to agree with the search translation: the serviceType search field carries
    // a lowercase normalizer, which ElasticSearch applies to the query term as well as to the
    // indexed one, so an exact comparison here would hide assets in search that stayed visible
    // over the API.
    return Arrays.stream(serviceTypes).anyMatch(serviceType::equalsIgnoreCase);
  }

  @Function(
      name = "matchAnyServiceEnvironment",
      input = "List of comma separated service environments",
      description =
          "Returns true if the service that ingested the entity being accessed declares any of the "
              + "given environments. The environment is set once on the service "
              + "(Development, Staging, QA, UAT, Production, Sandbox, Other) rather than tagged "
              + "onto each asset. Matching is case-insensitive. Returns false for entities that "
              + "are not backed by a service, and for services whose environment is unset.",
      examples = {
        "matchAnyServiceEnvironment('Development')",
        "matchAnyServiceEnvironment('Development', 'Sandbox')"
      })
  @SuppressWarnings("unused")
  public boolean matchAnyServiceEnvironment(String... environments) {
    if (expressionValidation) {
      for (String environment : environments) {
        validateServiceEnvironment(environment);
      }
      return false;
    }
    if (resourceContext == null || environments.length == 0) {
      return false;
    }
    String environment = resourceContext.getServiceEnvironment();
    if (nullOrEmpty(environment)) {
      return false;
    }
    return Arrays.stream(environments).anyMatch(environment::equalsIgnoreCase);
  }

  @Function(
      name = "matchAnyServiceName",
      input = "List of comma separated service names",
      description =
          "Returns true if the entity being accessed was ingested by any of the named services. "
              + "Takes the service name, not its fully qualified name. Returns false for entities "
              + "that are not backed by a service. When the resource is the service itself, its "
              + "own name is matched, so the service is hidden along with its assets.",
      examples = {
        "matchAnyServiceName('snowflake-sandbox')",
        "matchAnyServiceName('snowflake-sandbox', 'redshift-dev')"
      })
  @SuppressWarnings("unused")
  public boolean matchAnyServiceName(String... serviceNames) {
    if (expressionValidation) {
      for (String serviceName : serviceNames) {
        validateServiceByName(serviceName);
      }
      return false;
    }
    if (resourceContext == null || serviceNames.length == 0) {
      return false;
    }
    EntityReference service = resourceContext.getServiceReference();
    if (service == null || service.getName() == null) {
      return false;
    }
    return Arrays.asList(serviceNames).contains(service.getName());
  }

  @Function(
      name = "matchAnyCertification",
      input = "List of comma separated Certification fully qualified names",
      description =
          "Returns true if the entity being accessed has any of the Certification given as input",
      examples = {"matchAnyCertification('Certification.Silver', 'Certification.Gold')"})
  @SuppressWarnings("unused")
  public boolean matchAnyCertification(String... tagFQNs) {
    if (expressionValidation) {
      for (String tagFqn : tagFQNs) {
        validateEntityReference(Entity.TAG, tagFqn);
      }
      return false;
    }
    if (resourceContext == null) {
      return false;
    }

    EntityInterface<?> entity = resourceContext.getEntity();
    if (entity == null) {
      return false;
    }

    Optional<AssetCertification> oCertification = Optional.ofNullable(entity.getCertification());

    if (oCertification.isEmpty()) {
      LOG.debug(
          "matchAnyCertification {} resourceCertification is null.", Arrays.toString(tagFQNs));
      return false;
    } else {
      AssetCertification certification = oCertification.get();

      LOG.debug(
          "matchAnyCertification {} resourceCertification {}",
          Arrays.toString(tagFQNs),
          certification.getTagLabel().getTagFQN());
      return Arrays.stream(tagFQNs)
          .anyMatch(tagFQN -> tagFQN.equals(certification.getTagLabel().getTagFQN()));
    }
  }

  @Function(
      name = "matchAnyClassification",
      input = "List of comma separated classification fully qualified names",
      description =
          "Returns true if the write being authorized adds or removes a tag of any of the given "
              + "classifications, including tags created in them later. Unlike matchAnyTag, it "
              + "does not read the tags the resource already has. Tags that a parent or a "
              + "glossary term implies are not counted, nor is certification, which is stored "
              + "apart from tags (guard it with EditCertification). False for reads and for writes that "
              + "change no tags. The changed tags are known only once the write is built, so use "
              + "it in a Deny rule on the operation that edits those tags (EditTags; EditTier "
              + "for Tier): an Allow rule with it grants nothing.",
      examples = {
        "matchAnyClassification('PersonalData')",
        "matchAnyClassification('PersonalData') && !hasAnyRole('DataSteward')"
      })
  @SuppressWarnings("unused")
  public boolean matchAnyClassification(String... classificationFQNs) {
    boolean changes = false;
    if (expressionValidation) {
      for (String classificationFqn : classificationFQNs) {
        validateEntityReference(Entity.CLASSIFICATION, classificationFqn);
      }
    } else if (resourceContext != null) {
      List<String> classifications = List.of(classificationFQNs);
      changes =
          resourceContext.getChangedTags().stream()
              .anyMatch(label -> isAppliedTagOfAny(label, classifications));
    }
    return changes;
  }

  // A DERIVED label is never stored: it comes from a parent or a glossary term, not the write.
  // Names compare as FQN parts, so a needlessly quoted spelling (e.g. "PII".Sensitive) still
  // matches.
  private static boolean isAppliedTagOfAny(TagLabel label, List<String> classificationFQNs) {
    String classification =
        label.getTagFQN() == null ? null : FullyQualifiedName.getRoot(label.getTagFQN());
    return label.getSource() == TagLabel.TagSource.CLASSIFICATION
        && !TagLabelUtil.isSystemGenerated(label)
        && classification != null
        && classificationFQNs.stream()
            .anyMatch(
                classificationFqn ->
                    FullyQualifiedName.quoteName(classificationFqn)
                        .equals(FullyQualifiedName.quoteName(classification)));
  }

  @Function(
      name = "matchTeam",
      input = "None",
      description =
          "Returns true if the user and the resource belongs to the team hierarchy where this policy is"
              + "attached. This allows restricting permissions to a resource to the members of the team hierarchy.",
      examples = {"matchTeam()"})
  @SuppressWarnings("unused")
  public boolean matchTeam() {
    if (expressionValidation) {
      return false;
    }
    if (resourceContext == null || nullOrEmpty(resourceContext.getOwners())) {
      return false;
    }
    if (policyContext == null || !policyContext.getEntityType().equals(Entity.TEAM)) {
      return false;
    }
    return subjectContext.isTeamAsset(policyContext.getEntityName(), resourceContext.getOwners())
        && subjectContext.isUserUnderTeam(policyContext.getEntityName());
  }

  @Function(
      name = "inAnyTeam",
      input = "List of comma separated team names",
      description =
          "Returns true if the user belongs under the hierarchy of any of the teams in the given team list.",
      examples = {"inAnyTeam('marketing')"})
  @SuppressWarnings("unused")
  public boolean inAnyTeam(String... teams) {
    if (expressionValidation) {
      for (String team : teams) {
        validateEntityByName(Entity.TEAM, team);
      }
      return false;
    }
    if (subjectContext == null) {
      return false;
    }
    for (String team : teams) {
      if (subjectContext.isUserUnderTeam(team)) {
        LOG.debug(
            "inAnyTeam - User {} is under the team {}", subjectContext.user().getName(), team);
        return true;
      }
      LOG.debug(
          "inAnyTeam - User {} is not under the team {}", subjectContext.user().getName(), team);
    }
    return false;
  }

  @Function(
      name = "hasAnyRole",
      input = "List of comma separated roles",
      description =
          "Returns true if the user (either direct or inherited from the parent teams) has one or more roles "
              + "from the list.",
      examples = {"hasAnyRole('DataSteward', 'DataEngineer')"})
  @SuppressWarnings("unused")
  public boolean hasAnyRole(String... roles) {
    boolean hasRole = false;
    if (expressionValidation) {
      for (String role : roles) {
        if (!proposedRoles.contains(role)) {
          validateEntityReference(Entity.ROLE, role);
        }
      }
    } else if (subjectContext != null) {
      hasRole = Arrays.stream(roles).anyMatch(subjectContext::hasAnyRole);
    }
    return hasRole;
  }

  @Function(
      name = "isAdminUser",
      input = "none",
      description =
          "Returns true if the user being accessed as a resource is an admin. Use with the "
              + "Impersonate operation to control whether bots can impersonate admin users.",
      examples = {"isAdminUser()", "!isAdminUser()"})
  @SuppressWarnings("unused")
  public boolean isAdminUser() {
    return matchesUserResource(user -> Boolean.TRUE.equals(user.getIsAdmin()));
  }

  @Function(
      name = "isBotUser",
      input = "none",
      description =
          "Returns true if the user being accessed as a resource is a bot. Use with the "
              + "Impersonate operation to control whether bots can impersonate other bots.",
      examples = {"isBotUser()", "!isBotUser()"})
  @SuppressWarnings("unused")
  public boolean isBotUser() {
    return matchesUserResource(user -> Boolean.TRUE.equals(user.getIsBot()));
  }

  @Function(
      name = "isImpersonated",
      input = "none",
      description =
          "Returns true if the request is attributed to a bot acting on the logged in user's "
              + "behalf - a bot impersonating the user through the X-Impersonate-User header, or an "
              + "MCP/AI tool call. This is the same attribution recorded as 'impersonatedBy' in the "
              + "audit log, not a check that an impersonation grant was authorized, so use it in "
              + "deny rules. Put it before tag conditions: tags are loaded lazily and this check "
              + "short circuits them for ordinary user requests.",
      examples = {
        "isImpersonated()",
        "isImpersonated() && matchAnyTag('Sensitivity.Confidential')"
      })
  @SuppressWarnings("unused")
  public boolean isImpersonated() {
    if (expressionValidation) {
      return false;
    }
    return ImpersonationContext.getImpersonatedBy() != null;
  }

  @Function(
      name = "impersonatedBy",
      input = "List of comma separated bot names",
      description =
          "Returns true if the request is attributed to any of the given bots. Names are matched "
              + "case insensitively, because an application bot's entity name and its user name "
              + "differ only in case (McpApplicationBot vs mcpapplicationbot) and either may reach "
              + "the policy. Carries the same attribution semantics as isImpersonated().",
      examples = {"impersonatedBy('McpApplicationBot')"})
  @SuppressWarnings("unused")
  public boolean impersonatedBy(String... botNames) {
    if (expressionValidation) {
      for (String botName : botNames) {
        validateBotName(botName);
      }
      return false;
    }
    String impersonatedBy = ImpersonationContext.getImpersonatedBy();
    return impersonatedBy != null
        && Arrays.stream(botNames).anyMatch(botName -> sameIdentifier(impersonatedBy, botName));
  }

  /**
   * Bot attribution carries a Bot entity name on an MCP call without X-Impersonate-User and the
   * bot's user name on any X-Impersonate-User call, REST or MCP, and for an application bot the two
   * differ, so accept either.
   */
  private void validateBotName(String botName) {
    try {
      Entity.getEntityByName(Entity.BOT, botName, "", NON_DELETED);
    } catch (EntityNotFoundException botNotFound) {
      validateBotUserName(botName);
    }
  }

  /**
   * Only a bot ever appears as the impersonating principal, so a human's name in this position
   * would save a deny rule that can never fire. Reject it rather than let it look enforced.
   */
  private void validateBotUserName(String botName) {
    User user;
    try {
      user = Entity.getEntityByName(Entity.USER, botName, "", NON_DELETED);
    } catch (EntityNotFoundException userNotFound) {
      if (!isUpdate) {
        throw userNotFound;
      }
      LOG.warn(
          "Stale reference in policy condition: bot '{}' not found. "
              + "Consider updating the policy rule condition.",
          botName);
      return;
    }
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      throw new IllegalArgumentException(
          String.format(
              "%s is a user, not a bot, and can never be the impersonating bot", botName));
    }
  }

  private boolean matchesUserResource(Predicate<User> predicate) {
    boolean result = false;
    if (!expressionValidation
        && resourceContext != null
        && Entity.USER.equals(resourceContext.getResource())
        && resourceContext.getEntity() instanceof User user) {
      result = predicate.test(user);
    }
    return result;
  }

  private void validateEntityReference(String entityType, String fqn) {
    try {
      Entity.getEntityReferenceByName(entityType, fqn, NON_DELETED);
    } catch (EntityNotFoundException e) {
      // Tags and glossary terms both appear as tag labels on entities,
      // so matchAnyTag/matchAllTags conditions may reference either type.
      if (Entity.TAG.equals(entityType)) {
        try {
          Entity.getEntityReferenceByName(Entity.GLOSSARY_TERM, fqn, NON_DELETED);
          return;
        } catch (EntityNotFoundException ignored) {
          // Fall through to stale-reference handling
        }
      }
      if (!isUpdate) {
        throw e;
      }
      LOG.warn(
          "Stale reference in policy condition: {} '{}' not found. "
              + "Consider updating the policy rule condition.",
          entityType,
          fqn);
    }
  }

  /**
   * Connector types are a closed set, so a typo is caught when the policy is written. Without this
   * {@code matchAnyServiceType('Snowflak')} would be accepted and then match no service on either
   * path, so a Deny meant to hide those assets would quietly hide nothing.
   */
  private void validateServiceType(String serviceType) {
    if (ServiceAttributeUtil.isKnownServiceType(serviceType)) {
      return;
    }
    throw new IllegalArgumentException(
        String.format(
            "'%s' is not a known service type. Expected one of: %s",
            serviceType,
            ServiceAttributeUtil.serviceTypes().stream()
                .sorted()
                .collect(Collectors.joining(", "))));
  }

  /**
   * The environment is a closed enum, so a typo can be caught when the policy is written rather
   * than silently never matching — which for a Deny rule means quietly granting access.
   */
  private void validateServiceEnvironment(String environment) {
    boolean known =
        Arrays.stream(ServiceAttributes.Environment.values())
            .anyMatch(value -> value.value().equalsIgnoreCase(environment));
    if (known) {
      return;
    }
    String allowed =
        Arrays.stream(ServiceAttributes.Environment.values())
            .map(ServiceAttributes.Environment::value)
            .collect(Collectors.joining(", "));
    throw new IllegalArgumentException(
        String.format(
            "'%s' is not a valid service environment. Expected one of: %s", environment, allowed));
  }

  /**
   * A service name is not scoped to one entity type — {@code prod} could be a database service or a
   * dashboard service — so every service type is tried before the name is called unknown.
   */
  private void validateServiceByName(String serviceName) {
    for (String serviceEntityType : Entity.getServiceEntityTypes()) {
      try {
        Entity.getEntityByName(serviceEntityType, serviceName, "", NON_DELETED);
        return;
      } catch (EntityNotFoundException ignored) {
        // Try the next service type; only an exhausted search means the name is unknown.
      }
    }
    if (!isUpdate) {
      throw new EntityNotFoundException(
          CatalogExceptionMessage.entityNotFound(Entity.DATABASE_SERVICE, serviceName));
    }
    LOG.warn(
        "Stale reference in policy condition: no service named '{}' found. "
            + "Consider updating the policy rule condition.",
        serviceName);
  }

  private void validateEntityByName(String entityType, String name) {
    try {
      Entity.getEntityByName(entityType, name, "", NON_DELETED);
    } catch (EntityNotFoundException e) {
      if (!isUpdate) {
        throw e;
      }
      LOG.warn(
          "Stale reference in policy condition: {} '{}' not found. "
              + "Consider updating the policy rule condition.",
          entityType,
          name);
    }
  }
}
