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
import { MoveProblemKind } from '../../../../generated/api/data/glossaryTermMoveCheck';
import enUS from '../../../../locale/languages/en-us.json';
import GlossaryTermMoveCheckAlert from './GlossaryTermMoveCheckAlert';

// The real English sentences, so each kind is checked against what the reader sees.
jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, values: Record<string, unknown> = {}) => {
      const [section, name] = key.split('.');
      const template = (
        enUS as unknown as Record<string, Record<string, string>>
      )[section][name];

      return template.replace(/{{(\w+)}}/g, (_m, v) => String(values[v]));
    },
  }),
}));

jest.mock('../../../common/Loader/Loader', () =>
  jest.fn().mockReturnValue(<span>loader</span>)
);

const problem = (kind: MoveProblemKind) => ({
  term: 'Glossary.Term',
  property: 'owner',
  kind,
});

describe('GlossaryTermMoveCheckAlert', () => {
  it.each([
    [
      MoveProblemKind.ValueNotCovered,
      'Glossary.Term holds a value for owner that no property at the new parent or glossary accepts. Remove the value, or declare owner there so that it accepts the value.',
    ],
    [
      MoveProblemKind.NameClash,
      'Glossary.Term declares owner, and the new parent or glossary already declares a property with that name. Rename one of them first.',
    ],
    [
      MoveProblemKind.RequiredValueMissing,
      'Glossary.Term has no value for owner, which is required at the new parent or glossary. Add the value first.',
    ],
  ])('says what a %s problem needs', (kind, sentence) => {
    render(
      <GlossaryTermMoveCheckAlert
        state={{
          status: 'blocked',
          check: { problems: [problem(kind)], total: 1 },
        }}
      />
    );

    expect(screen.getByRole('listitem')).toHaveTextContent(sentence);
    expect(screen.queryByText(/more$/)).not.toBeInTheDocument();
  });

  it('counts the problems the list does not hold', () => {
    render(
      <GlossaryTermMoveCheckAlert
        state={{
          status: 'blocked',
          check: {
            problems: [
              problem(MoveProblemKind.NameClash),
              problem(MoveProblemKind.ValueNotCovered),
            ],
            total: 7,
          },
        }}
      />
    );

    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(screen.getByText('and 5 more')).toBeInTheDocument();
  });

  it('shows a loading note while checking', () => {
    render(<GlossaryTermMoveCheckAlert state={{ status: 'checking' }} />);

    expect(screen.getByTestId('glossary-term-move-checking')).toHaveTextContent(
      'Checking whether the term can move here…'
    );
  });

  it('shows the error of a failed check', () => {
    render(
      <GlossaryTermMoveCheckAlert
        state={{ status: 'failed', message: 'Circular move', blocksMove: true }}
      />
    );

    expect(
      screen.getByTestId('glossary-term-move-check-error')
    ).toHaveTextContent('Circular move');
  });

  it.each([{ status: 'idle' }, { status: 'allowed' }] as const)(
    'renders nothing when %s',
    (state) => {
      const { container } = render(
        <GlossaryTermMoveCheckAlert state={state} />
      );

      expect(container).toBeEmptyDOMElement();
    }
  );
});
