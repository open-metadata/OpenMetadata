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
  it('reads one error and one warning, each in its own colour', async () => {
    await mockCatalogTranslation('en-US');
    renderBar(3, 2, [issue(Severity.Error), issue(Severity.Warning)]);

    expect(screen.getByTestId('process-validation-toggle')).toHaveTextContent(
      '1 error · 1 warning'
    );
    expect(screen.getByText('1 error')).toHaveClass('tw:text-error-primary');
    expect(screen.getByText('1 warning')).toHaveClass(
      'tw:text-warning-primary'
    );
  });

  it('reads Valid BPMN in the success colour', async () => {
    await mockCatalogTranslation('en-US');
    renderBar(3, 2, []);

    expect(screen.getByText('Valid BPMN')).toHaveClass(
      'tw:text-success-primary'
    );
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
    expect(screen.getByText('1 error')).toHaveClass('tw:text-error-primary');
    expect(screen.getByText('1 warning')).toHaveClass(
      'tw:text-warning-primary'
    );
  });
});
