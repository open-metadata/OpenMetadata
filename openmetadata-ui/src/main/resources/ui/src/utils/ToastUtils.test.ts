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
import { toast } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { showErrorToast } from './ToastUtils';

// setupTests mocks ToastUtils globally; this suite tests the real one.
jest.unmock('./ToastUtils');

jest.mock('@openmetadata/ui-core-components', () => ({
  toast: { error: jest.fn(), warning: jest.fn() },
}));

const STALE_PATCH_MESSAGE =
  "JSON Patch operation 0 ('add' at '/extension/owner') does not apply to the current version of the entity: no member 'extension' at the root";

const serverError = (method: string, message: string) =>
  ({
    config: { method },
    response: { status: 400, data: { message } },
  } as unknown as AxiosError);

describe('showErrorToast', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('replaces a stale-patch error with a refresh hint', () => {
    showErrorToast(serverError('patch', STALE_PATCH_MESSAGE));

    expect(toast.error).toHaveBeenCalledWith(
      'server.entity-changed-refresh-and-retry',
      {}
    );
  });

  it('replaces a failed test op with the same refresh hint', () => {
    showErrorToast(
      serverError(
        'patch',
        "The JSON Patch operation 'test' failed for path '/tags/1/tagFQN'"
      )
    );

    expect(toast.error).toHaveBeenCalledWith(
      'server.entity-changed-refresh-and-retry',
      {}
    );
  });

  it('leaves the same message alone when it did not come from a PATCH', () => {
    showErrorToast(serverError('put', STALE_PATCH_MESSAGE));

    expect(toast.error).toHaveBeenCalledWith(STALE_PATCH_MESSAGE, {});
  });

  it('shows other PATCH errors as the server sent them', () => {
    showErrorToast(serverError('patch', 'Name is required'));

    expect(toast.error).toHaveBeenCalledWith('Name is required', {});
  });
});
