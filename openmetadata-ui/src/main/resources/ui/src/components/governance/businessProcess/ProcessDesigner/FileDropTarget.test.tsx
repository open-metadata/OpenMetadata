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
import FileDropTarget from './FileDropTarget';

const OUTLINE = 'tw:outline-dashed';

describe('FileDropTarget', () => {
  const renderTarget = () =>
    render(
      <FileDropTarget className="area" onDropFile={jest.fn()}>
        <span>canvas</span>
      </FileDropTarget>
    );
  const area = () => screen.getByText('canvas').parentElement as HTMLElement;

  it('outlines the area while a file is dragged over it', () => {
    renderTarget();
    fireEvent.dragOver(area(), { dataTransfer: { types: ['Files'] } });

    expect(area().className).toContain(OUTLINE);
  });

  it('shows no outline for a palette item dragged over it', () => {
    renderTarget();
    fireEvent.dragOver(area(), {
      dataTransfer: { types: ['application/x-bpmn-kind'] },
    });

    expect(area().className).not.toContain(OUTLINE);
  });

  it('removes the outline when the file leaves', () => {
    renderTarget();
    fireEvent.dragOver(area(), { dataTransfer: { types: ['Files'] } });
    fireEvent.dragLeave(area());

    expect(area().className).not.toContain(OUTLINE);
  });
});
