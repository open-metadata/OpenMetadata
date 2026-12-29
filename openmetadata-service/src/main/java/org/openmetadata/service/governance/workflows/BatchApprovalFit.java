package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Optional;
import org.openmetadata.schema.governance.workflows.elements.WorkflowNodeDefinitionInterface;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Config__1;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.UserApprovalTaskDefinition;

/**
 * Whether an approval node can decide a whole batch in one batch approval task. A node that moves
 * an asset between lifecycle stages, offers custom transitions or expires on a timer decides one
 * entity at a time, so a periodic workflow holding one keeps running once per entity.
 */
final class BatchApprovalFit {
  private BatchApprovalFit() {}

  /** The configured feature a batch approval does not support, if the node has one. */
  static Optional<String> unsupportedFeature(WorkflowNodeDefinitionInterface node) {
    Config__1 config = configOf(node);
    String feature = null;
    if (config != null && config.getLifecycleMove() != null) {
      feature = "moves an asset between lifecycle stages";
    } else if (config != null && !nullOrEmpty(config.getTransitionMetadata())) {
      feature = "offers custom transitions";
    } else if (config != null && config.getExpiryTimer() != null) {
      feature = "expires on a timer";
    }
    return Optional.ofNullable(feature);
  }

  // Node definitions are deserialized into their generated type by subtype, so an approval node is
  // a UserApprovalTaskDefinition; anything else carries no approval configuration.
  private static Config__1 configOf(WorkflowNodeDefinitionInterface node) {
    return node instanceof UserApprovalTaskDefinition approval ? approval.getConfig() : null;
  }
}
