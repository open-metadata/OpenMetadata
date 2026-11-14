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
import { useTranslation } from 'react-i18next';
import {
  Code,
  Issue,
  Severity,
} from '../../../../generated/api/data/businessProcessDraft';
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import ProcessStatusBar from './ProcessStatusBar';

const renderBar = (
  elementCount: number,
  flowCount: number,
  issues?: readonly Issue[]
) =>
  render(
    <ProcessStatusBar
      elementCount={elementCount}
      flowCount={flowCount}
      isIssueListOpen={false}
      issues={issues}
      nameOf={() => undefined}
      onIssueListOpenChange={jest.fn()}
      onSelectIssue={jest.fn()}
    />
  );

afterEach(restoreKeyTranslation);

describe('ProcessStatusBar counts', () => {
  it.each([
    ['en-US', 1, 1, '1 element · 1 flow'],
    ['en-US', 2, 3, '2 elements · 3 flows'],
    ['ru-RU', 1, 1, '1 элемент · 1 поток'],
    ['ru-RU', 3, 3, '3 элемента · 3 потока'],
    ['ru-RU', 5, 5, '5 элементов · 5 потоков'],
  ] as const)(
    'reads %s with %i elements and %i flows',
    async (language, elements, flows, expected) => {
      await mockCatalogTranslation(language);
      renderBar(elements, flows);

      expect(screen.getByText(expected)).toBeInTheDocument();
    }
  );
});

const issue = (severity: Severity): Issue => ({
  code: Code.NoEndEvent,
  message: 'server wording',
  severity,
});

describe('ProcessStatusBar validation summary', () => {
  it('reads one error and one warning in the colour of the worst one', async () => {
    await mockCatalogTranslation('en-US');
    renderBar(3, 2, [issue(Severity.Error), issue(Severity.Warning)]);
    const toggle = screen.getByTestId('process-validation-toggle');

    expect(toggle).toHaveTextContent('1 error · 1 warning');
    expect(toggle).toHaveClass('tw:text-utility-error-600');
  });

  it('reads warnings alone in the warning colour', async () => {
    await mockCatalogTranslation('en-US');
    renderBar(3, 2, [issue(Severity.Warning), issue(Severity.Warning)]);
    const toggle = screen.getByTestId('process-validation-toggle');

    expect(toggle).toHaveTextContent('2 warnings');
    expect(toggle).toHaveClass('tw:text-utility-warning-600');
  });

  it('reads Valid BPMN in the success colour', async () => {
    await mockCatalogTranslation('en-US');
    renderBar(3, 2, []);

    expect(screen.getByTestId('process-validation-toggle')).toHaveClass(
      'tw:text-utility-success-600'
    );
    expect(screen.getByText('Valid BPMN')).toBeInTheDocument();
  });

  it('reads the summary in Russian with the plural form of each count', async () => {
    await mockCatalogTranslation('ru-RU');
    renderBar(3, 2, [
      ...Array.from({ length: 2 }, () => issue(Severity.Error)),
      ...Array.from({ length: 5 }, () => issue(Severity.Warning)),
    ]);

    expect(screen.getByTestId('process-validation-toggle')).toHaveTextContent(
      '2 ошибки · 5 предупреждений'
    );
  });

  it('places the counts and the separator where the catalog message puts them', async () => {
    const catalogT = await mockCatalogTranslation('en-US');
    const withPattern = ((key: string, options?: Record<string, unknown>) =>
      key === 'message.bpmn-issue-summary'
        ? `${options?.warnings} / ${options?.errors}`
        : catalogT(key, options)) as typeof catalogT;
    (useTranslation as jest.Mock).mockReturnValue({ t: withPattern });
    renderBar(3, 2, [issue(Severity.Error), issue(Severity.Warning)]);

    expect(screen.getByTestId('process-validation-toggle')).toHaveTextContent(
      '1 warning / 1 error'
    );
  });
});

describe('ProcessStatusBar issue list', () => {
  const renderOpen = (issues: readonly Issue[], onSelect = jest.fn()) =>
    render(
      <ProcessStatusBar
        isIssueListOpen
        elementCount={1}
        flowCount={0}
        issues={issues}
        nameOf={() => 'Start'}
        onIssueListOpenChange={jest.fn()}
        onSelectIssue={onSelect}
      />
    );

  it('says the diagram is ready to publish when nothing is wrong', async () => {
    await mockCatalogTranslation('en-US');
    renderOpen([]);

    expect(screen.getByTestId('process-issue-list')).toHaveTextContent(
      'No problems found. This diagram is ready to publish.'
    );
  });

  it('lists each issue under a Validation heading and selects the element it names', async () => {
    await mockCatalogTranslation('en-US');
    const onSelect = jest.fn();
    renderOpen(
      [{ ...issue(Severity.Warning), elementId: 'S1' }, issue(Severity.Error)],
      onSelect
    );
    const list = screen.getByTestId('process-issue-list');

    expect(list).toHaveTextContent('Validation');
    expect(screen.getByTestId('process-issue-1')).toBeDisabled();

    fireEvent.click(screen.getByTestId('process-issue-0'));

    expect(onSelect).toHaveBeenCalledWith('S1');
  });

  describe('keyboard focus', () => {
    const TwinIssues = [
      { ...issue(Severity.Warning), elementId: 'S1' },
      { ...issue(Severity.Warning), elementId: 'S1' },
    ];

    const StatefulBar = () => {
      const [isOpen, setOpen] = useState(false);

      return (
        <ProcessStatusBar
          elementCount={1}
          flowCount={0}
          isIssueListOpen={isOpen}
          issues={TwinIssues}
          nameOf={() => undefined}
          onIssueListOpenChange={setOpen}
          onSelectIssue={jest.fn()}
        />
      );
    };

    it('moves focus to the first issue on open and back to the toggle on Escape', async () => {
      await mockCatalogTranslation('en-US');
      render(<StatefulBar />);
      const toggle = screen.getByTestId('process-validation-toggle');

      fireEvent.click(toggle);

      expect(screen.getByTestId('process-issue-0')).toHaveFocus();
      expect(toggle).toHaveAttribute(
        'aria-controls',
        screen.getByTestId('process-issue-list').id
      );

      fireEvent.keyDown(document, { key: 'Escape' });

      expect(screen.queryByTestId('process-issue-list')).toBeNull();
      expect(toggle).toHaveFocus();
    });

    it('renders two identical issues on one element without a duplicate key warning', async () => {
      await mockCatalogTranslation('en-US');
      const consoleError = jest
        .spyOn(console, 'error')
        .mockImplementation(() => undefined);
      render(<StatefulBar />);

      fireEvent.click(screen.getByTestId('process-validation-toggle'));

      expect(screen.getAllByRole('listitem')).toHaveLength(3);
      expect(consoleError).not.toHaveBeenCalled();

      consoleError.mockRestore();
    });
  });
});
