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
import { useState } from 'react';
import { TagLabel } from '../../../generated/type/tagLabel';
import {
  ArchitectureLayerDraft,
  MAX_ARCHITECTURE_LAYERS,
  toLayerDrafts,
} from '../../../utils/Lineage/architectureLayerEditor.utils';
import ArchitectureLayersEditor from './ArchitectureLayersEditor';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, values?: Record<string, unknown>) =>
      values?.layer ? `${key}:${values.layer}` : key,
  }),
}));

// The real picker searches tags over the API; a button stands in for it.
jest.mock('../../common/TagSuggestion/TagSuggestion', () =>
  jest.fn(
    ({
      value,
      onChange,
    }: {
      value: TagLabel[];
      onChange: (tags: TagLabel[]) => void;
    }) => (
      <div data-testid="tag-suggestion">
        {value.map((tag) => tag.tagFQN).join(',')}
        <button
          onClick={() =>
            onChange([...value, { tagFQN: 'dbtTags.layer_raw' } as TagLabel])
          }>
          add-tag
        </button>
      </div>
    )
  )
);

let latest: ArchitectureLayerDraft[] = [];

const Harness = ({
  initial = [],
  showErrors = false,
}: {
  initial?: ArchitectureLayerDraft[];
  showErrors?: boolean;
}) => {
  const [value, setValue] = useState(initial);
  latest = value;

  return (
    <ArchitectureLayersEditor
      showErrors={showErrors}
      value={value}
      onChange={setValue}
    />
  );
};

const nameInput = (index: number) =>
  screen.getByTestId(`architecture-layer-${index}-name`);

const STORED = [
  { name: 'bronze', fqnPatterns: ['*.*.bronze.*'] },
  { name: 'silver', fqnPatterns: ['*.*.silver.*'] },
];

describe('ArchitectureLayersEditor', () => {
  it('adds a layer and edits its name and patterns', () => {
    render(<Harness />);

    fireEvent.click(screen.getByTestId('add-architecture-layer'));
    fireEvent.change(nameInput(0), { target: { value: 'bronze' } });
    const patterns = screen
      .getByTestId('architecture-layer-0-fqn-patterns')
      .querySelector('textarea') as HTMLTextAreaElement;
    fireEvent.change(patterns, {
      target: { value: '*.*.bronze.*\n*.*.raw_*' },
    });

    expect(latest).toHaveLength(1);
    expect(latest[0]).toMatchObject({
      name: 'bronze',
      fqnPatterns: '*.*.bronze.*\n*.*.raw_*',
    });
  });

  it('adds tags picked in the tag picker', () => {
    render(<Harness initial={toLayerDrafts(STORED)} />);

    fireEvent.click(screen.getAllByText('add-tag')[1]);

    expect(latest[1].tags).toEqual(['dbtTags.layer_raw']);
    expect(latest[0].tags).toEqual([]);
  });

  it('moves and removes layers', () => {
    render(<Harness initial={toLayerDrafts(STORED)} />);

    expect(screen.getByTestId('architecture-layer-0-move-up')).toBeDisabled();
    expect(screen.getByTestId('architecture-layer-1-move-down')).toBeDisabled();

    fireEvent.click(screen.getByTestId('architecture-layer-1-move-up'));

    expect(latest.map((layer) => layer.name)).toEqual(['silver', 'bronze']);

    fireEvent.click(screen.getByTestId('architecture-layer-0-remove'));

    expect(latest.map((layer) => layer.name)).toEqual(['bronze']);
  });

  it('warns about a layer that can match nothing', () => {
    render(<Harness initial={toLayerDrafts([{ name: 'gold' }])} />);

    expect(
      screen.getByTestId('architecture-layer-0-no-rules')
    ).toHaveTextContent('message.architecture-layer-no-match-rule');
  });

  it('turns the empty-layer warning into an error after a save attempt', () => {
    const empty = toLayerDrafts([{ name: 'gold' }]);
    const { rerender } = render(<Harness initial={empty} />);

    expect(
      screen.getByTestId('architecture-layer-0-no-rules')
    ).toBeInTheDocument();

    rerender(<Harness showErrors initial={empty} />);

    expect(
      screen.queryByTestId('architecture-layer-0-no-rules')
    ).not.toBeInTheDocument();
    expect(
      screen.getByTestId('architecture-layer-0-fqn-patterns')
    ).toHaveTextContent('message.architecture-layer-no-match-rule');
  });

  it('explains the default colour, and shows a colour error instead', () => {
    const { unmount } = render(
      <Harness initial={toLayerDrafts([{ name: 'gold', tags: ['t.a'] }])} />
    );

    expect(
      screen.getByText('message.architecture-layer-default-color')
    ).toBeInTheDocument();

    unmount();
    render(
      <Harness
        showErrors
        initial={toLayerDrafts([
          { name: 'gold', tags: ['t.a'], color: '#fff' },
        ])}
      />
    );

    expect(
      screen.getByText('message.hex-color-validation')
    ).toBeInTheDocument();
    expect(
      screen.queryByText('message.architecture-layer-default-color')
    ).not.toBeInTheDocument();
  });

  it('stops adding layers at the limit', () => {
    render(
      <Harness
        initial={toLayerDrafts(
          Array.from({ length: MAX_ARCHITECTURE_LAYERS }, (_, i) => ({
            name: `layer${i}`,
            fqnPatterns: [`*.layer${i}.*`],
          }))
        )}
      />
    );

    expect(screen.getByTestId('add-architecture-layer')).toBeDisabled();
    expect(
      screen.getByText('message.architecture-layer-limit')
    ).toBeInTheDocument();
  });

  it('shows layer errors only when asked to', () => {
    const duplicates = toLayerDrafts([
      { name: 'bronze', fqnPatterns: ['a.*'] },
      { name: 'Bronze', fqnPatterns: ['b.*'] },
    ]);
    const { rerender } = render(<Harness initial={duplicates} />);

    expect(
      screen.queryByText('message.name-already-exists')
    ).not.toBeInTheDocument();

    rerender(<Harness showErrors initial={duplicates} />);

    expect(screen.getAllByText('message.name-already-exists')).toHaveLength(2);
  });

  it('tests an FQN against the patterns being edited', () => {
    render(<Harness initial={toLayerDrafts(STORED)} />);
    const result = screen.getByTestId('architecture-layer-test-result');

    expect(result).toHaveTextContent('message.architecture-layer-test-hint');

    fireEvent.change(screen.getByTestId('architecture-layer-test-fqn'), {
      target: { value: 'mysql.shop.SILVER.orders' },
    });

    expect(result).toHaveTextContent(
      'message.architecture-layer-test-match:silver'
    );

    fireEvent.change(screen.getByTestId('architecture-layer-test-fqn'), {
      target: { value: 'mysql.shop.gold.orders' },
    });

    expect(result).toHaveTextContent(
      'message.architecture-layer-test-no-match'
    );
  });
});
