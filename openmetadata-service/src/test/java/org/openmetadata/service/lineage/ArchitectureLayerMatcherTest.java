/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.lineage.ArchitectureLayer;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Runs the matcher cases shared with the UI test ({@code architectureLayer.utils.test.ts}), so the
 * server and the UI always put an asset in the same layer.
 */
class ArchitectureLayerMatcherTest {
  private static final String SHARED_CASES = "/lineage/architecture-layer-matcher-cases.json";

  static Stream<Arguments> sharedCases() throws IOException {
    try (InputStream in = ArchitectureLayerMatcherTest.class.getResourceAsStream(SHARED_CASES)) {
      JsonNode root = JsonUtils.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
      List<Arguments> cases = new ArrayList<>();
      for (JsonNode c : root.get("cases")) {
        cases.add(Arguments.of(c.get("name").asText(), c));
      }
      return cases.stream();
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("sharedCases")
  void matchesLikeTheUi(String name, JsonNode sharedCase) {
    List<ArchitectureLayer> layers = new ArrayList<>();
    for (JsonNode layer : sharedCase.get("layers")) {
      layers.add(JsonUtils.convertValue(layer, ArchitectureLayer.class));
    }
    JsonNode asset = sharedCase.get("asset");
    String fqn =
        asset.hasNonNull("fullyQualifiedName") ? asset.get("fullyQualifiedName").asText() : null;
    List<String> tags = new ArrayList<>();
    if (asset.has("tags")) {
      asset.get("tags").forEach(tag -> tags.add(tag.asText()));
    }
    JsonNode expected = sharedCase.get("expected");

    Integer actual =
        ArchitectureLayerMatcher.of(layers)
            .match(fqn, tags)
            .map(ArchitectureLayerMatcher.Match::index)
            .orElse(null);

    assertEquals(expected.isNull() ? null : expected.asInt(), actual, name);
  }
}
