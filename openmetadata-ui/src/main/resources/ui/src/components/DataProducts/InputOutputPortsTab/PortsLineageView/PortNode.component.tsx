/*
 *  Copyright 2025 Collate.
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

import { memo, MouseEvent, useCallback } from 'react';
import { Handle, Position } from 'reactflow';
import '../../../Entity/EntityLineage/custom-node.less';
import { LINEAGE_NODE_DARK_CLASS } from '../../../Entity/EntityLineage/CustomNode.utils';
import LineageNodeLabelV1 from '../../../Entity/EntityLineage/LineageNodeLabelV1';
import { PortNodeProps } from './PortsLineageView.types';

const PortNode = memo(({ data, id }: PortNodeProps) => {
  const { port, isInputPort, handleId, onPortClick } = data;
  const { entityType: _, ...portWithoutEntityType } = port;

  // The name is a real button so a keyboard user can open the preview; the
  // canvas's onNodeClick covers mouse clicks on the rest of the node.
  const handleNameClick = useCallback(
    (event: MouseEvent<HTMLButtonElement>) => {
      event.stopPropagation();
      onPortClick?.(port);
    },
    [onPortClick, port]
  );

  return (
    <div
      className={`lineage-node ${LINEAGE_NODE_DARK_CLASS}`}
      data-testid={`port-node-${port.fullyQualifiedName}`}>
      {isInputPort && (
        <Handle
          className="lineage-node-handle"
          id={handleId}
          position={Position.Right}
          type="source"
        />
      )}
      {!isInputPort && (
        <Handle
          className="lineage-node-handle"
          id={handleId}
          position={Position.Left}
          type="target"
        />
      )}

      <div className="lineage-node-content">
        <div className="label-container">
          <LineageNodeLabelV1
            node={{ ...portWithoutEntityType, id, type: port.entityType ?? '' }}
            onEntityClick={onPortClick ? handleNameClick : undefined}
          />
        </div>
      </div>
    </div>
  );
});

PortNode.displayName = 'PortNode';

export default PortNode;
