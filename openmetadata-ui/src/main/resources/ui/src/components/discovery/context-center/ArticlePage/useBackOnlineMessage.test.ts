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
import { renderHook } from '@testing-library/react';
import { showSuccessToast } from '../../../../utils/ToastUtils';
import { DraftSaveState } from './draftSync.types';
import { useBackOnlineMessage } from './useBackOnlineMessage';

jest.mock('../../../../utils/ToastUtils', () => ({
  showSuccessToast: jest.fn(),
}));

const go = (...states: DraftSaveState[]) => {
  const { rerender } = renderHook(useBackOnlineMessage, {
    initialProps: states[0],
  });
  states.slice(1).forEach((state) => rerender(state));
};

describe('useBackOnlineMessage', () => {
  beforeEach(() => jest.clearAllMocks());

  it('speaks once, when text kept offline has been saved', () => {
    go('saved', 'offline', 'saving', 'saved', 'saving', 'saved');

    expect(showSuccessToast).toHaveBeenCalledTimes(1);
  });

  it('stays quiet while everything is saved as usual', () => {
    go('saved', 'saving', 'saved');

    expect(showSuccessToast).not.toHaveBeenCalled();
  });

  it('stays quiet while the text is still on the device', () => {
    go('saved', 'offline', 'saving', 'offline');

    expect(showSuccessToast).not.toHaveBeenCalled();
  });
});
