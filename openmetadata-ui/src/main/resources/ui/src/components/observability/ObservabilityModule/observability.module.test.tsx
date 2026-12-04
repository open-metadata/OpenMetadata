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
import { act, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { MemoryRouter, NavigateFunction, useNavigate } from 'react-router-dom';
import { resolveAppModuleRoutes } from '../../platform/ai-shell/AppModeRoutes/AppModeRoutes.utils';
import { KeepAliveRoutes } from '../../platform/ai-shell/KeepAliveRoutes/KeepAliveRoutes';
import { TestCaseDetailProps } from '../TestCaseDetail/TestCaseDetail.types';
import { observabilityModule } from './observability.module';

const mockMountedPages: string[] = [];

jest.mock('../TestCaseDetail/TestCaseDetail', () => {
  const MockTestCaseDetail = ({
    isVersionPage = false,
  }: TestCaseDetailProps) => {
    const page = isVersionPage ? 'version' : 'details';

    // Runs once per mount, so a re-render with new props is not counted.
    useState(() => mockMountedPages.push(page));

    return <div>{`test-case-${page}`}</div>;
  };

  return { __esModule: true, default: MockTestCaseDetail };
});

jest.mock('../ObservabilityLayout/ObservabilityLayout', () => ({
  __esModule: true,
  default: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

const TEST_CASE_PATH = '/observability/test-case/svc.db.schema.table.test';

let navigate: NavigateFunction;

const NavigateCapture = () => {
  navigate = useNavigate();

  return null;
};

const goTo = async (path: string, text: string) => {
  await act(async () => {
    navigate(path);
  });

  expect(await screen.findByText(text)).toBeInTheDocument();
};

describe('observabilityModule test case routes', () => {
  beforeEach(() => {
    mockMountedPages.length = 0;
  });

  it('should remount the test case page when switching between details and versions', async () => {
    render(
      <MemoryRouter initialEntries={[TEST_CASE_PATH]}>
        <NavigateCapture />
        <KeepAliveRoutes
          routes={resolveAppModuleRoutes([observabilityModule])}
        />
      </MemoryRouter>
    );

    expect(await screen.findByText('test-case-details')).toBeInTheDocument();

    await goTo(`${TEST_CASE_PATH}/versions/0.3`, 'test-case-version');
    await goTo(
      `${TEST_CASE_PATH}/versions/0.1/test-case-results`,
      'test-case-version'
    );
    await goTo(`${TEST_CASE_PATH}/test-case-results`, 'test-case-details');

    expect(mockMountedPages).toEqual(['details', 'version', 'details']);
  });
});
