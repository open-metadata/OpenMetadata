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
import { EffectiveGlossaryTermProperty } from '../../../../generated/entity/data/glossaryTerm';
import GlossaryTermPropertyValueCell from './GlossaryTermPropertyValueCell';

jest.mock('../../../common/RichTextEditor/RichTextEditorPreviewerV1', () => ({
  __esModule: true,
  default: ({ markdown }: { markdown: string }) => (
    <div data-testid="markdown-preview">{markdown}</div>
  ),
}));

const entry = (
  property: Record<string, unknown>,
  values: string[],
  references?: Record<string, unknown>[]
) =>
  ({
    property: { name: 'p', datatype: 'string', ...property },
    values,
    references,
  } as unknown as Pick<
    EffectiveGlossaryTermProperty,
    'property' | 'values' | 'references'
  >);

describe('GlossaryTermPropertyValueCell', () => {
  it('flags a required property that stores no value', () => {
    render(
      <GlossaryTermPropertyValueCell entry={entry({ required: true }, [])} />
    );

    expect(
      screen.getByTestId('glossary-term-property-missing-p')
    ).toHaveTextContent('label.missing-required');
  });

  it('shows plain no-value text for an optional property with no value', () => {
    render(<GlossaryTermPropertyValueCell entry={entry({}, [])} />);

    expect(
      screen.getByTestId('glossary-term-property-value-p')
    ).toHaveTextContent('label.no-value');
    expect(
      screen.queryByTestId('glossary-term-property-missing-p')
    ).not.toBeInTheDocument();
  });

  it('renders markdown through the previewer', async () => {
    render(
      <GlossaryTermPropertyValueCell
        entry={entry({ datatype: 'markdown' }, ['# Title'])}
      />
    );

    expect(await screen.findByTestId('markdown-preview')).toHaveTextContent(
      '# Title'
    );
  });

  it('lists referenced entity names and marks a deleted one', () => {
    render(
      <GlossaryTermPropertyValueCell
        entry={entry(
          { datatype: 'entityReference' },
          ['a', 'b'],
          [
            { id: 'a', name: 'ana', displayName: 'Ana' },
            { id: 'b', name: 'bob', deleted: true },
          ]
        )}
      />
    );

    expect(
      screen.getByTestId('glossary-term-property-value-p')
    ).toHaveTextContent('Ana, label.deleted-entity');
  });
});
