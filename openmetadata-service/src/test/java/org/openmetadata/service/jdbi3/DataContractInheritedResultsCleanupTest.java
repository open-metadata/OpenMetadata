package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;

/**
 * Unit tests for the data-product asset pagination in {@link DataContractInheritedResultsCleanup}.
 * The loop pages a data product's assets through the Elasticsearch-backed search; these tests drive
 * the {@code forEachAssetOf} method with mocked repositories to verify the loop is bounded by the
 * search total and that truncation (an empty page before the total is consumed) is detected.
 */
class DataContractInheritedResultsCleanupTest {

  private static final int PAGE_SIZE = 100;

  @Test
  void forEachAssetOfPagesThroughAllAssetsUsingTheSearchTotal() {
    UUID productId = UUID.randomUUID();
    EntityReference productRef = dataProductRef(productId);
    DataProductRepository dataProducts = mock(DataProductRepository.class);

    // 3 pages: 100 + 100 + 50 = 250 assets, total = 250
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(0)))
        .thenReturn(entityRefsPage(0, 100, 250));
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(100)))
        .thenReturn(entityRefsPage(100, 100, 250));
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(200)))
        .thenReturn(entityRefsPage(200, 50, 250));

    List<EntityInterface<?>> processed = new ArrayList<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubEntityLookups(entities, dataProducts);

      DataContractInheritedResultsCleanup.forEachAssetOf(productRef, processed::add);
    }

    assertEquals(250, processed.size());
    verify(dataProducts).getDataProductAssets(productId, PAGE_SIZE, 0);
    verify(dataProducts).getDataProductAssets(productId, PAGE_SIZE, 100);
    verify(dataProducts).getDataProductAssets(productId, PAGE_SIZE, 200);
  }

  /**
   * A short page (e.g. some hits failed to map to EntityReference) must NOT stop the loop when the
   * total says there are more assets. The old code stopped because size() != PAGE_SIZE.
   */
  @Test
  void forEachAssetOfContinuesAfterAShortPageWhenTotalSaysThereIsMore() {
    UUID productId = UUID.randomUUID();
    EntityReference productRef = dataProductRef(productId);
    DataProductRepository dataProducts = mock(DataProductRepository.class);

    // Page 1: only 80 of 100 hits mapped, but total = 250
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(0)))
        .thenReturn(entityRefsPage(0, 80, 250));
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(100)))
        .thenReturn(entityRefsPage(100, 100, 250));
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(200)))
        .thenReturn(entityRefsPage(200, 50, 250));

    List<EntityInterface<?>> processed = new ArrayList<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubEntityLookups(entities, dataProducts);

      DataContractInheritedResultsCleanup.forEachAssetOf(productRef, processed::add);
    }

    // 80 + 100 + 50 = 230 assets processed (20 unmappable, but all pages covered)
    assertEquals(230, processed.size());
    verify(dataProducts).getDataProductAssets(productId, PAGE_SIZE, 100);
    verify(dataProducts).getDataProductAssets(productId, PAGE_SIZE, 200);
  }

  /**
   * An empty page before the total is consumed (search error or max_result_window rejection) must
   * stop the loop — but all assets seen so far are still processed. The old code silently stopped;
   * the fixed code also logs a warning.
   */
  @Test
  void forEachAssetOfStopsWhenAnEmptyPageArrivesBeforeTheTotalIsConsumed() {
    UUID productId = UUID.randomUUID();
    EntityReference productRef = dataProductRef(productId);
    DataProductRepository dataProducts = mock(DataProductRepository.class);

    // Page 1: 100 assets, total = 250
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(0)))
        .thenReturn(entityRefsPage(0, 100, 250));
    // Page 2 fails (search error/max_result_window): empty fallback with total 0
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(100)))
        .thenReturn(emptyPage());

    List<EntityInterface<?>> processed = new ArrayList<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubEntityLookups(entities, dataProducts);

      DataContractInheritedResultsCleanup.forEachAssetOf(productRef, processed::add);
    }

    // Only the first page's 100 assets were processed before the empty page stopped the loop
    assertEquals(100, processed.size());
    // The third page (offset=200) should never have been requested
    verify(dataProducts, never()).getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(200));
  }

  @Test
  void forEachAssetOfStopsImmediatelyWhenTotalIsZero() {
    UUID productId = UUID.randomUUID();
    EntityReference productRef = dataProductRef(productId);
    DataProductRepository dataProducts = mock(DataProductRepository.class);

    // No assets
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(0)))
        .thenReturn(emptyPage());

    List<EntityInterface<?>> processed = new ArrayList<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubEntityLookups(entities, dataProducts);

      DataContractInheritedResultsCleanup.forEachAssetOf(productRef, processed::add);
    }

    assertEquals(0, processed.size());
    verify(dataProducts).getDataProductAssets(productId, PAGE_SIZE, 0);
    verify(dataProducts, never()).getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(100));
  }

  @Test
  void forEachAssetOfProcessesASinglePageWhenTotalIsUnderOnePage() {
    UUID productId = UUID.randomUUID();
    EntityReference productRef = dataProductRef(productId);
    DataProductRepository dataProducts = mock(DataProductRepository.class);

    // 50 assets, total = 50
    when(dataProducts.getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(0)))
        .thenReturn(entityRefsPage(0, 50, 50));

    List<EntityInterface<?>> processed = new ArrayList<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubEntityLookups(entities, dataProducts);

      DataContractInheritedResultsCleanup.forEachAssetOf(productRef, processed::add);
    }

    assertEquals(50, processed.size());
    verify(dataProducts).getDataProductAssets(productId, PAGE_SIZE, 0);
    verify(dataProducts, never()).getDataProductAssets(eq(productId), eq(PAGE_SIZE), eq(100));
  }

  // --- helpers ---

  private static void stubEntityLookups(
      MockedStatic<Entity> entities, DataProductRepository dataProducts) {
    entities.when(() -> Entity.getEntityRepository(Entity.DATA_PRODUCT)).thenReturn(dataProducts);
    entities
        .when(() -> Entity.getEntity(any(), any(UUID.class), any(), any(Include.class)))
        .thenReturn(mock(EntityInterface.class));
  }

  private static EntityReference dataProductRef(UUID id) {
    return new EntityReference()
        .withId(id)
        .withType(Entity.DATA_PRODUCT)
        .withFullyQualifiedName("domain.product");
  }

  private static ResultList<EntityReference> entityRefsPage(int start, int count, int total) {
    List<EntityReference> refs = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      refs.add(
          new EntityReference()
              .withId(UUID.randomUUID())
              .withType(Entity.TABLE)
              .withFullyQualifiedName("db.schema.table_" + (start + i)));
    }
    return new ResultList<>(refs, null, null, total);
  }

  private static ResultList<EntityReference> emptyPage() {
    return new ResultList<>(new ArrayList<>(), null, null, 0);
  }
}
