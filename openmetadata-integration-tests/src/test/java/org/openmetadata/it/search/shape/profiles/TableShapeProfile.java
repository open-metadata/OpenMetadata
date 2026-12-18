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
package org.openmetadata.it.search.shape.profiles;

import java.util.List;
import org.openmetadata.it.search.shape.EntityShapeProfile;
import org.openmetadata.it.search.shape.ShapeContext;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.service.Entity;

public final class TableShapeProfile implements EntityShapeProfile {

  @Override
  public String entityType() {
    return Entity.TABLE;
  }

  @Override
  public EntityInterface<?> everyField(final ShapeContext ctx) {
    final Column leaf = new Column().withName("leaf").withDataType(ColumnDataType.STRING);
    return new Table()
        .withId(ctx.id())
        .withName("table")
        .withFullyQualifiedName("shapeCanary.db.schema." + ctx.unique("table"))
        .withColumns(
            List.of(
                new Column().withName("c0").withDataType(ColumnDataType.STRING),
                new Column()
                    .withName("s0")
                    .withDataType(ColumnDataType.STRUCT)
                    .withChildren(List.of(leaf))));
  }
}
