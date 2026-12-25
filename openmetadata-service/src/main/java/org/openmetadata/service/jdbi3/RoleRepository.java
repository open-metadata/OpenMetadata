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

package org.openmetadata.service.jdbi3;

import static java.lang.Boolean.FALSE;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.POLICIES;
import static org.openmetadata.service.util.EntityUtil.entityReferenceMatch;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.resources.teams.RoleResource;
import org.openmetadata.service.security.policyevaluator.PolicyConditionUpdater;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

@Slf4j
public class RoleRepository extends EntityRepository<Role> {
  public static final String DOMAIN_ONLY_ACCESS_ROLE = "DomainOnlyAccessRole";
  public static final String DEFAULT_BOT_ROLE = "DefaultBotRole";

  public RoleRepository() {
    super(
        RoleResource.COLLECTION_PATH,
        Entity.ROLE,
        Role.class,
        Entity.getCollectionDAO().roleDAO(),
        POLICIES,
        POLICIES);
  }

  @Override
  public void setFields(Role role, Fields fields, RelationIncludes relationIncludes) {
    role.setPolicies(fields.contains(POLICIES) ? getPolicies(role) : role.getPolicies());
    role.setTeams(fields.contains("teams") ? getTeams(role) : role.getTeams());
    role.withUsers(fields.contains("users") ? getUsers(role) : role.getUsers());
  }

  @Override
  public void clearFields(Role role, Fields fields) {
    role.setPolicies(fields.contains(POLICIES) ? role.getPolicies() : null);
    role.setTeams(fields.contains("teams") ? role.getTeams() : null);
    role.withUsers(fields.contains("users") ? role.getUsers() : null);
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<Role> roles) {
    if (roles == null || roles.isEmpty()) {
      return;
    }

    if (fields.contains(POLICIES)) {
      fetchAndSetPolicies(roles);
    }

    if (fields.contains("teams")) {
      fetchAndSetTeams(roles);
    }

    if (fields.contains("users")) {
      fetchAndSetUsers(roles);
    }

    // Handle standard fields that are managed by the parent class
    super.setFieldsInBulk(fields, roles);
  }

  private void fetchAndSetPolicies(List<Role> roles) {
    Map<UUID, List<EntityReference>> policies =
        batchFetchFromIdsManyToOne(roles, Relationship.HAS, Entity.POLICY, NON_DELETED);
    for (Role role : roles) {
      role.setPolicies(policies.getOrDefault(role.getId(), new ArrayList<>()));
    }
  }

  private void fetchAndSetTeams(List<Role> roles) {
    Map<UUID, List<EntityReference>> teams =
        batchFetchToIdsOneToMany(roles, Relationship.HAS, Entity.TEAM, NON_DELETED, ALL);
    for (Role role : roles) {
      role.setTeams(teams.getOrDefault(role.getId(), new ArrayList<>()));
    }
  }

  private void fetchAndSetUsers(List<Role> roles) {
    Map<UUID, List<EntityReference>> users =
        batchFetchToIdsOneToMany(roles, Relationship.HAS, Entity.USER, NON_DELETED, ALL);
    for (Role role : roles) {
      role.setUsers(users.getOrDefault(role.getId(), new ArrayList<>()));
    }
  }

  private List<EntityReference> getPolicies(@NonNull Role role) {
    return findTo(role.getId(), Entity.ROLE, Relationship.HAS, Entity.POLICY);
  }

  private List<EntityReference> getUsers(@NonNull Role role) {
    return findFrom(role.getId(), Entity.ROLE, Relationship.HAS, Entity.USER);
  }

  private List<EntityReference> getTeams(@NonNull Role role) {
    return findFrom(role.getId(), Entity.ROLE, Relationship.HAS, Entity.TEAM);
  }

  /**
   * If policy does not exist for this role, create a new entity reference. The actual policy gets created within the
   * storeEntity method call.
   */
  @Override
  public void prepare(Role role, boolean update) {
    if (listOrEmpty(role.getPolicies()).isEmpty()) {
      throw new IllegalArgumentException(CatalogExceptionMessage.EMPTY_POLICIES_IN_ROLE);
    }
    EntityUtil.populateEntityReferences(role.getPolicies());
  }

