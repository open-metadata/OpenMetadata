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
import { DetailPageWidgetKeys } from '../../enums/CustomizeDetailPage.enum';
import { WIDGET_COMPONENTS } from './GenericWidgetUtils';

jest.mock(
  '../../components/Pipeline/PipelineCodeLocation/PipelineCodeLocation',
  () => ({
    PipelineCodeLocation: () => <div data-testid="pipeline-code-location" />,
  })
);

it('renders the pipeline code location widget for its customize-page key', async () => {
  render(WIDGET_COMPONENTS[DetailPageWidgetKeys.PIPELINE_CODE_LOCATION]());

  expect(
    await screen.findByTestId('pipeline-code-location')
  ).toBeInTheDocument();
});
