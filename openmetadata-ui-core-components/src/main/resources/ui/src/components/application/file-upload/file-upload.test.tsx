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
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { FileUploadDropZone } from './file-upload';

const renderDropZone = (props = {}) =>
  render(
    <FileUploadDropZone
      clickToUploadLabel="Click to upload"
      data-testid="zone"
      input-data-testid="zone-input"
      orDragAndDropLabel="or drag and drop"
      {...props}
    />
  );

const dropFiles = (files: File[]) =>
  fireEvent.drop(screen.getByTestId('zone'), {
    dataTransfer: { files },
  });

describe('FileUploadDropZone', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('keeps the file input outside the element with role button', () => {
    renderDropZone();

    const zone = screen.getByTestId('zone');
    const input = screen.getByTestId('zone-input');

    expect(zone).toHaveAttribute('role', 'button');
    expect(input).toHaveAttribute('type', 'file');
    expect(zone.contains(input)).toBe(false);
    expect(zone.querySelector('input, button, a, select, textarea')).toBeNull();
  });

  it('opens the picker on click, Enter and Space, once each', async () => {
    const user = userEvent.setup();
    const click = vi.spyOn(HTMLInputElement.prototype, 'click');
    renderDropZone();

    await user.click(screen.getByTestId('zone'));
    expect(click).toHaveBeenCalledTimes(1);

    screen.getByTestId('zone').focus();
    await user.keyboard('{Enter}');
    expect(click).toHaveBeenCalledTimes(2);

    await user.keyboard(' ');
    expect(click).toHaveBeenCalledTimes(3);
  });

  it('does not open the picker when disabled', async () => {
    const user = userEvent.setup();
    const click = vi.spyOn(HTMLInputElement.prototype, 'click');
    renderDropZone({ isDisabled: true });

    await user.click(screen.getByTestId('zone'));

    expect(click).not.toHaveBeenCalled();
    expect(screen.getByTestId('zone')).toHaveAttribute('tabindex', '-1');
  });

  it('hands files picked through the input to onDropFiles', async () => {
    const user = userEvent.setup();
    const onDropFiles = vi.fn();
    renderDropZone({ onDropFiles });

    await user.upload(
      screen.getByTestId('zone-input'),
      new File(['<xml/>'], 'p.bpmn', { type: 'text/xml' })
    );

    expect(onDropFiles).toHaveBeenCalledTimes(1);
    expect(onDropFiles.mock.calls[0][0][0].name).toBe('p.bpmn');
  });

  it('accepts a dropped file and rejects a file of another type', () => {
    const onDropFiles = vi.fn();
    const onDropUnacceptedFiles = vi.fn();
    renderDropZone({ accept: '.bpmn', onDropFiles, onDropUnacceptedFiles });

    dropFiles([new File(['x'], 'a.bpmn')]);
    dropFiles([new File(['x'], 'a.png')]);

    expect(onDropFiles.mock.calls[0][0][0].name).toBe('a.bpmn');
    expect(onDropUnacceptedFiles.mock.calls[0][0][0].name).toBe('a.png');
  });

  it('reports a dropped file over the size limit', () => {
    const onDropFiles = vi.fn();
    const onSizeLimitExceed = vi.fn();
    renderDropZone({ maxSize: 3, onDropFiles, onSizeLimitExceed });

    dropFiles([new File(['too big'], 'big.bpmn')]);

    expect(onSizeLimitExceed.mock.calls[0][0][0].name).toBe('big.bpmn');
    expect(onDropFiles).not.toHaveBeenCalled();
  });

  it('describes the zone by its hint, so the size limit is announced with the name', () => {
    renderDropZone({ hint: 'up to 5 MB' });

    const zone = screen.getByRole('button', { name: 'Click to upload' });

    expect(zone).toHaveAccessibleDescription('up to 5 MB');
  });

  it('has no description when there is no hint', () => {
    renderDropZone();

    expect(screen.getByTestId('zone')).not.toHaveAttribute('aria-describedby');
  });

  it('draws focus around the zone for keyboard focus only, with the border kept on ::after', async () => {
    const user = userEvent.setup();
    renderDropZone();
    const zone = screen.getByTestId('zone');

    expect(zone.className).not.toContain('tw:outline-2');

    await user.tab();

    expect(zone).toHaveFocus();
    expect(zone.className).toContain('tw:outline-2');
    expect(zone.className).toContain('tw:after:outline-secondary');

    await user.tab();

    expect(zone.className).not.toContain('tw:outline-2');

    await user.click(zone);

    expect(zone.className).not.toContain('tw:outline-2');
  });
});
