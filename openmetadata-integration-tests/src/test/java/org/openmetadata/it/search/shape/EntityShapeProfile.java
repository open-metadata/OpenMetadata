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

import org.openmetadata.schema.EntityInterface;

/** One indexed entity type, as {@code EntityShapeIT} writes it to the search engine. */
public interface EntityShapeProfile {
  String entityType();

  /** An instance with each of the type's own fields set once: one element per collection. */
  EntityInterface<?> everyField(ShapeContext ctx);
}
