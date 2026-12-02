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
import { DetailPageWidgetKeys } from '../../../enums/CustomizeDetailPage.enum';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { PipelineCodeLocation } from './PipelineCodeLocation';

jest.mock('../../Customization/GenericProvider/GenericContext');

const mockFilterWidgets = jest.fn();

const renderWithData = (data: Record<string, unknown>) => {
  (useGenericContext as jest.Mock).mockReturnValue({
    data,
    filterWidgets: mockFilterWidgets,
  });
  render(<PipelineCodeLocation />);
};

beforeEach(() => mockFilterWidgets.mockClear());

it('shows the file location alongside the Airflow 3 DAG bundle details', () => {
  renderWithData({
    pipelineLocation: '/opt/airflow/bundles/repo/dags/etl.py',
    airflowDetails: {
      bundleName: 'repo',
      bundleVersion: '4f2c9e1',
      relativeFileloc: 'dags/etl.py',
    },
  });

  expect(screen.getByTestId('code-location-location')).toHaveTextContent(
    '/opt/airflow/bundles/repo/dags/etl.py'
  );
  expect(screen.getByTestId('code-location-bundle')).toHaveTextContent('repo');
  expect(screen.getByTestId('code-location-bundle-version')).toHaveTextContent(
    '4f2c9e1'
  );
  expect(screen.getByTestId('code-location-relative-path')).toHaveTextContent(
    'dags/etl.py'
  );
  expect(mockFilterWidgets).not.toHaveBeenCalled();
});

it('shows only the file location for a pipeline without bundle details', () => {
  renderWithData({ pipelineLocation: '/opt/airflow/dags/etl.py' });

  expect(screen.getByTestId('code-location-location')).toHaveTextContent(
    '/opt/airflow/dags/etl.py'
  );
  expect(screen.queryByTestId('code-location-bundle')).not.toBeInTheDocument();
  expect(
    screen.queryByTestId('code-location-bundle-version')
  ).not.toBeInTheDocument();
});

it('hides the widget when the pipeline has no code location', () => {
  renderWithData({ name: 'dbt_job' });

  expect(
    screen.queryByTestId('pipeline-code-location')
  ).not.toBeInTheDocument();
  expect(mockFilterWidgets).toHaveBeenCalledWith([
    DetailPageWidgetKeys.PIPELINE_CODE_LOCATION,
  ]);
});
