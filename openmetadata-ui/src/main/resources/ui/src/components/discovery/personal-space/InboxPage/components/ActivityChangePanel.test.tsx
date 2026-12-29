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
import ActivityChangePanel from './ActivityChangePanel';

// Renders markdown elsewhere; here the panel only hands it the text.
jest.mock(
  '../../../../../components/common/RichTextEditor/RichTextEditorPreviewerV1',
  () => ({
    __esModule: true,
    default: ({ markdown }: { markdown: string }) => <p>{markdown}</p>,
  })
);

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

// The browser test covers the comparison; here, only when the panel shows one.
jest.mock('./TextChange', () => ({
  __esModule: true,
  default: ({ label, before, after }: Record<string, string>) => (
    <p data-testid="text-change">{`${label}: ${before} > ${after}`}</p>
  ),
}));

const DESCRIPTION_CHANGE = {
  labelKey: 'label.description',
  before: ['Old text'],
  after: ['New text'],
  isText: true,
};

describe('ActivityChangePanel', () => {
  it('compares a text under review', () => {
    render(<ActivityChangePanel isReview change={DESCRIPTION_CHANGE} />);

    expect(screen.getByTestId('text-change')).toHaveTextContent(
      'label.description: Old text > New text'
    );
    expect(
      screen.queryByTestId('activity-change-error')
    ).not.toBeInTheDocument();
  });

  it('shows a suggested text as it is when there is none to compare it with', () => {
    render(
      <ActivityChangePanel
        isReview
        change={{ ...DESCRIPTION_CHANGE, before: [] }}
      />
    );

    expect(screen.queryByTestId('text-change')).not.toBeInTheDocument();
    expect(screen.getByText('New text')).toBeInTheDocument();
  });

  it('shows values under review as chips', () => {
    render(
      <ActivityChangePanel
        isReview
        change={{ ...DESCRIPTION_CHANGE, isText: false }}
      />
    );

    expect(screen.queryByTestId('text-change')).not.toBeInTheDocument();
    expect(screen.getByText('+ New text')).toBeInTheDocument();
  });

  it('shows only the side an addition has, with its count', () => {
    render(
      <ActivityChangePanel
        change={{
          labelKey: 'label.tag-plural',
          before: [],
          after: ['PII.Sensitive'],
          isText: false,
        }}
      />
    );

    expect(screen.getByText('label.tag-plural')).toBeInTheDocument();
    expect(screen.getByText('+1')).toBeInTheDocument();
    expect(screen.getByText('+ PII.Sensitive')).toBeInTheDocument();
    expect(
      screen.queryByTestId('activity-change-error')
    ).not.toBeInTheDocument();
  });

  it('puts what was removed beside what was added', () => {
    render(
      <ActivityChangePanel
        change={{
          labelKey: 'label.owner-plural',
          before: ['Ram'],
          after: ['Data Platform team'],
          isText: false,
        }}
      />
    );

    expect(screen.getByTestId('activity-change-error')).toHaveTextContent(
      'label.existing− Ram'
    );
    expect(screen.getByTestId('activity-change-success')).toHaveTextContent(
      'label.suggested+ Data Platform team'
    );
    expect(screen.getByText('−1')).toBeInTheDocument();
  });

  // A task's change keeps the field's other values, neutral, on both sides.
  it('shows kept values on both sides beside what changed', () => {
    render(
      <ActivityChangePanel
        change={{
          labelKey: 'label.tag-plural',
          before: [],
          after: ['PII.Sensitive'],
          isText: false,
          unchanged: ['PII.Email'],
        }}
      />
    );

    expect(screen.getByTestId('activity-change-error')).toHaveTextContent(
      'label.existingPII.Email'
    );
    expect(screen.getByTestId('activity-change-success')).toHaveTextContent(
      'label.suggestedPII.Email+ PII.Sensitive'
    );
    expect(screen.getByText('+1')).toBeInTheDocument();
    expect(screen.queryByText('−0')).not.toBeInTheDocument();
  });

  // Every change, text or values, reads as what exists and what is suggested.
  it('names a description change Existing and Suggested', () => {
    render(
      <ActivityChangePanel
        change={{
          labelKey: 'label.description',
          before: ['Old text'],
          after: ['New text'],
          isText: true,
        }}
      />
    );

    expect(screen.getByTestId('activity-change-error')).toHaveTextContent(
      'label.existing'
    );
    expect(screen.getByTestId('activity-change-success')).toHaveTextContent(
      'label.suggested'
    );
    expect(screen.queryByText('label.before')).not.toBeInTheDocument();
  });

  // Two owners can share a display name; each still gets its own chip.
  it('shows each of two values that read the same', () => {
    render(
      <ActivityChangePanel
        change={{
          labelKey: 'label.owner-plural',
          before: [],
          after: ['Data Team', 'Data Team'],
          isText: false,
        }}
      />
    );

    expect(screen.getAllByText('+ Data Team')).toHaveLength(2);
  });

  it('shows a description as text, without counts or signs', () => {
    render(
      <ActivityChangePanel
        change={{
          labelKey: 'label.description',
          before: ['Old text'],
          after: ['New text'],
          isText: true,
        }}
      />
    );

    expect(screen.getByText('Old text')).toBeInTheDocument();
    expect(screen.getByText('New text')).toBeInTheDocument();
    expect(screen.queryByText('+1')).not.toBeInTheDocument();
  });

  // An approval's field path has no i18n key, so it arrives already labelled.
  it('names the field with a translated label over its key', () => {
    render(
      <ActivityChangePanel
        change={{
          labelKey: 'label.field',
          label: 'Columns › customer_id › Description',
          before: ['Old text'],
          after: ['New text'],
          isText: true,
        }}
      />
    );

    expect(
      screen.getByText('Columns › customer_id › Description')
    ).toBeInTheDocument();
    expect(screen.queryByText('label.field')).not.toBeInTheDocument();
  });
});
