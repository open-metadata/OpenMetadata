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

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PatchedPathsTest {

  @Test
  void replacesAreSetAndRemovesAreRemoved() {
    assertEquals(
        new PatchedPaths(Set.of("/a"), Set.of("/b")),
        PatchedPaths.of(
            patch(
                "[{'op':'replace','path':'/a','value':1},{'op':'remove','path':'/b'},"
                    + "{'op':'add','path':'/c','value':2},{'op':'test','path':'/a','value':1}]")));
  }

  @Test
  void aLaterWriteUndoesAnEarlierRemoval() {
    assertEquals(
        new PatchedPaths(Set.of(), Set.of()),
        PatchedPaths.of(
            patch("[{'op':'remove','path':'/a'},{'op':'add','path':'/a','value':{'x':1}}]")));
  }

  @Test
  void aLaterRemovalUndoesAnEarlierReplace() {
    assertEquals(
        new PatchedPaths(Set.of(), Set.of("/a")),
        PatchedPaths.of(
            patch("[{'op':'replace','path':'/a/x','value':1},{'op':'remove','path':'/a'}]")));
  }

  @Test
  void aRemovalInsideAReplacedObjectKeepsBoth() {
    assertEquals(
        new PatchedPaths(Set.of("/a"), Set.of("/a/x")),
        PatchedPaths.of(
            patch("[{'op':'replace','path':'/a','value':{'x':1}},{'op':'remove','path':'/a/x'}]")));
  }

  @Test
  void aMoveRemovesItsSource() {
    assertEquals(
        new PatchedPaths(Set.of(), Set.of("/a")),
        PatchedPaths.of(patch("[{'op':'move','from':'/a','path':'/b'}]")));
  }

  @Test
  void pointersUnderARootBecomeRelativeToIt() {
    assertEquals(
        new PatchedPaths(Set.of("/x"), Set.of("/y")),
        new PatchedPaths(Set.of("/root/x", "/other/z"), Set.of("/root/y")).under("/root"));
  }

  private static JsonPatch patch(String singleQuoted) {
    return Json.createPatch(
        Json.createReader(new StringReader(singleQuoted.replace('\'', '"'))).readArray());
  }
}
