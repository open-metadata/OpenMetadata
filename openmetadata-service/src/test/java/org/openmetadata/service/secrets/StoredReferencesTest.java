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

package org.openmetadata.service.secrets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.secrets.StoredReferences.StoredReference;

class StoredReferencesTest {
  private static final String FERNET_KEY = "-uvd2sz2yfe3XoJZnBk3Aw9o_CjL36hHv_yFJlZL3-g=";
  private static final String OTHER_KEY = "mFNuF9gyyS4zNItmwvFq8wAf9TUFnNwj6m6pW1P5RjE=";

  private final Fernet fernet = Fernet.getInstance();

  @BeforeEach
  void setUp() {
    fernet.setFernetKey(FERNET_KEY);
  }

  @Test
  void findsEveryReferenceWhereverItSitsAndWhateverWrapsIt() {
    JsonNode row =
        JsonUtils.valueToTree(
            Map.of(
                "connection",
                Map.of(
                    "password",
                    wrapped("/om/source/database/svc/password"),
                    "a/b~c",
                    "secret:/plain/reference"),
                "servers",
                List.of("not a reference", wrapped("/om/source/mcp/svc/servers/0/apikey")),
                "description",
                fernet.encrypt("just a value")));

    List<StoredReference> references =
        StoredReferences.in(row, fernet).stream()
            .sorted((left, right) -> left.pointer().compareTo(right.pointer()))
            .toList();

    assertEquals(
        List.of(
            new StoredReference("/connection/a~1b~0c", "/plain/reference"),
            new StoredReference("/connection/password", "/om/source/database/svc/password"),
            new StoredReference("/servers/1", "/om/source/mcp/svc/servers/0/apikey")),
        references);
  }

  @Test
  void aTokenNoConfiguredKeyOpensIsNotAReference() {
    fernet.setFernetKey(OTHER_KEY);
    String foreignToken = fernet.encrypt("secret:/om/source/database/svc/password");
    fernet.setFernetKey(FERNET_KEY);

    assertEquals(
        List.of(),
        StoredReferences.in(JsonUtils.valueToTree(Map.of("password", foreignToken)), fernet));
  }

  @Test
  void replacesAFieldOrAnElementAndReadsItBack() {
    JsonNode row =
        JsonUtils.valueToTree(
            Map.of("connection", Map.of("password", "old"), "keys", List.of("a", "b")));

    StoredReferences.replace(
        row, "/connection/password", wrapped("/om/target/database/svc/password"));
    StoredReferences.replace(row, "/keys/1", "secret:/om/target/key");

    assertEquals(
        Optional.of("/om/target/database/svc/password"),
        StoredReferences.at(row, "/connection/password", fernet));
    assertEquals(Optional.of("/om/target/key"), StoredReferences.at(row, "/keys/1", fernet));
    assertEquals(Optional.empty(), StoredReferences.at(row, "/keys/0", fernet));
    assertEquals(Optional.empty(), StoredReferences.at(row, "/missing", fernet));
  }

  @Test
  void replacingUnderAValueThatIsNotAContainerFails() {
    JsonNode row = JsonUtils.valueToTree(Map.of("password", "old"));

    assertThrows(
        IllegalArgumentException.class,
        () -> StoredReferences.replace(row, "/password/inner", "new"));
  }

  private String wrapped(String name) {
    return fernet.encrypt(SecretsManager.SECRET_FIELD_PREFIX + name);
  }
}
