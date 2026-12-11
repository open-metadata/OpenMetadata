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
import { VideoPlayer } from './VideoPlayer.component';

const renderVideo = (url: string) =>
  render(<VideoPlayer title="Test Video" url={url} />);

describe('VideoPlayer', () => {
  it('should render loading spinner initially', () => {
    renderVideo('https://www.youtube.com/watch?v=dQw4w9WgXcQ');

    expect(screen.queryByTestId('loader')).toBeInTheDocument();
  });

  it('should render iframe with correct YouTube embed URL', () => {
    renderVideo('https://www.youtube.com/watch?v=dQw4w9WgXcQ');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe).toBeInTheDocument();
    expect(iframe.getAttribute('src')).toContain(
      'https://www.youtube.com/embed/dQw4w9WgXcQ'
    );
  });

  it('should handle YouTube short URL format', () => {
    renderVideo('https://youtu.be/dQw4w9WgXcQ');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe.getAttribute('src')).toContain(
      'https://www.youtube.com/embed/dQw4w9WgXcQ'
    );
  });

  it('should preserve YouTube embed URL as-is', () => {
    renderVideo('https://www.youtube.com/embed/dQw4w9WgXcQ');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe.getAttribute('src')).toBe(
      'https://www.youtube.com/embed/dQw4w9WgXcQ'
    );
  });

  it('should handle Vimeo URL format', () => {
    renderVideo('https://vimeo.com/123456789');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe.getAttribute('src')).toBe(
      'https://player.vimeo.com/video/123456789'
    );
  });

  it('should handle Vimeo player URL format', () => {
    renderVideo('https://player.vimeo.com/video/123456789');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe.getAttribute('src')).toBe(
      'https://player.vimeo.com/video/123456789'
    );
  });

  it('should use original URL for unknown video providers', () => {
    renderVideo('https://example.com/video.mp4');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe.getAttribute('src')).toBe('https://example.com/video.mp4');
  });

  it('should have sandbox attribute for security', () => {
    renderVideo('https://www.youtube.com/watch?v=dQw4w9WgXcQ');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe.getAttribute('sandbox')).toBe(
      'allow-scripts allow-same-origin allow-presentation allow-popups'
    );
  });

  it('should hide loading spinner after iframe loads', () => {
    renderVideo('https://www.youtube.com/watch?v=dQw4w9WgXcQ');

    const iframe = screen.getByTitle('Test Video');
    fireEvent.load(iframe);

    expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
  });

  it('should show the invalid-URL state, not a frame, for a URL that does not parse', () => {
    renderVideo('not-a-valid-url');

    expect(screen.getByText('label.invalid-url')).toBeInTheDocument();
    expect(screen.queryByTitle('Test Video')).not.toBeInTheDocument();
  });

  it.each([
    'javascript:alert(document.domain)',
    'data:text/html,<script>alert(1)</script>',
    `${window.location.origin}/settings`,
  ])(
    'should never load a non-web or same-origin URL into the frame: %s',
    (url) => {
      const { container } = render(
        <VideoPlayer title="Test Video" url={url} />
      );

      expect(container.querySelector('iframe')).toBeNull();
      expect(screen.getByText('label.invalid-url')).toBeInTheDocument();
    }
  );

  it('should reject URLs with youtube.com in path but different host', () => {
    renderVideo('https://malicious-site.com/youtube.com/watch?v=abc123');

    const iframe = screen.getByTitle('Test Video');

    expect(iframe.getAttribute('src')).toBe(
      'https://malicious-site.com/youtube.com/watch?v=abc123'
    );
  });
});
