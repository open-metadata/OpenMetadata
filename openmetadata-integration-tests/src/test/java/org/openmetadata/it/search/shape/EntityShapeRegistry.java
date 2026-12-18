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

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.it.search.shape.mutations.CustomPropertiesBreadthMutation;
import org.openmetadata.it.search.shape.mutations.DescriptionSizeMutation;
import org.openmetadata.it.search.shape.mutations.FollowersCountMutation;
import org.openmetadata.it.search.shape.mutations.KeywordIgnoreAboveMutation;
import org.openmetadata.it.search.shape.mutations.OwnersCountMutation;
import org.openmetadata.it.search.shape.mutations.TagsCountMutation;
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

public final class EntityShapeRegistry {
  private static final Rung ONCE = Rung.of("1", 1);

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

  private final List<ShapeMutation> sharedMutations =
      List.of(
          new DescriptionSizeMutation(),
          new TagsCountMutation(),
          new OwnersCountMutation(),
          new FollowersCountMutation(),
          new CustomPropertiesBreadthMutation(),
          new KeywordIgnoreAboveMutation());

  /**
   * The merge-queue cases ({@code EntityShapeIT}): for each entity type, one document with every
   * field set once, shared and entity-specific. A field added to a profile or a shared mutation lands
   * here automatically.
   */
  public List<PlannedCase> gatingCases() {
    final ShapeContext ctx = new ShapeContext();
    return profiles.stream().map(profile -> everyFieldOnce(ctx, profile)).toList();
  }

  /**
   * The measurement cases ({@code EntityShapeScaleIT}): every ladder rung, that is every count or size
   * above one and every shape that crosses an engine limit.
   */
  public List<PlannedCase> scaleCases() {
    final List<PlannedCase> cases = new ArrayList<>();
    final ShapeContext ctx = new ShapeContext();
    for (final EntityShapeProfile profile : profiles) {
      addSharedCases(cases, ctx, profile);
      cases.addAll(profile.entityCases(ctx).build());
    }
    return List.copyOf(cases);
  }

  private PlannedCase everyFieldOnce(final ShapeContext ctx, final EntityShapeProfile profile) {
    final List<ShapeMutation> shared =
        sharedMutations.stream().filter(m -> m.appliesTo(profile.minimal(ctx))).toList();
    final EntityCases own = profile.entityCases(ctx);
    // No search probe: which fields the mapping declares is read from the files by
    // EntityIndexMappingRulesTest; this case proves the engine accepts and returns the document.
    return new PlannedCase(
        profile.entityType(),
        "everyFieldOnce",
        ONCE,
        () -> own.applyEach(applyAll(shared, profile.minimal(ctx)), ONCE),
        null);
  }

  private static EntityInterface<?> applyAll(
      final List<ShapeMutation> mutations, final EntityInterface<?> entity) {
    EntityInterface<?> result = entity;
    for (final ShapeMutation mutation : mutations) {
      result = mutation.apply(result, ONCE);
    }
    return result;
  }

  private void addSharedCases(
      final List<PlannedCase> cases, final ShapeContext ctx, final EntityShapeProfile profile) {
    for (final ShapeMutation mutation : sharedMutations) {
      if (mutation.appliesTo(profile.minimal(ctx))) {
        addLadder(cases, ctx, profile, mutation);
      }
    }
  }

  private void addLadder(
      final List<PlannedCase> cases,
      final ShapeContext ctx,
      final EntityShapeProfile profile,
      final ShapeMutation mutation) {
    for (final Rung rung : mutation.ladder()) {
      cases.add(
          new PlannedCase(
              profile.entityType(),
              mutation.dimension(),
              rung,
              () -> mutation.apply(profile.minimal(ctx), rung),
              mutation.probe(rung)));
    }
  }
}
