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
import { fireEvent, render, screen } from '@testing-library/react';
import { ImpactGroup } from '../../../generated/api/lineage/lineageQuery';
import { ImpactView, type ImpactAnswer } from './ImpactAnalysis.types';
import { DEFAULT_IMPACT_OPTIONS } from './ImpactAnalysis.utils';
import ImpactSummary from './ImpactSummary';

const onChange = jest.fn();
const renderSummary = (
  answer: Partial<ImpactAnswer>,
  options = DEFAULT_IMPACT_OPTIONS
) =>
  render(
    <ImpactSummary
      answer={{ data: [], total: 0, ...answer }}
      options={options}
      onChange={onChange}
    />
  );

describe('ImpactSummary', () => {
  it('shows the total and the results that occur', () => {
    renderSummary({ total: 1200, results: { affected: 1200 } });

    expect(screen.getByTestId('impact-total-assets')).toHaveTextContent(
      '1,200'
    );
    expect(screen.getByTestId('impact-total-affected')).toBeInTheDocument();
    expect(
      screen.queryByTestId('impact-total-noRecordedUse')
    ).not.toBeInTheDocument();
  });

  it('says nothing is missing by showing no notice', () => {
    renderSummary({ total: 3 });

    expect(screen.queryByTestId('impact-notices')).not.toBeInTheDocument();
  });

  it.each([
    [{ truncatedBy: 'nodes' }, 'message.impact-cut-short'],
    [{ hiddenAssets: 2 }, 'message.impact-hidden-assets'],
    [{ unmappedEdges: 5 }, 'message.impact-unmapped-edges'],
  ])('says what is missing for %j', (answer, notice) => {
    renderSummary(answer);

    expect(screen.getByTestId('impact-notices')).toHaveTextContent(notice);
  });

  it('says when the graph does not hold every asset', () => {
    renderSummary(
      { total: 201 },
      { ...DEFAULT_IMPACT_OPTIONS, view: ImpactView.Graph }
    );

    expect(screen.getByTestId('impact-notices')).toHaveTextContent(
      'message.impact-graph-limit'
    );
  });

  it('narrows the rows to a group that is chosen', () => {
    renderSummary(
      {
        groups: [
          {
            by: ImpactGroup.Owner,
            field: 'ownerDisplayName',
            values: [{ value: 'ana', label: 'Ana', assets: 4 }],
          },
        ],
      },
      { ...DEFAULT_IMPACT_OPTIONS, groupBy: ImpactGroup.Owner }
    );
    fireEvent.click(screen.getByTestId('impact-group-ana'));

    expect(onChange).toHaveBeenCalledWith({
      group: { field: 'ownerDisplayName', value: 'ana', label: 'Ana' },
    });
  });
});
