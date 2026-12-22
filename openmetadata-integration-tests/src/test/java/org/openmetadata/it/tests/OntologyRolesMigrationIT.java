package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.migration.utils.v210.OntologyRolesMigration;

/**
 * Exercises the 2.1.0 step that gives the DataSteward role of an installed catalog the ontology
 * policies. The step writes the role's policy edges to a scratch database that starts with
 * DataSteward holding only a custom policy. It still looks the role and the two policies up through
 * the server's repositories; both policies are seeded, so that creates nothing.
 */
class OntologyRolesMigrationIT {
  private static final String AUTHOR_POLICY = "OntologyAuthorPolicy";
  private static final String REVIEWER_POLICY = "OntologyReviewerPolicy";

  @Test
  void upgradeAttachesEachPolicyOnceAndLeavesCustomPoliciesAlone() {
    final UUID steward = SdkClients.adminClient().roles().getByName("DataSteward").getId();
    final String author = policyId(AUTHOR_POLICY);
    final String reviewer = policyId(REVIEWER_POLICY);
    final UUID custom = UUID.randomUUID();

    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, "entity_relationship");
          final CollectionDAO dao = handle.attach(CollectionDAO.class);
          dao.relationshipDAO()
              .insert(steward, custom, Entity.ROLE, Entity.POLICY, Relationship.HAS.ordinal());

          OntologyRolesMigration.attachOntologyPoliciesToDataSteward(dao);
          OntologyRolesMigration.attachOntologyPoliciesToDataSteward(dao);

          final List<String> afterTwoRuns = policyIds(handle, steward);
          assertEquals(1, afterTwoRuns.stream().filter(author::equals).count());
          assertEquals(1, afterTwoRuns.stream().filter(reviewer::equals).count());
          assertEquals(
              List.of(custom.toString()),
              afterTwoRuns.stream()
                  .filter(id -> !author.equals(id) && !reviewer.equals(id))
                  .toList());
        });
  }

  private static List<String> policyIds(final Handle handle, final UUID role) {
    return handle
        .createQuery(
            "SELECT toId FROM entity_relationship WHERE fromId = :role"
                + " AND fromEntity = 'role' AND toEntity = 'policy'")
        .bind("role", role.toString())
        .mapTo(String.class)
        .list();
  }

  private static String policyId(final String name) {
    return SdkClients.adminClient().policies().getByName(name).getId().toString();
  }
}
