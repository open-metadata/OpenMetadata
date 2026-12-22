package org.openmetadata.it.util;

import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * A user one test creates in its own {@link TestNamespace}, with a client signed in as that user.
 * The namespace deletes the user, and any role and policy made for it, when the test ends.
 */
public record OwnedUser(User user, OpenMetadataClient client) {

  /** A user with no role of its own. */
  public static OwnedUser create(final TestNamespace ns, final String base) {
    return create(ns, base, List.of());
  }

  /** A user whose own role allows every operation on every resource. */
  public static OwnedUser createAllowAll(final TestNamespace ns, final String base) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Rule allowAll =
        new Rule()
            .withName("AllowAll")
            .withResources(List.of("All"))
            .withOperations(List.of(MetadataOperation.ALL))
            .withEffect(Rule.Effect.ALLOW);
    final Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix(base + "_policy"))
                        .withRules(List.of(allowAll))));
    final Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix(base + "_role"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    return create(ns, base, List.of(role.getId()));
  }

  private static OwnedUser create(
      final TestNamespace ns, final String base, final List<UUID> roleIds) {
    final String name = ns.shortPrefix(base);
    final User user =
        ns.trackRoot(
            Entity.USER,
            SdkClients.adminClient()
                .users()
                .create(
                    new CreateUser()
                        .withName(name)
                        .withEmail(name + "@test.openmetadata.org")
                        .withRoles(roleIds)));
    return new OwnedUser(
        user, SdkClients.createClient(user.getName(), user.getEmail(), new String[] {}));
  }

  public EntityReference ref() {
    return user.getEntityReference();
  }

  public UUID id() {
    return user.getId();
  }

  public String name() {
    return user.getName();
  }
}
