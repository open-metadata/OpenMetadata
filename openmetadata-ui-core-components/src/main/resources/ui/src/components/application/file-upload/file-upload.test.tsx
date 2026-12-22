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

import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { FileUploadDropZone } from './file-upload';

const HIGHLIGHT = 'tw:outline-brand';

const renderZone = (isDisabled?: boolean) => {
  render(<FileUploadDropZone isDisabled={isDisabled} />);
  const zone = screen.getByRole('button', { name: 'Click to upload' });

  return {
    zone,
    icon: zone.firstElementChild as HTMLElement,
    label: screen.getByText('Click to upload'),
  };
};

// Browsers fire dragenter on the element being entered before dragleave on
// the one being left; both bubble to the zone. No dragover follows, because
// dragover re-highlights the zone and would hide a highlight lost on the leave.
const moveDrag = (from: HTMLElement, to: HTMLElement) => {
  fireEvent.dragEnter(to);
  fireEvent.dragLeave(from);
};

describe('FileUploadDropZone', () => {
  it('keeps the highlight while a file moves over the icon and label inside the zone', () => {
    const { zone, icon, label } = renderZone();

    fireEvent.dragEnter(zone);
    fireEvent.dragOver(zone);

    expect(zone).toHaveClass(HIGHLIGHT);

    moveDrag(zone, icon);

    expect(zone).toHaveClass(HIGHLIGHT);

    moveDrag(icon, label);

    expect(zone).toHaveClass(HIGHLIGHT);
  });

  it('removes the highlight when the file leaves the zone', () => {
    const { zone, icon } = renderZone();

    fireEvent.dragEnter(zone);
    moveDrag(zone, icon);
    fireEvent.dragLeave(icon);

    expect(zone).not.toHaveClass(HIGHLIGHT);
  });

  it('removes the highlight on drop and starts the next drag fresh', () => {
    const { zone, icon } = renderZone();

    fireEvent.dragEnter(zone);
    fireEvent.dragEnter(icon);
    fireEvent.drop(icon, { dataTransfer: { files: [] } });

    expect(zone).not.toHaveClass(HIGHLIGHT);

    fireEvent.dragEnter(zone);
    fireEvent.dragLeave(zone);

    expect(zone).not.toHaveClass(HIGHLIGHT);
  });

  it('never highlights when disabled', () => {
    const { zone } = renderZone(true);

    fireEvent.dragEnter(zone);
    fireEvent.dragOver(zone);

    expect(zone).not.toHaveClass(HIGHLIGHT);
  });
});
