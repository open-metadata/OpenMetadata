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
import { screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import {
  getProcessModelDocument,
  getProcessModelLinks,
} from '../../../../rest/processModelAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { COLLABORATION_XML } from '../ProcessCanvas/ProcessCanvas.mock';
import ProcessModelDiagram from './ProcessModelDiagram';

jest.mock('../../../../rest/processModelAPI', () => ({
  getProcessModelDocument: jest.fn(),
  getProcessModelLinks: jest.fn(),
  patchProcessModelLinks: jest.fn(),
  putProcessModelDocument: jest.fn(),
}));
jest.mock('../ProcessCanvas/ProcessCanvas', () => ({
  __esModule: true,
  default: ({ linkedElementIds }: { linkedElementIds: string[] }) => (
    <div data-testid="canvas">{linkedElementIds.join(',')}</div>
  ),
}));

const processModel = {
  id: 'pm-1',
  name: 'orders-flow',
  fullyQualifiedName: 'orders-flow',
};

const renderDiagram = (props: { canEdit: boolean; withDocument: boolean }) =>
  renderWithQueryClient(
    <MemoryRouter>
      <ProcessModelDiagram
        canEdit={props.canEdit}
        processModel={
          {
            ...processModel,
            ...(props.withDocument && { document: { sha256: 'abc' } }),
          } as never
        }
      />
    </MemoryRouter>
  );

describe('ProcessModelDiagram', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getProcessModelLinks as jest.Mock).mockResolvedValue({
      hiddenLinks: 0,
      linkTargets: [],
      links: [
        { elementId: 'taskA', entity: { id: 't-1', type: 'table' } },
        { elementId: 'taskA', entity: { id: 't-2', type: 'table' } },
        {
          dangling: true,
          elementId: 'gone',
          entity: { id: 't-3', type: 'table' },
        },
      ],
    });
  });

  it('offers the upload drop zone when there is no document and the user can edit', () => {
    renderDiagram({ canEdit: true, withDocument: false });

    expect(screen.getByTestId('process-model-empty')).toBeInTheDocument();
    expect(screen.getByTestId('process-model-dropzone')).toBeInTheDocument();
    expect(getProcessModelDocument).not.toHaveBeenCalled();
  });

  it('shows no upload to a viewer when there is no document', () => {
    renderDiagram({ canEdit: false, withDocument: false });

    expect(screen.getByTestId('process-model-empty')).toBeInTheDocument();
    expect(
      screen.queryByTestId('process-model-dropzone')
    ).not.toBeInTheDocument();
  });

  it('draws the document and badges each linked element once, skipping removed ones', async () => {
    (getProcessModelDocument as jest.Mock).mockResolvedValue(COLLABORATION_XML);

    renderDiagram({ canEdit: true, withDocument: true });

    expect(await screen.findByTestId('canvas')).toHaveTextContent(/^taskA$/);
    expect(getProcessModelDocument).toHaveBeenCalledWith('pm-1');
    expect(screen.getByTestId('process-model-upload')).toBeInTheDocument();
    expect(screen.getByTestId('process-model-download')).toBeInTheDocument();
  });
});
