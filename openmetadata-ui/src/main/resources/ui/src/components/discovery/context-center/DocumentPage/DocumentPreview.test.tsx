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
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import DocumentPreview from './DocumentPreview';

const mockFilePreviewer = jest.fn((_props: Record<string, unknown>) => (
  <div>previewer</div>
));

jest.mock('../../../common/FilePreviewer/FilePreviewer', () => ({
  __esModule: true,
  default: (props: Record<string, unknown>) => mockFilePreviewer(props),
}));

jest.mock('../../../common/Loader/Loader', () => ({
  __esModule: true,
  default: () => <div data-testid="loader" />,
}));

const mockUseFilePreviewContent = jest.fn();

jest.mock('../../../../hooks/useFilePreviewContent', () => ({
  useFilePreviewContent: (...args: unknown[]) =>
    mockUseFilePreviewContent(...args),
}));

jest.mock('../../../../utils/ContextCenterPureUtils', () => ({
  handleAssetDownload: jest.fn(),
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  Box: jest.fn(
    ({
      children,
      className,
      'data-testid': testId,
    }: {
      children: React.ReactNode;
      className?: string;
      'data-testid'?: string;
    }) => (
      <div className={className} data-testid={testId}>
        {children}
      </div>
    )
  ),
  Button: jest.fn(
    ({
      children,
      onClick,
    }: {
      children: React.ReactNode;
      onClick?: () => void;
    }) => <button onClick={onClick}>{children}</button>
  ),
  ButtonUtility: jest.fn(
    ({ 'data-testid': testId }: { 'data-testid'?: string }) => (
      <button data-testid={testId}>btn</button>
    )
  ),
  Typography: jest.fn(({ children }: { children: React.ReactNode }) => (
    <span>{children}</span>
  )),
}));

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  ZoomIn: jest.fn(() => null),
  ZoomOut: jest.fn(() => null),
}));

const baseFile: ContextFile = {
  id: 'file-1',
  name: 'report.pdf',
  fileSize: 1024,
};

describe('DocumentPreview', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUseFilePreviewContent.mockReturnValue({
      status: 'ready',
      blob: new Blob(['hi']),
    });
  });

  it('passes file.name (not displayName) as fileName to FilePreviewer', () => {
    const file: ContextFile = {
      ...baseFile,
      displayName: 'Quarterly Report',
    };

    render(<DocumentPreview file={file} />);

    expect(mockFilePreviewer).toHaveBeenCalledWith(
      expect.objectContaining({ fileName: 'report.pdf' })
    );
    expect(mockFilePreviewer).not.toHaveBeenCalledWith(
      expect.objectContaining({ fileName: 'Quarterly Report' })
    );
  });

  it('resolves isPicture as true for a PDF via file.name when fileExtension is missing', () => {
    const file: ContextFile = {
      ...baseFile,
      displayName: 'Quarterly Report',
    };

    render(<DocumentPreview file={file} />);

    // isPicture is true for PDFs, so the content wrapper gets a width style.
    const content = screen.getByTestId('document-preview-content');

    expect(content.getAttribute('style')).toContain('width');
  });

  it('does not set the picture width for an unsupported title-only fileName', () => {
    // A file whose name also has no extension — truly unclassifiable.
    const file: ContextFile = {
      ...baseFile,
      name: 'QuarterlyReport',
      displayName: 'Quarterly Report',
    };

    render(<DocumentPreview file={file} />);

    const content = screen.getByTestId('document-preview-content');

    expect(content.getAttribute('style') ?? '').not.toContain('width');
  });
});
