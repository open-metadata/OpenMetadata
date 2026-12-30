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
import { render, screen } from '@testing-library/react';
import { ArchitectureLayerTag } from './ArchitectureLayerTag.component';

describe('ArchitectureLayerTag', () => {
  it('shows the layer name with an accessible label', () => {
    render(
      <ArchitectureLayerTag
        match={{
          layer: { name: 'silver', color: '#c0c0c0', fqnPatterns: ['*'] },
          index: 1,
        }}
      />
    );

    expect(screen.getByTestId('architecture-layer-tag')).toHaveAttribute(
      'aria-label',
      'label.architecture-layer: silver'
    );
    expect(screen.getByText('silver')).toBeInTheDocument();
  });

  it('renders nothing for a node without a layer', () => {
    const { container } = render(<ArchitectureLayerTag />);

    expect(container).toBeEmptyDOMElement();
  });
});
