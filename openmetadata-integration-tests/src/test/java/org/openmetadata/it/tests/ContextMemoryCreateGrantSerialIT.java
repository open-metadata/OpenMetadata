package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ContextMemoryCreateGrantIT.adminMemories;
import static org.openmetadata.it.tests.ContextMemoryCreateGrantIT.anchoredMemory;
import static org.openmetadata.it.tests.ContextMemoryCreateGrantIT.createUser;
import static org.openmetadata.it.tests.ContextMemoryCreateGrantIT.mayCaptureMemories;
import static org.openmetadata.it.tests.ContextMemoryCreateGrantIT.memoriesAs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;

/**
 * Without Data Consumer's default grant, only admins create context memories.
 *
 * <p>Runs alone: it removes the create rule from the seeded {@code DataConsumerPolicy}, which the
 * Organization team's Data Consumer role gives every user on the server. A test cannot remove a
 * default grant from its own users only.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class ContextMemoryCreateGrantSerialIT {
  private static final String DATA_CONSUMER_POLICY = "DataConsumerPolicy";
  private static final String GRANT_RULE = "DataConsumerPolicy-CreateContextMemory-Rule";

  @Test
  void removingTheRuleMakesCreationAdminOnly(TestNamespace ns) {
    Table anchor = ShortStackFactory.table(ns);
    User author = createUser(ns, null);
    Rule grant = removeGrant();
    try {
      assertThrows(
          ForbiddenException.class,
          () -> memoriesAs(author).create(anchoredMemory(ns, "withdrawn", anchor)));
      assertFalse(mayCaptureMemories(author));
      adminMemories().create(anchoredMemory(ns, "admin-still", anchor));
    } finally {
      restoreGrant(grant);
    }

    assertTrue(mayCaptureMemories(author));
    memoriesAs(author).create(anchoredMemory(ns, "restored", anchor));
  }

  private static Rule removeGrant() {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy = admin.policies().getByName(DATA_CONSUMER_POLICY, "rules");
    Rule grant =
        policy.getRules().stream()
            .filter(rule -> GRANT_RULE.equals(rule.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError(GRANT_RULE + " must be seeded"));
    policy.getRules().remove(grant);
    admin.policies().update(policy.getId(), policy);
    return grant;
  }

  private static void restoreGrant(Rule grant) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy current = admin.policies().getByName(DATA_CONSUMER_POLICY, "rules");
    current.getRules().add(grant);
    admin.policies().update(current.getId(), current);
  }
}
