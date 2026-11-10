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
import APIClient from './axiosClient';
import {
  getBusinessProcessDocument,
  getBusinessProcessDraft,
  getBusinessProcessesLinkedTo,
  getBusinessProcessLinks,
  getBusinessProcessVersion,
  getBusinessProcessVersions,
  patchBusinessProcessLinks,
  putBusinessProcessDocument,
  putBusinessProcessDraft,
} from './businessProcessAPI';

jest.mock('./axiosClient', () => ({
  get: jest.fn(),
  patch: jest.fn(),
  put: jest.fn(),
}));

describe('businessProcessAPI', () => {
  beforeEach(() => jest.clearAllMocks());

  it('reads a document as bytes and decodes them, optionally at a version', async () => {
    (APIClient.get as jest.Mock).mockResolvedValue({
      data: new TextEncoder().encode('<definitions/>').buffer,
    });

    await expect(getBusinessProcessDocument('pm-1', '0.2')).resolves.toBe(
      '<definitions/>'
    );
    expect(APIClient.get).toHaveBeenCalledWith(
      '/businessProcesses/pm-1/document',
      {
        headers: { Accept: 'application/xml' },
        params: { version: '0.2' },
        responseType: 'arraybuffer',
      }
    );
  });

  it('reads the draft and saves it with the saved draft hash as a quoted If-Match', async () => {
    (APIClient.get as jest.Mock).mockResolvedValue({ data: { xml: '<d/>' } });
    (APIClient.put as jest.Mock).mockResolvedValue({ data: { issues: [] } });

    await expect(getBusinessProcessDraft('pm-1')).resolves.toEqual({
      xml: '<d/>',
    });

    await putBusinessProcessDraft('pm-1', '<d/>', 'abc123');

    expect(APIClient.get).toHaveBeenCalledWith('/businessProcesses/pm-1/draft');
    expect(APIClient.put).toHaveBeenCalledWith(
      '/businessProcesses/pm-1/draft',
      '<d/>',
      { headers: { 'Content-Type': 'application/xml', 'If-Match': '"abc123"' } }
    );
  });

  it('puts the raw XML with the current hash as a quoted If-Match', async () => {
    (APIClient.put as jest.Mock).mockResolvedValue({ data: { id: 'pm-1' } });

    await putBusinessProcessDocument('pm-1', '<definitions/>', 'abc123');

    expect(APIClient.put).toHaveBeenCalledWith(
      '/businessProcesses/pm-1/document',
      '<definitions/>',
      { headers: { 'Content-Type': 'application/xml', 'If-Match': '"abc123"' } }
    );
  });

  it('puts an uploaded file as the body itself so its bytes are what the server hashes', async () => {
    (APIClient.put as jest.Mock).mockResolvedValue({ data: { id: 'pm-1' } });
    const file = new File(['<definitions/>'], 'orders.bpmn', {
      type: 'application/xml',
    });

    await putBusinessProcessDocument('pm-1', file, 'abc123');

    expect((APIClient.put as jest.Mock).mock.calls[0][1]).toBe(file);
  });

  it('reads the version list and one version', async () => {
    (APIClient.get as jest.Mock).mockResolvedValue({ data: { id: 'pm-1' } });

    await getBusinessProcessVersions('pm-1');
    await getBusinessProcessVersion('pm-1', '0.2');

    expect(APIClient.get).toHaveBeenNthCalledWith(
      1,
      '/businessProcesses/pm-1/versions'
    );
    expect(APIClient.get).toHaveBeenNthCalledWith(
      2,
      '/businessProcesses/pm-1/versions/0.2'
    );
  });

  it('sends no If-Match for the first document', async () => {
    (APIClient.put as jest.Mock).mockResolvedValue({ data: { id: 'pm-1' } });

    await putBusinessProcessDocument('pm-1', '<definitions/>');

    expect(APIClient.put).toHaveBeenCalledWith(
      '/businessProcesses/pm-1/document',
      '<definitions/>',
      { headers: { 'Content-Type': 'application/xml' } }
    );
  });

  it('patches links with the add/remove delta and returns the new links', async () => {
    const links = { links: [], hiddenLinks: 0, linkTargets: [] };
    const change = {
      add: [{ elementId: 'DS_1', entity: { id: 't-1', type: 'table' } }],
    };
    (APIClient.patch as jest.Mock).mockResolvedValue({ data: links });

    await expect(patchBusinessProcessLinks('pm-1', change)).resolves.toEqual(
      links
    );
    expect(APIClient.patch).toHaveBeenCalledWith(
      '/businessProcesses/pm-1/links',
      change,
      { headers: { 'Content-type': 'application/json' } }
    );
  });

  it('reads links and the business processes linked to an asset', async () => {
    (APIClient.get as jest.Mock).mockResolvedValue({ data: {} });

    await getBusinessProcessLinks('pm-1');
    await getBusinessProcessLinks('pm-1', 'draft');
    await getBusinessProcessesLinkedTo('table', 't-1');

    expect(APIClient.get).toHaveBeenNthCalledWith(
      1,
      '/businessProcesses/pm-1/links',
      { params: { scope: undefined } }
    );
    expect(APIClient.get).toHaveBeenNthCalledWith(
      2,
      '/businessProcesses/pm-1/links',
      { params: { scope: 'draft' } }
    );
    expect(APIClient.get).toHaveBeenNthCalledWith(
      3,
      '/businessProcesses/linkedTo/table/t-1',
      { params: { limit: 25 } }
    );
  });
});
