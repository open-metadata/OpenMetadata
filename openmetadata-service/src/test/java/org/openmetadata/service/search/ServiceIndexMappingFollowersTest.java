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
package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Every service takes followers, and the Following views find what a user follows with a {@code
 * term} query on {@code followers}. Service indexes are {@code dynamic: false}, so a service index
 * without a {@code followers} mapping keeps the ids in {@code _source} but never matches them.
 */
class ServiceIndexMappingFollowersTest {

  private static final List<String> LANGUAGES = List.of("en", "jp", "ko", "ru", "zh");

  @Test
  void everyServiceIndexMapsFollowersAsKeywordInEveryLanguage() {
    JsonNode indexMapping = load("elasticsearch/indexMapping.json");
    List<String> serviceMappingFiles = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : indexMapping.properties()) {
      if (entry.getKey().endsWith("Service")) {
        serviceMappingFiles.add(entry.getValue().path("indexMappingFile").asText());
      }
    }
    assertFalse(serviceMappingFiles.isEmpty(), "indexMapping.json lists no service indexes");

    for (String file : serviceMappingFiles) {
      for (String language : LANGUAGES) {
        String path = String.format(file, language).substring(1);
        JsonNode followers = load(path).path("mappings").path("properties").path("followers");
        assertEquals(
            "keyword",
            followers.path("type").asText(),
            path + " must map followers as keyword so followed services can be found");
      }
    }
  }

  private JsonNode load(String path) {
    final JsonNode root;
    try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
      assertNotNull(in, "Could not locate " + path + " on the test classpath");
      root = JsonUtils.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new AssertionError("Failed to read " + path, e);
    }
    return root;
  }
}
