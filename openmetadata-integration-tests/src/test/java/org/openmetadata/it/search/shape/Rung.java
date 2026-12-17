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
 * One step of a shape ladder. Which factory a new rung uses decides which class runs it:
 *
 * <ul>
 *   <li>{@link #of}: {@code EntityShapeIT}, in the merge queue. Use it for a shape a real entity
 *       can have, up to the product's own limits (a 1 MB description, the 10k column limit), and
 *       for the smallest shape that crosses a mapping limit our mappings must absorb (custom
 *       properties past the total-fields limit). It must index OK, and stay well under a second.
 *   <li>{@link #scale}: {@code EntityShapeScaleIT}, on demand only ({@code -P scale-it}). Use it
 *       for a shape that measures where the engine stops: far past any real entity (tens of
 *       thousands of elements, many megabytes), or one whose expected outcome is a refusal or a
 *       degradation listed in {@link AcceptedLimits}.
 * </ul>
 *
 * <p>A new entity type needs only a profile in {@link EntityShapeRegistry}: both classes pick it
 * up.
 */
public record Rung(String label, int magnitude, boolean scale) {
  public static Rung of(final String label, final int magnitude) {
    return new Rung(label, magnitude, false);
  }

  public static Rung scale(final String label, final int magnitude) {
    return new Rung(label, magnitude, true);
  }
}
