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
import { render } from '@testing-library/react';
import { ReactFlowProvider } from 'reactflow';
import LoadMoreNode from './LoadMoreNode';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: { count?: number }) =>
      options?.count === undefined ? key : `${key}:${options.count}`,
  }),
}));

const renderNode = (paginationData?: { childrenLength?: number }) =>
  render(
    <ReactFlowProvider>
      <LoadMoreNode
        data={{ node: { name: 'load_more', pagination_data: paginationData } }}
        dragging={false}
        id=""
        isConnectable={false}
        selected={false}
        type="load-more"
        xPos={0}
        yPos={0}
        zIndex={0}
      />
    </ReactFlowProvider>
  );

describe('LoadMoreNode', () => {
  it('says how many children are still to load', () => {
    const { getByText } = renderNode({ childrenLength: 1427 });

    expect(getByText('label.load-more-count:1427')).toBeInTheDocument();
  });

  it('falls back to a plain label without a remaining count', () => {
    const { getByText } = renderNode();

    expect(getByText('label.load-more')).toBeInTheDocument();
  });
});
