/*
 *  Copyright 2024 Collate.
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
package org.openmetadata.it.search.shape;

/**
 * One step of a shape ladder. A {@code scale} rung measures where an engine limit sits (tens of
 * thousands of elements, documents of many megabytes): it runs in {@code EntityShapeScaleIT}, not in
 * the merge queue's {@code EntityShapeIT}.
 */
public record Rung(String label, int magnitude, boolean scale) {
  public static Rung of(final String label, final int magnitude) {
    return new Rung(label, magnitude, false);
  }

  public static Rung scale(final String label, final int magnitude) {
    return new Rung(label, magnitude, true);
  }
}
