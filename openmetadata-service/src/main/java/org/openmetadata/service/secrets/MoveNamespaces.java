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

/**
 * The namespace a run moves secrets from and the one it moves them to, as the prefixes stored
 * references begin with. One can be nested in the other (`/om/prod/` and `/om/`), so a name
 * belongs to the longer prefix it starts with.
 */
record MoveNamespaces(String oldPrefix, String currentPrefix) {

  enum Side {
    OLD,
    CURRENT,
    OTHER
  }

  /** The side a canonical secret name is on. */
  Side sideOf(String name) {
    boolean inOld = name.startsWith(oldPrefix);
    boolean inCurrent = name.startsWith(currentPrefix);
    Side side;
    if (inOld && inCurrent) {
      side = oldPrefix.length() > currentPrefix.length() ? Side.OLD : Side.CURRENT;
    } else if (inOld) {
      side = Side.OLD;
    } else {
      side = inCurrent ? Side.CURRENT : Side.OTHER;
    }
    return side;
  }

  /**
   * Whether a recorded move goes the way this run does. A move recorded by a run in another
   * direction, such as an earlier move back the other way, must not steer this one.
   */
  boolean isForward(String canonicalFrom, String canonicalTo) {
    return sideOf(canonicalFrom) == Side.OLD && sideOf(canonicalTo) == Side.CURRENT;
  }
}
