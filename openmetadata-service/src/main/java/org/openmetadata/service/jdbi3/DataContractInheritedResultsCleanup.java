package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Removes the contracts validation stored on assets to hold their results once the parent contract
 * they inherited (a schema's or a Data Product's) is deleted or no longer Approved. Such a contract
 * holds nothing of its own, so without a parent it is an empty contract with stale results.
 * Validation creates it with a name, the asset and Draft only; one a user gave rules, terms, a
 * status, a description, a display name, owners or reviewers is kept.
 */
@Slf4j
public final class DataContractInheritedResultsCleanup {
  private static final int PAGE_SIZE = 100;
  private static final String SYSTEM_USER = "system";
  private static final String DATABASE_SCHEMA_PARAM = "databaseSchema";
  private static final String ASSET_FIELDS = "dataProducts";
  private static final String PEOPLE_FIELDS = "owners,reviewers";

  private DataContractInheritedResultsCleanup() {}

  /** Runs off the request thread: a schema or Data Product can govern many thousands of assets. */
  public static void removeInBackground(DataContract parentContract) {
    if (isParentType(parentContract.getEntity().getType())) {
      AsyncService.getInstance()
          .executeDatabaseTask(
              DatabaseOperation.DATA_CONTRACT_VALIDATION,
              parentContract.getFullyQualifiedName(),
              () -> removeResultsContractsUnder(parentContract.getEntity()));
    }
  }

  /**
   * Deletes {@code stored} when it only holds results and its asset no longer inherits a contract.
   *
   * @return whether it was deleted
   */
  public static boolean removeIfOrphaned(DataContract stored, EntityInterface<?> asset) {
    DataContractRepository repository = contractRepository();
    boolean isOrphaned =
        DataContractRepository.holdsOnlyResults(stored)
            && repository.findInheritableContract(asset).isEmpty()
            && holdsNothingAUserSet(stored);
    if (isOrphaned) {
      repository.delete(SYSTEM_USER, stored.getId(), false, true);
      LOG.info(
          "Deleted results contract {}: {} no longer inherits a contract",
          stored.getFullyQualifiedName(),
          asset.getFullyQualifiedName());
    }
    return isOrphaned;
  }

  // Owners and reviewers are relationships, not part of the stored JSON, so they are read here;
  // only
  // for the few contracts that already passed the checks above.
  private static boolean holdsNothingAUserSet(DataContract stored) {
    DataContract withPeople =
        Entity.getEntity(Entity.DATA_CONTRACT, stored.getId(), PEOPLE_FIELDS, Include.ALL);
    return nullOrEmpty(withPeople.getDescription())
        && nullOrEmpty(withPeople.getDisplayName())
        && nullOrEmpty(withPeople.getOwners())
        && nullOrEmpty(withPeople.getReviewers());
  }

  private static boolean isParentType(String entityType) {
    return Entity.DATABASE_SCHEMA.equals(entityType) || Entity.DATA_PRODUCT.equals(entityType);
  }

  private static void removeResultsContractsUnder(EntityReference parent) {
    Consumer<EntityInterface<?>> removeIfOrphaned =
        asset -> {
          DataContract stored = contractRepository().getEntityDataContractSafely(asset);
          if (stored != null) {
            removeIfOrphaned(stored, asset);
          }
        };
    if (Entity.DATABASE_SCHEMA.equals(parent.getType())) {
      forEachTableOf(parent, removeIfOrphaned);
    } else {
      forEachAssetOf(parent, removeIfOrphaned);
    }
  }

  private static void forEachTableOf(
      EntityReference schemaRef, Consumer<EntityInterface<?>> action) {
    TableRepository tables = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
    String schemaFqn =
        Entity.getEntityReferenceById(Entity.DATABASE_SCHEMA, schemaRef.getId(), Include.ALL)
            .getFullyQualifiedName();
    ListFilter filter =
        new ListFilter(Include.NON_DELETED).addQueryParam(DATABASE_SCHEMA_PARAM, schemaFqn);
    Fields fields = tables.getFields(ASSET_FIELDS);
    String after = null;
    do {
      ResultList<Table> page = tables.listAfterKeyset(filter, PAGE_SIZE, after, 0, false, fields);
      page.getData().forEach(action);
      after = page.getPaging() == null ? null : page.getPaging().getAfter();
    } while (after != null);
  }

  // Package-private for testing.
  static void forEachAssetOf(EntityReference dataProductRef, Consumer<EntityInterface<?>> action) {
    DataProductRepository dataProducts =
        (DataProductRepository) Entity.getEntityRepository(Entity.DATA_PRODUCT);
    int offset = 0;
    int total = 0;
    while (true) {
      ResultList<EntityReference> result =
          dataProducts.getDataProductAssets(dataProductRef.getId(), PAGE_SIZE, offset);
      List<EntityReference> page = result.getData();
      int pageTotal = result.getPaging() != null ? result.getPaging().getTotal() : 0;
      if (pageTotal > 0) {
        total = pageTotal;
      }
      if (nullOrEmpty(page)) {
        if (offset < total) {
          LOG.warn(
              "Data Product {}: stopped paging at offset {} of {} assets; "
                  + "search returned an empty page before the total was consumed",
              dataProductRef.getFullyQualifiedName(),
              offset,
              total);
        }
        break;
      }
      page.stream().map(DataContractInheritedResultsCleanup::loadAsset).forEach(action);
      offset += PAGE_SIZE;
      if (offset >= total) {
        break;
      }
    }
  }

  private static EntityInterface<?> loadAsset(EntityReference ref) {
    return Entity.getEntity(ref.getType(), ref.getId(), ASSET_FIELDS, Include.NON_DELETED);
  }

  private static DataContractRepository contractRepository() {
    return (DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT);
  }
}
