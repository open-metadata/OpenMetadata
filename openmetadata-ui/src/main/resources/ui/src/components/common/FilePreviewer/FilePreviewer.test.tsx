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

import { render, screen, waitFor } from '@testing-library/react';
import { FileType } from '../../../generated/entity/data/contextFile';
import FilePreviewer from './FilePreviewer';

const createObjectURL = jest.fn(() => 'blob:x');
const revokeObjectURL = jest.fn();

beforeAll(() => {
  (URL as unknown as { createObjectURL: unknown }).createObjectURL =
    createObjectURL;
  (URL as unknown as { revokeObjectURL: unknown }).revokeObjectURL =
    revokeObjectURL;
});

describe('FilePreviewer', () => {
  it('renders the image renderer for png and revokes url on unmount', async () => {
    const { unmount } = render(
      <FilePreviewer
        content={new Blob()}
        fileExtension="png"
        fileName="a.png"
        mimeType="image/png"
      />
    );
    await waitFor(() => expect(screen.getByRole('img')).toBeInTheDocument());
    unmount();

    expect(revokeObjectURL).toHaveBeenCalledWith('blob:x');
  });

  it('renders svg through the image renderer with sanitized image/svg+xml blob', async () => {
    createObjectURL.mockClear();
    render(
      <FilePreviewer
        content={
          new Blob(
            [
              '<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script><rect width="10" height="10"/></svg>',
            ],
            { type: 'application/octet-stream' }
          )
        }
        fileExtension="svg"
        fileType={FileType.Other}
        mimeType="application/octet-stream"
      />
    );

    expect(await screen.findByRole('img')).toBeInTheDocument();

    const createdBlob = createObjectURL.mock.calls[0]?.[0] as Blob;

    expect(createdBlob.type).toBe('image/svg+xml');
    expect(await createdBlob.text()).not.toContain('script');
  });

  it('forces application/octet-stream on non-image blob urls to prevent same-origin XSS', async () => {
    createObjectURL.mockClear();
    render(
      <FilePreviewer
        content={
          new Blob(['<html><script>alert(1)</script></html>'], {
            type: 'application/xhtml+xml',
          })
        }
        fileExtension="bin"
        fileName="evil.bin"
        fileType={FileType.Other}
        mimeType="application/xhtml+xml"
      />
    );

    expect(await screen.findByText('label.download')).toBeInTheDocument();

    const createdBlob = createObjectURL.mock.calls[0]?.[0] as Blob;

    expect(createdBlob.type).toBe('application/octet-stream');
  });
});
