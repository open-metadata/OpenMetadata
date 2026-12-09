package org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.util.EntityUtil;

/**
 * The users an approval node's {@link AssigneeRule} picks from the entity under review, as entity
 * links with teams expanded to their members. Shared by the node when it opens a task and by the
 * refresh that re-applies the rule when the entity's inherited owners or reviewers change, so both
 * read the entity the same way.
 */
@Slf4j
public final class ApprovalAssigneeRules {
  private static final int ADMIN_PAGE_SIZE = 50;

  private ApprovalAssigneeRules() {}

  /**
   * Applies the rule to the entity, after the assignees the step already holds ({@code seed}, the
   * task-provided reviewers). The requester is not removed here: callers remove it, and only the
   * cascade below treats a step that resolved nobody but the requester as empty.
   */
  public static Set<String> fromEntity(
      final AssigneeRule rule,
      final MessageParser.EntityLink entityLink,
      final List<String> seed,
      final Set<String> requesterEntityLinks,
      final boolean ownersAssignable) {
    final EntityInterface<?> entity = loadEntity(rule, entityLink);
    final Set<String> assignees = new LinkedHashSet<>(seed);
    assignees.addAll(expandTeams(resolveCandidates(rule.candidateIdsOrEmpty())));
    if (rule.takesReviewers()) {
      assignees.addAll(
          reviewersOrOwnerFallback(entityLink.getEntityType(), entity, ownersAssignable));
    }
    if (rule.takesOwners() && ownersAssignable) {
      assignees.addAll(expandTeams(listOrEmpty(entity.getOwners())));
    }
    if (rule.takesDomainOwners()) {
      assignees.addAll(expandTeams(OwnerCascade.domainOwners(entityLink.getEntityType(), entity)));
    }
    assignees.addAll(namedUsers(rule.usersOrEmpty()));
    assignees.addAll(namedTeamMembers(rule.teamsOrEmpty()));
    if (cascadesToOwners(rule, assignees, requesterEntityLinks, ownersAssignable)) {
      assignees.addAll(ownerCascade(entity, entityLink.getEntityType(), requesterEntityLinks));
    }
    return assignees;
  }

  /** Every platform admin, as user links. A lookup failure yields whoever was read before it. */
  public static List<String> admins() {
    final UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    final ListFilter listFilter = new ListFilter(Include.NON_DELETED);
    listFilter.addQueryParam("isAdmin", "true");
    final List<String> admins = new ArrayList<>();
    String after = null;
    try {
      do {
        final ResultList<User> page =
            userRepository.listAfter(
                null, EntityUtil.Fields.EMPTY_FIELDS, listFilter, ADMIN_PAGE_SIZE, after);
        page.getData().forEach(user -> admins.add(userLink(user.getFullyQualifiedName())));
        after = page.getPaging().getAfter();
      } while (after != null);
    } catch (JdbiException | EntityNotFoundException e) {
      // A transient admin-lookup failure must not fail the approval: the task opens with whoever
      // was read, possibly unassigned, instead of raising a BpmnError.
      LOG.warn("Failed to resolve admin assignees for empty-assignee fallback: {}", e.getMessage());
    }
    return admins;
  }

  /** Entity links for the references, with each team replaced by its members. */
  public static List<String> expandTeams(final List<EntityReference> references) {
    final List<String> links = new ArrayList<>();
    for (final EntityReference reference : references) {
      if (Entity.TEAM.equals(reference.getType())) {
        links.addAll(teamMembers(reference.getFullyQualifiedName()));
      } else {
        links.add(
            new MessageParser.EntityLink(reference.getType(), reference.getFullyQualifiedName())
                .getLinkString());
      }
    }
    return links;
  }

  public static String userLink(final String userFqn) {
    return new MessageParser.EntityLink(Entity.USER, userFqn).getLinkString();
  }

  private static EntityInterface<?> loadEntity(
      final AssigneeRule rule, final MessageParser.EntityLink entityLink) {
    final EntityRepository<?> repository = Entity.getEntityRepository(entityLink.getEntityType());
    String fields =
        relationshipFields(entityLink.getEntityType(), repository.isSupportsReviewers());
    if ((rule.takesDomainOwners() || rule.cascadesOwners())
        && repository.isSupportsDomains()
        && !Entity.DOMAIN.equals(entityLink.getEntityType())) {
      fields = "%s,%s".formatted(fields, Entity.FIELD_DOMAINS);
    }
    return Entity.getEntity(entityLink, fields, Include.ALL);
  }

  private static String relationshipFields(
      final String entityType, final boolean entitySupportsReviewers) {
    final String fields;
    if (!entitySupportsReviewers) {
      fields = Entity.FIELD_OWNERS;
    } else {
      fields =
          switch (entityType) {
            case Entity.TAG -> "reviewers,owners,classification";
            case Entity.GLOSSARY_TERM -> "reviewers,owners,parent,glossary";
            default -> "reviewers,owners";
          };
    }
    return fields;
  }

