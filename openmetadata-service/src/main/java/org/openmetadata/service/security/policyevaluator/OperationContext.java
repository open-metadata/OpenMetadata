package org.openmetadata.service.security.policyevaluator;

import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.NonNull;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.util.JsonPatchUtils;

/** OperationContext for Access Control Policy */
public class OperationContext {
  @Getter @NonNull private final String resource;
  private final List<MetadataOperation> requestedOperations;
  @Getter private final JsonPatch patch;
  private List<MetadataOperation> operations;

  public OperationContext(@NonNull String resource, MetadataOperation... operations) {
    this.resource = resource;
    this.requestedOperations = List.of(operations);
    this.patch = null;
  }

  public OperationContext(@NonNull String resource, @NonNull JsonPatch patch) {
    this.resource = resource;
    this.requestedOperations = List.of();
    this.patch = patch;
  }

  public List<MetadataOperation> getOperations(ResourceContextInterface resourceContext) {
    if (operations == null) {
      operations =
          new ArrayList<>(
              patch == null
                  ? requestedOperations
                  : JsonPatchUtils.getMetadataOperations(resourceContext, patch));
    }
    return operations;
  }

  // Grants drain the working list. PATCH operations also depend on the current resource.
  void resetOperations() {
    operations = null;
  }

  public static List<MetadataOperation> getAllOperations(MetadataOperation... exclude) {
    return getOperations("", exclude);
  }

  // Operations that EditAll covers though their names do not start with "Edit".
  private static final Set<MetadataOperation> EDIT_ALL_COVERED_BY_NAME_ONLY =
      Set.of(MetadataOperation.CREATE_PROPERTY, MetadataOperation.DELETE_PROPERTY);

  // Taking part in the review of an entity's text, without a right to change it.
  private static final Set<MetadataOperation> COLLABORATE_OPERATIONS =
      Set.of(
          MetadataOperation.COLLABORATE_ALL, MetadataOperation.COMMENT, MetadataOperation.SUGGEST);

  public static boolean isEditOperation(MetadataOperation operation) {
    return operation.value().startsWith("Edit")
        || EDIT_ALL_COVERED_BY_NAME_ONLY.contains(operation);
  }

  public static boolean isViewOperation(MetadataOperation operation) {
    return operation.value().startsWith("View");
  }

  /** The operation that grants or denies {@code operation} together with others of its kind. */
  public static Optional<MetadataOperation> groupOf(MetadataOperation operation) {
    MetadataOperation group = null;
    if (isEditOperation(operation)) {
      group = MetadataOperation.EDIT_ALL;
    } else if (isViewOperation(operation)) {
      group = MetadataOperation.VIEW_ALL;
    } else if (COLLABORATE_OPERATIONS.contains(operation)) {
      group = MetadataOperation.COLLABORATE_ALL;
    }
    return Optional.ofNullable(group);
  }

  /** Whether {@code operation} says nothing more once its group is among {@code operations}. */
  public static boolean isRedundant(
      MetadataOperation operation, Collection<MetadataOperation> operations) {
    return groupOf(operation)
        .filter(group -> group != operation && operations.contains(group))
        .isPresent();
  }

  public static List<MetadataOperation> getViewOperations(MetadataOperation... exclude) {
    return getOperations("View", exclude);
  }

  private static List<MetadataOperation> getOperations(
      String startsWith, MetadataOperation... exclude) {
    List<MetadataOperation> list = CommonUtil.listOf(MetadataOperation.values());
    return getOperations(list, startsWith, exclude);
  }

  public static List<MetadataOperation> getOperations(
      String entityType, String startsWith, MetadataOperation... exclude) {
    List<MetadataOperation> list =
        ResourceRegistry.getResourceDescriptor(entityType).getOperations();
    return getOperations(list, startsWith, exclude);
  }

  private static List<MetadataOperation> getOperations(
      List<MetadataOperation> list, String startsWith, MetadataOperation... exclude) {
    List<MetadataOperation> excludeList = CommonUtil.listOf(exclude);
    if (!excludeList.isEmpty()) {
      list.remove(
          MetadataOperation
              .ALL); // If any operation is excluded then 'All' operation is also excluded
    }

    for (MetadataOperation e : excludeList) {
      list.remove(e);
      groupOf(e).ifPresent(list::remove); // The group would bring the excluded one back
    }
    // Only include operation name that starts with given string filter out the others
    return list.stream()
        .filter(operation -> operation.value().startsWith(startsWith))
        .collect(Collectors.toList());
  }
}
