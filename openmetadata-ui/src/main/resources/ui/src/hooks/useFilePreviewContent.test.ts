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

import { renderHook, waitFor } from '@testing-library/react';
import { ContextFile } from '../generated/entity/data/contextFile';
import { downloadDriveFile } from '../rest/assetAPI';
import { useFilePreviewContent } from './useFilePreviewContent';

jest.mock('../rest/assetAPI', () => ({ downloadDriveFile: jest.fn() }));

const FILE = {
  id: 'file-1',
  name: 'policy.txt',
  headContentId: 'content-1',
} as ContextFile;

describe('useFilePreviewContent', () => {
  it('downloads again only when the file has other content', async () => {
    (downloadDriveFile as jest.Mock).mockResolvedValue(new Blob(['text']));
    const { result, rerender } = renderHook(
      (file: ContextFile) => useFilePreviewContent(file),
      { initialProps: FILE }
    );
    await waitFor(() => expect(result.current.status).toBe('ready'));

    rerender({ ...FILE, memoryCount: 3 });

    expect(result.current.status).toBe('ready');
    expect(downloadDriveFile).toHaveBeenCalledTimes(1);

    rerender({ ...FILE, headContentId: 'content-2' });
    await waitFor(() => expect(result.current.status).toBe('ready'));

    expect(downloadDriveFile).toHaveBeenCalledTimes(2);
  });
});
