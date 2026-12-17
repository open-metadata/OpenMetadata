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

package org.openmetadata.service.config.source;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

class StoredSettingChangesTest {
  private static final JsonNode STORED =
      json("{'provider':'google','oidc':{'id':'client','secret':'s'}}");
  private static final JsonNode READ =
      json(
          "{'provider':'google','useNonce':'true','adminEmails':[],"
              + "'oidc':{'id':'client','secret':'s','tokenValidity':3600}}");

  @Test
  void anUnchangedWriteStoresWhatIsStored() {
    assertEquals(STORED, StoredSettingChanges.of(STORED, READ, READ, PatchedPaths.NONE));
  }

  @Test
  void aChangedFieldIsStoredWithoutTheDefaultsAroundIt() {
    JsonNode written = READ.deepCopy();
    ((ObjectNode) written.get("oidc")).put("id", "other");

    assertEquals(
        json("{'provider':'google','oidc':{'id':'other','secret':'s'}}"),
        StoredSettingChanges.of(STORED, READ, written, PatchedPaths.NONE));
  }

  @Test
  void anAddedObjectKeepsOnlyWhatDiffersFromItsDefaults() {
    JsonNode read = READ.deepCopy();
    ((ObjectNode) read).set("security", json("{'strict':false,'tokenValidity':3600}"));
    JsonNode written = read.deepCopy();
    ((ObjectNode) written.get("security")).put("strict", true);

    assertEquals(
        json(
            "{'provider':'google','oidc':{'id':'client','secret':'s'},'security':{'strict':true}}"),
        StoredSettingChanges.of(STORED, read, written, PatchedPaths.NONE));
  }

  /** The class may have no default for the object, so a reader would find none. */
  @Test
  void anAddedObjectHoldingOnlyDefaultsIsKeptEmpty() {
    JsonNode read = READ.deepCopy();
    ((ObjectNode) read).set("security", json("{'strict':false}"));

    assertEquals(
        json("{'provider':'google','oidc':{'id':'client','secret':'s'},'security':{}}"),
        StoredSettingChanges.of(STORED, read, read, PatchedPaths.NONE));
  }

  @Test
  void aFieldTheRequestSetIsStoredEvenAtItsDefault() {
    assertEquals(
        json("{'provider':'google','useNonce':'true','oidc':{'id':'client','secret':'s'}}"),
        StoredSettingChanges.of(
            STORED, READ, READ, new PatchedPaths(Set.of("/useNonce"), Set.of())));
  }

  @Test
  void aSetObjectIsStoredWhole() {
    assertEquals(
        json("{'provider':'google','oidc':{'id':'client','secret':'s','tokenValidity':3600}}"),
        StoredSettingChanges.of(STORED, READ, READ, new PatchedPaths(Set.of("/oidc"), Set.of())));
  }

  @Test
  void aChangedArrayIsStoredWhole() {
    JsonNode written = READ.deepCopy();
    ((ObjectNode) written).set("adminEmails", json("['admin@example.com']"));

    assertEquals(
        json(
            "{'provider':'google','adminEmails':['admin@example.com'],"
                + "'oidc':{'id':'client','secret':'s'}}"),
        StoredSettingChanges.of(STORED, READ, written, PatchedPaths.NONE));
  }

  @Test
  void aRemovedFieldIsNoLongerStored() {
    JsonNode written = READ.deepCopy();
    ((ObjectNode) written.get("oidc")).remove("secret");

    assertEquals(
        json("{'provider':'google','oidc':{'id':'client'}}"),
        StoredSettingChanges.of(STORED, READ, written, PatchedPaths.NONE));
  }

  /** The generated class fills the default back in; a removed field still leaves the row. */
  @Test
  void aRemovedFieldIsLeftOutEvenWhenItsDefaultIsFilledBackIn() {
    JsonNode stored = json("{'provider':'google','useNonce':'false'}");
    JsonNode read = json("{'provider':'google','useNonce':'false'}");
    JsonNode written = json("{'provider':'google','useNonce':'true'}");

    assertEquals(
        json("{'provider':'google'}"),
        StoredSettingChanges.of(
            stored, read, written, new PatchedPaths(Set.of(), Set.of("/useNonce"))));
  }

  /** A replaced object holds the default the class filled back in for a field removed after. */
  @Test
  void aFieldRemovedInsideAReplacedObjectIsLeftOut() {
    JsonNode written = READ.deepCopy();

    assertEquals(
        json("{'provider':'google','oidc':{'id':'client','secret':'s'}}"),
        StoredSettingChanges.of(
            STORED,
            READ,
            written,
            new PatchedPaths(Set.of("/oidc"), Set.of("/oidc/tokenValidity"))));
  }

  @Test
  void aStoredValueAtItsDefaultStaysStored() {
    JsonNode stored = json("{'provider':'google','useNonce':'true'}");
    JsonNode read = json("{'provider':'google','useNonce':'true','adminEmails':[]}");

    assertEquals(stored, StoredSettingChanges.of(stored, read, read, PatchedPaths.NONE));
  }

  private static JsonNode json(String singleQuoted) {
    return JsonUtils.readTree(singleQuoted.replace('\'', '"'));
  }
}
