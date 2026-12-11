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
import { GlossaryTerm } from '../../../../generated/entity/data/glossaryTerm';
import GlossaryTermPropertyCounts from './GlossaryTermPropertyCounts';

const effective = (required: boolean, values: string[]) =>
  ({
    property: { name: `p${Math.random()}`, datatype: 'string', required },
    declaredBy: { id: 'g', type: 'glossary', name: 'G' },
    inherited: true,
    values,
  } as unknown as NonNullable<GlossaryTerm['effectiveProperties']>[number]);

describe('GlossaryTermPropertyCounts', () => {
  it('shows how many are set and how many required values are missing', () => {
    render(
      <GlossaryTermPropertyCounts
        effectiveProperties={[
          effective(false, ['x']),
          effective(true, []),
          effective(true, []),
        ]}
      />
    );

    expect(
      screen.getByTestId('glossary-term-property-counts')
    ).toHaveTextContent('label.count-set');
    expect(
      screen.getByTestId('glossary-term-property-missing-count')
    ).toHaveTextContent('label.count-missing');
  });

  it('omits the missing line when nothing required is missing', () => {
    render(
      <GlossaryTermPropertyCounts
        effectiveProperties={[effective(true, ['x'])]}
      />
    );

    expect(
      screen.queryByTestId('glossary-term-property-missing-count')
    ).not.toBeInTheDocument();
  });

  it('shows a placeholder when the term has no properties', () => {
    render(<GlossaryTermPropertyCounts effectiveProperties={[]} />);

    expect(
      screen.queryByTestId('glossary-term-property-counts')
    ).not.toBeInTheDocument();
  });
});