  /**
   * The entity's reviewers; when it has none and owners may be assigned, its owners instead. A
   * parent clearing its reviewers therefore moves an approval to the owners.
   */
  private static List<String> reviewersOrOwnerFallback(
      final String entityType, final EntityInterface<?> entity, final boolean ownersAssignable) {
    final boolean supportsReviewers = Entity.getEntityRepository(entityType).isSupportsReviewers();
    final List<EntityReference> reviewers =
        supportsReviewers ? effectiveReviewers(entityType, entity) : List.of();
    final List<String> assignees;
    if (!reviewers.isEmpty()) {
      assignees = expandTeams(reviewers);
    } else if (ownersAssignable && !nullOrEmpty(entity.getOwners())) {
      assignees = expandTeams(entity.getOwners());
    } else {
      assignees = List.of();
    }
    return assignees;
  }

  private static List<EntityReference> effectiveReviewers(
      final String entityType, final EntityInterface<?> entity) {
    final List<EntityReference> reviewers;
    if (!nullOrEmpty(entity.getReviewers())) {
      reviewers = entity.getReviewers();
    } else {
      reviewers =
          switch (entityType) {
            case Entity.GLOSSARY_TERM -> glossaryTermReviewers((GlossaryTerm) entity);
            case Entity.TAG -> tagReviewers((Tag) entity);
            default -> List.of();
          };
    }
    return reviewers;
  }

  private static List<EntityReference> glossaryTermReviewers(final GlossaryTerm term) {
    List<EntityReference> reviewers = List.of();
    if (term.getParent() != null) {
      final GlossaryTerm parentTerm =
          Entity.getEntity(
              term.getParent().withType(Entity.GLOSSARY_TERM),
              Entity.FIELD_REVIEWERS,
              Include.NON_DELETED);
      reviewers = listOrEmpty(parentTerm.getReviewers());
    }
    if (reviewers.isEmpty() && term.getGlossary() != null) {
      final Glossary glossary =
          Entity.getEntity(term.getGlossary(), Entity.FIELD_REVIEWERS, Include.NON_DELETED);
      reviewers = listOrEmpty(glossary.getReviewers());
    }
    return reviewers;
  }

  private static List<EntityReference> tagReviewers(final Tag tag) {
    List<EntityReference> reviewers = List.of();
    if (tag.getClassification() != null) {
      final Classification classification =
          Entity.getEntity(tag.getClassification(), Entity.FIELD_REVIEWERS, Include.NON_DELETED);
      reviewers = listOrEmpty(classification.getReviewers());
    }
    return reviewers;
  }

  private static List<EntityReference> resolveCandidates(final List<EntityReference> candidates) {
    return candidates.stream()
        .map(ApprovalAssigneeRules::resolveCandidate)
        .flatMap(Optional::stream)
        .toList();
  }

  private static Optional<EntityReference> resolveCandidate(final EntityReference candidate) {
    Optional<EntityReference> resolved;
    try {
      resolved = Optional.of(Entity.getEntityReference(candidate, Include.NON_DELETED));
    } catch (EntityNotFoundException missing) {
      LOG.debug("Approval candidate {} no longer exists", candidate.getId());
      resolved = Optional.empty();
    }
    return resolved;
  }

  private static List<String> namedUsers(final List<String> userFqns) {
    return userFqns.stream()
        .filter(userFqn -> userFqn != null && !userFqn.isBlank())
        .map(ApprovalAssigneeRules::userLink)
        .toList();
  }

  private static List<String> namedTeamMembers(final List<String> teamFqns) {
    return teamFqns.stream()
        .filter(teamFqn -> teamFqn != null && !teamFqn.isBlank())
        .flatMap(teamFqn -> teamMembers(teamFqn).stream())
        .toList();
  }

  private static List<String> teamMembers(final String teamFqn) {
    List<String> members = List.of();
    try {
      final Team team =
          Entity.getEntity(
              new MessageParser.EntityLink(Entity.TEAM, teamFqn), "users", Include.ALL);
      members =
          listOrEmpty(team.getUsers()).stream()
              .map(
                  user ->
                      new MessageParser.EntityLink(user.getType(), user.getFullyQualifiedName())
                          .getLinkString())
              .toList();
    } catch (JdbiException | EntityNotFoundException e) {
      LOG.warn("Failed to expand team {}: {}", teamFqn, e.getMessage());
    }
    return members;
  }

  // A step that resolves only the requester counts as empty: they are removed by the caller.
  private static boolean cascadesToOwners(
      final AssigneeRule rule,
      final Set<String> assignees,
      final Set<String> requesterEntityLinks,
      final boolean ownersAssignable) {
    return requesterEntityLinks.containsAll(assignees) && ownersAssignable && rule.cascadesOwners();
  }

  private static List<String> ownerCascade(
      final EntityInterface<?> entity,
      final String entityType,
      final Set<String> requesterEntityLinks) {
    return OwnerCascade.resolve(
        entity,
        entityType,
        owners ->
            expandTeams(owners).stream()
                .filter(owner -> !requesterEntityLinks.contains(owner))
                .toList());
  }
}
