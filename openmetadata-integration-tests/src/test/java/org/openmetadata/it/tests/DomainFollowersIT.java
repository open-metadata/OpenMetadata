/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Following a domain and a subdomain: the follower is stored and returned with
 * {@code fields=followers}, and unfollowing removes only that user.
 * DomainResourceIT turns BaseEntityIT's follower tests off, so this is the
 * server half of the Domains page's Follow button.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class DomainFollowersIT {

  @Test
  void aDomainAndItsSubdomainAreFollowedAndUnfollowedPerUser(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    UUID user1 = SharedEntities.get().USER1.getId();
    UUID user2 = SharedEntities.get().USER2.getId();
    Domain parent = create(client, ns.prefix("followed"), null);
    Domain sub = create(client, ns.prefix("followedSub"), parent.getFullyQualifiedName());

    for (Domain domain : List.of(parent, sub)) {
      follow(client, domain, user1);
      follow(client, domain, user2);

      assertEquals(2, followerIds(client, domain).size());
      assertTrue(followerIds(client, domain).containsAll(List.of(user1, user2)));

      unfollow(client, domain, user1);

      assertEquals(List.of(user2), followerIds(client, domain));
    }
  }

  private static Domain create(OpenMetadataClient client, String name, String parent) {
    return client
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("Followed domain")
                .withParent(parent));
  }

  private static void follow(OpenMetadataClient client, Domain domain, UUID userId) {
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/domains/" + domain.getId() + "/followers",
            userId,
            ChangeEvent.class);
  }

  private static void unfollow(OpenMetadataClient client, Domain domain, UUID userId) {
    client
        .getHttpClient()
        .execute(
            HttpMethod.DELETE,
            "/v1/domains/" + domain.getId() + "/followers/" + userId,
            null,
            ChangeEvent.class);
  }

  private static List<UUID> followerIds(OpenMetadataClient client, Domain domain) {
    List<EntityReference> followers =
        client.domains().get(domain.getId().toString(), "followers").getFollowers();

    return followers == null ? List.of() : followers.stream().map(EntityReference::getId).toList();
  }
}
