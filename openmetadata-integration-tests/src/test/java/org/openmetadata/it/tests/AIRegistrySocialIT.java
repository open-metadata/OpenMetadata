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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.factories.AIRegistryAssetTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;

@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class AIRegistrySocialIT {
  @ParameterizedTest
  @CsvSource({
    "aiApplication, aiApplications",
    "llmModel, llmModels",
    "mcpServer, mcpServers",
    "promptTemplate, promptTemplates",
    "aiSkill, aiSkills"
  })
  void aReaderVotesOnAndFollowsAnAssetWithoutEditingIt(
      String type, String collection, TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final User user = UserTestFactory.createUser(ns, "reader");
    final var reader = SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    final String readerId = user.getId().toString();
    final JsonNode created =
        http(
            admin,
            HttpMethod.POST,
            "/v1/" + collection,
            AIRegistryAssetTestFactory.createRequest(type, ns.shortPrefix("social"), ns));
    final UUID id = UUID.fromString(created.path("id").asText());
    ns.trackRoot(type, id);
    final String path = "/v1/" + collection + "/" + id;

    vote(reader, path, "votedUp");
    http(reader, HttpMethod.PUT, path + "/followers", UUID.fromString(readerId));

    final JsonNode liked = read(admin, path);
    assertEquals(1, liked.at("/votes/upVotes").asInt());
    assertEquals(readerId, liked.at("/votes/upVoters/0/id").asText());
    assertEquals(readerId, liked.at("/followers/0/id").asText());
    awaitIndexed(admin, type, id, 1, readerId);

    assertThrows(
        InvalidRequestException.class, () -> http(reader, HttpMethod.PUT, path + "/vote", null));
    vote(reader, path, "votedDown");
    final JsonNode disliked = read(admin, path);
    assertEquals(0, disliked.at("/votes/upVotes").asInt());
    assertEquals(1, disliked.at("/votes/downVotes").asInt());

    vote(reader, path, "unVoted");
    http(reader, HttpMethod.DELETE, path + "/followers/" + readerId, null);
    final JsonNode cleared = read(admin, path);
    assertEquals(0, cleared.at("/votes/upVotes").asInt());
    assertEquals(0, cleared.at("/votes/downVotes").asInt());
    assertTrue(cleared.path("followers").isEmpty());
    awaitIndexed(admin, type, id, 0, null);
  }

  private static void awaitIndexed(
      OpenMetadataClient client, String type, UUID id, int votes, String follower) {
    Awaitility.await("votes and followers of " + type + " in search")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              final JsonNode document =
                  http(client, HttpMethod.GET, "/v1/search/get/" + type + "/doc/" + id, null);
              assertEquals(votes, document.path("totalVotes").asInt());
              final JsonNode followers = document.path("followers");
              assertEquals(follower == null ? 0 : 1, followers.size());
              if (follower != null) {
                assertEquals(follower, followers.get(0).asText());
              }
            });
  }

  private static JsonNode read(OpenMetadataClient client, String path) {
    return http(client, HttpMethod.GET, path + "?fields=votes,followers", null);
  }

  private static void vote(OpenMetadataClient client, String path, String vote) {
    http(client, HttpMethod.PUT, path + "/vote", Map.of("updatedVoteType", vote));
  }

  private static JsonNode http(
      OpenMetadataClient client, HttpMethod method, String path, Object body) {
    return client.getHttpClient().execute(method, path, body, JsonNode.class);
  }
}
