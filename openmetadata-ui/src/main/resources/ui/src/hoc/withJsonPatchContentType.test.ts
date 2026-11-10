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
import axios, { AxiosInstance } from 'axios';
import { withJsonPatchContentType } from './withJsonPatchContentType';

const PATCH_OPS = [{ op: 'add', path: '/description', value: 'Orders' }];

/** The Content-Type a request leaves with, through axios's own defaults and request pipeline. */
const sentContentType = async (
  send: (client: AxiosInstance) => Promise<unknown>
): Promise<unknown> => {
  let sent: unknown;
  const client = axios.create();
  client.interceptors.request.use(withJsonPatchContentType);
  client.defaults.adapter = async (config) => {
    sent = config.headers.getContentType();

    return { data: {}, status: 200, statusText: 'OK', headers: {}, config };
  };
  await send(client);

  return sent;
};

describe('withJsonPatchContentType', () => {
  it('sends a PATCH that names no Content-Type as json-patch', async () => {
    expect(
      await sentContentType((client) => client.patch('/tables/1', PATCH_OPS))
    ).toBe('application/json-patch+json');
  });

  it('keeps the Content-Type a PATCH caller names', async () => {
    expect(
      await sentContentType((client) =>
        client.patch(
          '/businessProcesses/1/links',
          { add: [] },
          { headers: { 'Content-type': 'application/json' } }
        )
      )
    ).toBe('application/json');
  });

  it('leaves other methods to axios', async () => {
    expect(
      await sentContentType((client) => client.post('/tables', { name: 't' }))
    ).toBe('application/json');
  });
});
