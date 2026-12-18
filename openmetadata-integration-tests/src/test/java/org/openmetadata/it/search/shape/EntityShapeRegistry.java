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

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.it.search.shape.profiles.ApiCollectionShapeProfile;
import org.openmetadata.it.search.shape.profiles.ApiEndpointShapeProfile;
import org.openmetadata.it.search.shape.profiles.ChartShapeProfile;
import org.openmetadata.it.search.shape.profiles.ContainerShapeProfile;
import org.openmetadata.it.search.shape.profiles.DashboardDataModelShapeProfile;
import org.openmetadata.it.search.shape.profiles.DashboardShapeProfile;
import org.openmetadata.it.search.shape.profiles.DataProductShapeProfile;
import org.openmetadata.it.search.shape.profiles.DatabaseSchemaShapeProfile;
import org.openmetadata.it.search.shape.profiles.DatabaseShapeProfile;
import org.openmetadata.it.search.shape.profiles.DomainShapeProfile;
import org.openmetadata.it.search.shape.profiles.GlossaryShapeProfile;
import org.openmetadata.it.search.shape.profiles.GlossaryTermShapeProfile;
import org.openmetadata.it.search.shape.profiles.MetricShapeProfile;
import org.openmetadata.it.search.shape.profiles.MlModelShapeProfile;
import org.openmetadata.it.search.shape.profiles.PipelineShapeProfile;
import org.openmetadata.it.search.shape.profiles.QueryShapeProfile;
import org.openmetadata.it.search.shape.profiles.SearchIndexShapeProfile;
import org.openmetadata.it.search.shape.profiles.StoredProcedureShapeProfile;
import org.openmetadata.it.search.shape.profiles.TableShapeProfile;
import org.openmetadata.it.search.shape.profiles.TopicShapeProfile;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;

/**
 * The entity types {@code EntityShapeIT} indexes, and the fields every entity type shares. A new
 * entity type gets a profile here; a new shared field gets a line in {@link #everyFieldOnce}.
 */
public final class EntityShapeRegistry {
  private final List<EntityShapeProfile> profiles =
      List.of(
          new TableShapeProfile(),
          new ContainerShapeProfile(),
          new DashboardShapeProfile(),
          new TopicShapeProfile(),
          new GlossaryTermShapeProfile(),
          new QueryShapeProfile(),
          new StoredProcedureShapeProfile(),
          new MetricShapeProfile(),
          new DashboardDataModelShapeProfile(),
          new PipelineShapeProfile(),
          new MlModelShapeProfile(),
          new SearchIndexShapeProfile(),
          new ApiEndpointShapeProfile(),
          new DatabaseShapeProfile(),
          new DatabaseSchemaShapeProfile(),
          new ChartShapeProfile(),
          new DataProductShapeProfile(),
          new DomainShapeProfile(),
          new GlossaryShapeProfile(),
          new ApiCollectionShapeProfile());

  public List<EntityShapeProfile> profiles() {
    return profiles;
  }

  /** The profile's entity with every shared field also set once. */
  public static EntityInterface<?> everyFieldOnce(final EntityShapeProfile profile) {
    final EntityInterface<?> entity = profile.everyField(new ShapeContext());
    entity.setDescription("description");
    entity.setDisplayName("display name");
    entity.setTags(
        List.of(
            new TagLabel()
                .withTagFQN("ShapeCanary.tag")
                .withName("tag")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)));
    entity.setOwners(List.of(user("owner")));
    entity.setFollowers(List.of(user("follower")));
    if (carriesCustomProperties(entity)) {
      entity.setExtension(Map.of("prop", "value"));
    }
    return entity;
  }

  private static EntityReference user(final String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType("user").withName(name);
  }

  /**
   * Only types whose generated class overrides {@link EntityInterface#getExtension()} put custom
   * properties into their search document; for the rest {@code setExtension} is a no-op default.
   */
  private static boolean carriesCustomProperties(final EntityInterface<?> entity) {
    boolean carries;
    try {
      carries =
          entity.getClass().getMethod("getExtension").getDeclaringClass() != EntityInterface.class;
    } catch (final NoSuchMethodException impossible) {
      carries = false;
    }
    return carries;
  }
}
