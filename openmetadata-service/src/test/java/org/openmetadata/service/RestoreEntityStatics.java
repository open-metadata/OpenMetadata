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

package org.openmetadata.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRelationshipRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.capability.EntityIndexCapability;
import org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry;
import org.openmetadata.service.security.Authorizer;

/**
 * Puts the statics of {@link Entity} back after each test. The tests of one JVM share them, so a
 * repository a test registers would answer the tests after it, while {@link Entity#cleanup()} alone
 * would take away what the tests before it left registered.
 */
public final class RestoreEntityStatics implements BeforeEachCallback, AfterEachCallback {
  private static final Namespace NAMESPACE = Namespace.create(RestoreEntityStatics.class);

  @Override
  public void beforeEach(final ExtensionContext context) {
    context.getStore(NAMESPACE).put(Statics.class, Statics.current());
  }

  @Override
  public void afterEach(final ExtensionContext context) {
    context.getStore(NAMESPACE).remove(Statics.class, Statics.class).restore();
  }

  private record Statics(
      CollectionDAO collectionDAO,
      JobDAO jobDAO,
      SearchRepository searchRepository,
      EntityRelationshipRepository entityRelationshipRepository,
      Authorizer authorizer,
      Map<String, EntityRepository<?>> repositories,
      Collection<EntityIndexCapability> capabilities) {

    static Statics current() {
      return new Statics(
          Entity.getCollectionDAO(),
          Entity.getJobDAO(),
          Entity.getSearchRepository(),
          Entity.getEntityRelationshipRepository(),
          Entity.getAuthorizer(),
          Entity.getEntityList().stream()
              .filter(type -> Entity.hasEntityRepository(type) && !Entity.isTimeSeriesEntity(type))
              .collect(Collectors.toMap(Function.identity(), Entity::getEntityRepository)),
          List.copyOf(EntityIndexCapabilityRegistry.all()));
    }

    void restore() {
      Entity.cleanup();
      repositories.forEach(Statics::register);
      capabilities.forEach(EntityIndexCapabilityRegistry::register);
      Entity.setCollectionDAO(collectionDAO);
      Entity.setJobDAO(jobDAO);
      Entity.setSearchRepository(searchRepository);
      Entity.setEntityRelationshipRepository(entityRelationshipRepository);
      Entity.setAuthorizer(authorizer);
    }

    @SuppressWarnings("unchecked")
    private static <T extends EntityInterface<?>> void register(
        final String type, final EntityRepository<?> repository) {
      Entity.registerEntity(
          (Class<T>) Entity.getEntityClassFromType(type), type, (EntityRepository<T>) repository);
    }
  }
}
