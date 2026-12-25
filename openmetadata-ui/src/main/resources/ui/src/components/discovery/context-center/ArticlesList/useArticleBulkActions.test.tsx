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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook } from '@testing-library/react';
import { PropsWithChildren } from 'react';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { patchKnowledgePage } from '../../../../rest/knowledgeCenterAPI';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { useArticleBulkActions } from './useArticleBulkActions';

jest.mock('../../../../rest/knowledgeCenterAPI', () => ({
  patchKnowledgePage: jest.fn(),
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const page = (id: string) =>
  ({ id, name: id, fullyQualifiedName: id } as KnowledgePage);
const mockPatch = patchKnowledgePage as jest.Mock;

const renderActions = (selected: KnowledgePage[], folderFqn?: string) => {
  const client = new QueryClient();
  const onChanged = jest.fn();
  const { result } = renderHook(
    () => useArticleBulkActions({ folderFqn, selected, onChanged }),
    {
      wrapper: ({ children }: PropsWithChildren) => (
        <QueryClientProvider client={client}>{children}</QueryClientProvider>
      ),
    }
  );

  return { onChanged, result };
};

describe('useArticleBulkActions', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockPatch.mockResolvedValue({});
  });

  it('moves the others when one is refused, and says that it was', async () => {
    const refused = new Error('refused');
    mockPatch.mockImplementation((id: string) =>
      id === 'a' ? Promise.reject(refused) : Promise.resolve({})
    );
    const { onChanged, result } = renderActions([page('a'), page('b')], 'old');

    await act(() => result.current.move(page('new')));

    expect(onChanged).toHaveBeenCalledWith(['b']);
    expect(showErrorToast).toHaveBeenCalledWith(refused, expect.anything());
    expect(showSuccessToast).not.toHaveBeenCalled();
    expect(result.current.isApplying).toBe(false);
  });

  it('moves a sub-article with the article above it and not out of it', async () => {
    const { onChanged, result } = renderActions(
      [page('old.guide'), page('old.guide.chapter'), page('old.guidebook')],
      'old'
    );

    await act(() => result.current.move(page('new')));

    expect(mockPatch.mock.calls.map(([id]) => id)).toEqual([
      'old.guide',
      'old.guidebook',
    ]);
    expect(onChanged).toHaveBeenCalledWith([
      'old.guide',
      'old.guide.chapter',
      'old.guidebook',
    ]);
  });

  it('keeps moved articles in a list that is not of one folder', async () => {
    const { onChanged, result } = renderActions([page('a')]);

    await act(() => result.current.move(page('new')));

    expect(onChanged).toHaveBeenCalledWith([]);
    expect(showSuccessToast).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['a folder inside the open one', 'old.sub', []],
    ['a folder whose name only starts the same', 'older', ['a']],
  ])('after a move into %s', async (_, target, removed) => {
    const { onChanged, result } = renderActions([page('a')], 'old');

    await act(() => result.current.move(page(target)));

    expect(onChanged).toHaveBeenCalledWith(removed);
  });

  it('says nothing was moved when every article is already there', async () => {
    const { result } = renderActions([page('a')]);

    await act(() => result.current.move());

    expect(mockPatch).not.toHaveBeenCalled();
    expect(showSuccessToast).not.toHaveBeenCalled();
  });
});
