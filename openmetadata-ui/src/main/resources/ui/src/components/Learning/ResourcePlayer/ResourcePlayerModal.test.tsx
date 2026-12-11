/*
 *  Copyright 2024 Collate.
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

import { fireEvent, render, screen } from '@testing-library/react';
import {
  getLearningResourceById,
  LearningResource,
} from '../../../rest/learningResourceAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import {
  ResourcePlayer,
  ResourcePlayerModal,
} from './ResourcePlayerModal.component';
import { StorylaneTour } from './StorylaneTour.component';
import { VideoPlayer } from './VideoPlayer.component';

// The modal tests pass the list row, so a failed refetch falls back to it.
jest.mock('../../../rest/learningResourceAPI', () => ({
  getLearningResourceById: jest.fn().mockRejectedValue(new Error('offline')),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('./VideoPlayer.component', () => ({
  VideoPlayer: jest
    .fn()
    .mockImplementation(() => <div data-testid="video-player" />),
}));

jest.mock('./StorylaneTour.component', () => ({
  StorylaneTour: jest
    .fn()
    .mockImplementation(() => <div data-testid="storylane-tour" />),
}));

jest.mock('./PdfViewer', () => ({
  PdfViewer: jest
    .fn()
    .mockImplementation(() => <div data-testid="pdf-viewer" />),
}));

const mockOnClose = jest.fn();

const createMockResource = (
  resourceType: 'Video' | 'Storylane' | 'PDF',
  overrides?: Partial<LearningResource>
): LearningResource => ({
  id: 'test-id',
  name: 'test-resource',
  displayName: 'Test Resource',
  description: 'This is a test resource description',
  resourceType,
  source: { url: 'https://example.com/resource' },
  contexts: [{ pageId: 'glossary' }],
  categories: ['Discovery', 'DataGovernance'],
  estimatedDuration: 300,
  updatedAt: 1704067200000,
  ...overrides,
});

describe('ResourcePlayerModal', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('should render modal when open is true', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByText('Test Resource')).toBeInTheDocument();
  });

  it('should name the dialog after the resource for screen readers', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(
      screen.getByRole('dialog', { name: 'Test Resource' })
    ).toBeInTheDocument();
  });

  it('should not render modal content when open is false', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal
        open={false}
        resource={resource}
        onClose={mockOnClose}
      />
    );

    expect(screen.queryByText('Test Resource')).not.toBeInTheDocument();
  });

  it('should render VideoPlayer for Video resource type', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByTestId('video-player')).toBeInTheDocument();
  });

  it('should render StorylaneTour for Storylane resource type', () => {
    const resource = createMockResource('Storylane');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByTestId('storylane-tour')).toBeInTheDocument();
    expect(StorylaneTour).toHaveBeenCalledWith(
      { title: 'Test Resource', url: 'https://example.com/resource' },
      {}
    );
  });

  it('should title a Storylane tour by its name when it has no display name', () => {
    const resource = createMockResource('Storylane', {
      displayName: undefined,
    });
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(StorylaneTour).toHaveBeenCalledWith(
      expect.objectContaining({ title: 'test-resource' }),
      {}
    );
  });

  it('should render PdfViewer for PDF resource type', () => {
    const resource = createMockResource('PDF');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByTestId('pdf-viewer')).toBeInTheDocument();
  });

  it('should display formatted duration with min read for PDF', () => {
    const resource = createMockResource('PDF');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByText('5 label.min-read')).toBeInTheDocument();
  });

  it('should display resource description', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(
      screen.getByLabelText('This is a test resource description')
    ).toBeInTheDocument();
  });

  it('should display category tags', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByText('Discovery')).toBeInTheDocument();
    expect(screen.getByText('Governance')).toBeInTheDocument();
  });

  it('should display formatted duration with min watch for Video', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByText('5 label.min-watch')).toBeInTheDocument();
  });

  it('should call onClose when close button is clicked', () => {
    const resource = createMockResource('Video');
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    const closeButton = screen.getByRole('button', { name: /close/i });
    fireEvent.click(closeButton);

    expect(mockOnClose).toHaveBeenCalled();
  });

  it('should use resource name as fallback when displayName is not provided', () => {
    (VideoPlayer as jest.Mock).mockImplementationOnce(
      jest.requireActual('./VideoPlayer.component').VideoPlayer
    );
    const resource = createMockResource('Video', {
      displayName: undefined,
      source: { url: 'https://www.youtube.com/watch?v=dQw4w9WgXcQ' },
    });
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByText('test-resource')).toBeInTheDocument();
    expect(screen.getByTitle('test-resource')).toHaveAttribute(
      'src',
      expect.stringContaining('https://www.youtube.com/embed/dQw4w9WgXcQ')
    );
  });

  it('should display all category tags when more than 3 categories', () => {
    const resource = createMockResource('Video', {
      categories: [
        'Discovery',
        'DataGovernance',
        'Observability',
        'DataQuality',
        'Administration',
      ],
    });
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.getByText('Discovery')).toBeInTheDocument();
    expect(screen.getByText('Governance')).toBeInTheDocument();
    expect(screen.getByText('Observability')).toBeInTheDocument();
    expect(screen.getByText('Data Quality')).toBeInTheDocument();
    expect(screen.getByText('Admin')).toBeInTheDocument();
  });

  it('should not display duration when not provided', () => {
    const resource = createMockResource('Video', {
      estimatedDuration: undefined,
    });
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(screen.queryByText(/label.min-watch/)).not.toBeInTheDocument();
  });

  it('should not display description section when description is not provided', () => {
    const resource = createMockResource('Video', {
      description: undefined,
    });
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(
      screen.queryByLabelText(/test resource description/i)
    ).not.toBeInTheDocument();
  });

  it('should display unsupported message for unknown resource type', () => {
    const resource = createMockResource('Video', {
      resourceType: 'UnknownType' as 'Video',
    });
    render(
      <ResourcePlayerModal open resource={resource} onClose={mockOnClose} />
    );

    expect(
      screen.getByText('message.unsupported-resource-type')
    ).toBeInTheDocument();
  });
});

describe('ResourcePlayer without a list row (settings sub-page)', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('shows the resource once fetched', async () => {
    (getLearningResourceById as jest.Mock).mockResolvedValueOnce(
      createMockResource('Video')
    );
    render(<ResourcePlayer resourceId="test-id" />);

    expect(await screen.findByText('Test Resource')).toBeInTheDocument();
    expect(screen.getByTestId('video-player')).toBeInTheDocument();
  });

  it('shows a not-found state and a toast instead of loading forever when the fetch fails', async () => {
    (getLearningResourceById as jest.Mock).mockRejectedValueOnce(
      new Error('404')
    );
    render(<ResourcePlayer resourceId="missing-id" />);

    expect(await screen.findByTestId('resource-not-found')).toBeInTheDocument();
    expect(showErrorToast).toHaveBeenCalled();
  });
});
