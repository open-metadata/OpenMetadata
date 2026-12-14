package org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl;

import static org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy.ASSIGN_ADMINS;
import static org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy.DOMAIN_OWNERS;
import static org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy.NONE;
import static org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy.SERVICE_AND_DOMAIN_OWNERS;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * An approval node's assignee rule as {@code UserApprovalTask} deploys it on the node's
 * {@code assigneesExpr} field: the node config's flags, the candidates that carry an id as
 * {@code candidateIds}, and the ones named only by FQN split into {@code users} and {@code teams}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AssigneeRule(
    @JsonProperty("addReviewers") Boolean addReviewers,
    @JsonProperty("addOwners") Boolean addOwners,
    @JsonProperty("addDomainOwners") Boolean addDomainOwners,
    // Only a process deployed before 2.1.2 carries this; the schema field it came from is gone.
    @JsonProperty("cascadeOwners") Boolean cascadeOwners,
    @JsonProperty("emptyAssigneeStrategy") String emptyAssigneeStrategy,
    @JsonProperty("candidateIds") List<EntityReference> candidateIds,
    @JsonProperty("users") List<String> users,
    @JsonProperty("teams") List<String> teams) {

  /** Reads the deployed rule, whether Flowable hands it over as JSON text or as a parsed map. */
  public static AssigneeRule from(final Object deployedRule) {
    return JsonUtils.readOrConvertValue(deployedRule, AssigneeRule.class);
  }

  public boolean takesReviewers() {
    return !Boolean.FALSE.equals(addReviewers);
  }

  public boolean takesOwners() {
    return Boolean.TRUE.equals(addOwners);
  }

  public boolean takesDomainOwners() {
    return Boolean.TRUE.equals(addDomainOwners);
  }

  // Whether a step that resolves no one asks owners up the asset's hierarchy before the admins
  // (ADR:2026-12-14-the-service-and-domain-owner-fallback-is-an-empty-assignee-strategy).
  public boolean cascadesOwners() {
    final EmptyAssigneeStrategy strategy = emptyStrategy();
    return Boolean.TRUE.equals(cascadeOwners)
        || strategy == SERVICE_AND_DOMAIN_OWNERS
        || strategy == DOMAIN_OWNERS;
  }

  public boolean asksServiceOwners() {
    return emptyStrategy() != DOMAIN_OWNERS;
  }

  public boolean fallsBackToAdmins() {
    final EmptyAssigneeStrategy strategy = emptyStrategy();
    return strategy == ASSIGN_ADMINS
        || strategy == SERVICE_AND_DOMAIN_OWNERS
        || strategy == DOMAIN_OWNERS;
  }

  // A stored definition may carry the key with a null value; it means the default, none.
  public EmptyAssigneeStrategy emptyStrategy() {
    return emptyAssigneeStrategy == null
        ? NONE
        : EmptyAssigneeStrategy.fromValue(emptyAssigneeStrategy);
  }

  public List<EntityReference> candidateIdsOrEmpty() {
    return candidateIds == null ? List.of() : candidateIds;
  }

  public List<String> usersOrEmpty() {
    return users == null ? List.of() : users;
  }

  public List<String> teamsOrEmpty() {
    return teams == null ? List.of() : teams;
  }
}
