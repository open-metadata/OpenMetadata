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

import { act, render, waitFor } from '@testing-library/react';
import { MouseEvent } from 'react';
import { Node, NodeMouseHandler } from 'reactflow';
import { DataProduct } from '../../../../generated/entity/domains/dataProduct';
import { SearchedDataProps } from '../../../SearchedData/SearchedData.interface';
import PortsLineageView from './PortsLineageView.component';

// React Flow's real canvas can't measure itself in jsdom, so the default
// <ReactFlow> export is swapped for a recorder of the props PortsLineageView
// gives it. `useReactFlow` is stubbed so the component renders without a
// provider.
let mockCapturedNodes: Node[] = [];
let mockCapturedOnNodeClick: NodeMouseHandler | undefined;

jest.mock('reactflow', () => ({
  ...jest.requireActual('reactflow'),
  __esModule: true,
  useReactFlow: () => ({ fitView: jest.fn(), zoomTo: jest.fn() }),
  default: ({
    nodes,
    onNodeClick,
  }: {
    nodes: Node[];
    onNodeClick?: NodeMouseHandler;
  }) => {
    mockCapturedNodes = nodes;
    mockCapturedOnNodeClick = onNodeClick;

    return null;
  },
}));

const dataProduct = {
  id: 'dp-uuid-1',
  name: 'myDataProduct',
  fullyQualifiedName: 'domain.myDataProduct',
} as DataProduct;

const inputPort = {
  id: 'uuid-input-1',
  name: 'consumerTable',
  fullyQualifiedName: 'domain.myDataProduct.consumerTable',
  entityType: 'table',
};

const outputPort = {
  id: 'uuid-output-1',
  name: 'supplierTable',
  fullyQualifiedName: 'domain.myDataProduct.supplierTable',
  entityType: 'table',
};

const inputPortsData = [
  { _id: inputPort.id, _index: 'dataAsset', _source: inputPort },
] as unknown as SearchedDataProps['data'];

const outputPortsData = [
  { _id: outputPort.id, _index: 'dataAsset', _source: outputPort },
] as unknown as SearchedDataProps['data'];

describe('PortsLineageView node click', () => {
  const onPortClick = jest.fn();

  const clickNode = (id: string) => {
    const node = mockCapturedNodes.find((n) => n.id === id) as Node;
    act(() => {
      mockCapturedOnNodeClick?.({} as MouseEvent, node);
    });
  };

  beforeEach(async () => {
    mockCapturedNodes = [];
    mockCapturedOnNodeClick = undefined;
    onPortClick.mockClear();
    render(
      <PortsLineageView
        assetCount={2}
        dataProduct={dataProduct}
        inputPortsData={inputPortsData}
        outputPortsData={outputPortsData}
        onPortClick={onPortClick}
      />
    );
    await waitFor(() => expect(mockCapturedNodes).toHaveLength(3));
  });

  it('hands the clicked input port to onPortClick', () => {
    expect(mockCapturedOnNodeClick).toBeDefined();

    clickNode(`input-${inputPort.fullyQualifiedName}`);

    expect(onPortClick).toHaveBeenCalledTimes(1);
    expect(onPortClick).toHaveBeenCalledWith(inputPort);
  });

  it('hands the clicked output port to onPortClick', () => {
    clickNode(`output-${outputPort.fullyQualifiedName}`);

    expect(onPortClick).toHaveBeenCalledTimes(1);
    expect(onPortClick).toHaveBeenCalledWith(outputPort);
  });

  it('ignores clicks on the center data product node', () => {
    clickNode('data-product-center');

    expect(onPortClick).not.toHaveBeenCalled();
  });
});