  /**
   * For regular incoming POST, PUT, PATCH operation calls, {@link RoleRepository#prepare(Role, boolean)} would create a
   * policy entity reference if it does not exist.
   *
   * <p>This method ensures that the role and its policy are stored correctly.
   */
  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("policies");
  }

  /**
   * "Admin" is the {@code isAdmin} flag, not a role, so no new role may take the name
   * (ADR:2026-11-12-admin-is-a-reserved-role-name). Checked here because POST and PUT both create
   * through this method, and roles cannot be renamed. Existing roles with the name stay editable.
   */
  @Override
  protected Role createNewEntity(Role role) {
    if (Entity.ADMIN_ROLE.equalsIgnoreCase(role.getName())) {
      throw new IllegalArgumentException(CatalogExceptionMessage.reservedRoleName(role.getName()));
    }
    return super.createNewEntity(role);
  }

  @Override
  public void storeEntity(Role role, boolean update) {
    store(role, update);
  }

  @Override
  public void storeEntities(List<Role> entities) {
    storeMany(entities);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<Role> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(Role::getId).toList();
    deleteFromMany(ids, Entity.ROLE, Relationship.HAS, Entity.POLICY);
  }

  @Override
  public void storeRelationships(Role role) {
    for (EntityReference policy : listOrEmpty(role.getPolicies())) {
      addRelationship(role.getId(), policy.getId(), Entity.ROLE, Entity.POLICY, Relationship.HAS);
    }
  }

  @Override
  public EntityRepository<Role>.EntityUpdater getUpdater(
      Role original, Role updated, Operation operation, ChangeSource changeSource) {
    return new RoleUpdater(original, updated, operation);
  }

  @Override
  protected void preDelete(Role entity, String deletedBy, boolean hardDelete) {
    if (FALSE.equals(entity.getAllowDelete())) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.systemEntityDeleteNotAllowed(entity.getName(), Entity.ROLE));
    }
  }

  @Override
  protected void postDelete(Role entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    // Users and teams holding this role resolve it into their policies.
    SubjectCache.invalidateAll();
    // A soft-deleted role already drops out of every user's roles, so conditions naming it match
    // nothing until a restore brings it back; only a hard delete rewrites them
    // (ADR:2026-10-30-deleted-policy-condition-references-become-false).
    if (hardDelete) {
      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.removeFromCondition(
                  condition, entity.getName(), PolicyConditionUpdater.ROLE_FUNCTIONS));
    }
  }

  @Override
  protected void postRestore(Role entity) {
    super.postRestore(entity);
    SubjectCache.invalidateAll();
  }

  /** Handles entity updated from PUT and POST operation. */
  public class RoleUpdater extends EntityUpdater {
    public RoleUpdater(Role original, Role updated, Operation operation) {
      super(original, updated, operation);
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      restrictSystemProviderChange(updated::setProvider);
      restrictAllowDeleteChange(
          original.getAllowDelete(), updated.getAllowDelete(), updated::setAllowDelete);
      compareAndUpdate(
          "policies",
          () -> {
            updatePolicies(listOrEmpty(original.getPolicies()), listOrEmpty(updated.getPolicies()));
            SubjectCache.invalidateAll();
          });
    }

    private void updatePolicies(
        List<EntityReference> origPolicies, List<EntityReference> updatedPolicies) {
      // Record change description
      List<EntityReference> deletedPolicies = new ArrayList<>();
      List<EntityReference> addedPolicies = new ArrayList<>();
      boolean changed =
          recordListChange(
              "policies",
              origPolicies,
              updatedPolicies,
              addedPolicies,
              deletedPolicies,
              entityReferenceMatch);

      if (changed) {
        // Remove all the Role to policy relationships
        deleteFrom(original.getId(), Entity.ROLE, Relationship.HAS, Entity.POLICY);

        // Add Role to policy relationships back based on Updated entity
        storeRelationships(updated);
      }
    }
  }
}
