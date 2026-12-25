/*
 *  Copyright 2026 Collate.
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
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import ReactFlow, { Background, Controls, type NodeTypes } from 'reactflow';
import type { EntityReference } from '../../../generated/type/entityReference';
import Loader from '../../common/Loader/Loader';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import type {
  ImpactAnswer,
  ImpactOptions,
  ImpactRow,
} from './ImpactAnalysis.types';
import { getImpactDrawing, type ImpactNodeData } from './ImpactGraph.utils';
import ImpactNode from './ImpactNode';

const NODE_TYPES: NodeTypes = { impact: ImpactNode };
const NOTHING_YET: ImpactAnswer = { data: [], total: 0 };

interface ImpactGraphProps {
  /** Not set while it is on its way. */
  answer?: ImpactAnswer;
  root: EntityReference;
  options: ImpactOptions;
  onExplain: (row: ImpactRow) => void;
}

/** The same answer as the table, drawn. Selecting an asset explains why it is here. */
const ImpactGraph = ({
  answer,
  root,
  options,
  onExplain,
}: ImpactGraphProps) => {
  const { t } = useTranslation();
  const { nodes, edges } = useMemo(
    () =>
      getImpactDrawing(answer ?? NOTHING_YET, root, {
        direction: options.direction,
        byColumn: options.level === EImpactLevel.ColumnLevel,
      }),
    [answer, root, options.direction, options.level]
  );

  if (!answer) {
    return <Loader />;
  }

  return (
    <section
      aria-label={t('label.graph')}
      className="tw:h-150 tw:rounded-xl tw:border tw:border-secondary"
      data-testid="impact-graph">
      <ReactFlow
        fitView
        onlyRenderVisibleElements
        edges={edges}
        elementsSelectable={false}
        key={`${options.direction}-${options.level}-${answer.total}`}
        maxZoom={1.5}
        minZoom={0.05}
        nodeTypes={NODE_TYPES}
        nodes={nodes}
        nodesConnectable={false}
        nodesDraggable={false}
        onNodeClick={(_, { data }: { data: ImpactNodeData }) =>
          data.row && onExplain(data.row)
        }>
        <Background />
        <Controls showInteractive={false} />
      </ReactFlow>
    </section>
  );
};

export default ImpactGraph;
