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

import { createEvent, fireEvent, render, screen } from '@testing-library/react';
import BusinessProcessImportDropZone from './BusinessProcessImportDropZone';

const dragLeave = (zone: HTMLElement, relatedTarget: EventTarget) => {
  const event = createEvent.dragLeave(zone);
  Object.defineProperty(event, 'relatedTarget', { value: relatedTarget });
  fireEvent(zone, event);
};

const HOVER_CLASS = 'tw:bg-utility-brand-50';

describe('BusinessProcessImportDropZone drag state', () => {
  const renderZone = () => {
    render(
      <BusinessProcessImportDropZone
        accept=".bpmn"
        hint="hint"
        onFile={jest.fn()}
      />
    );

    return screen.getByTestId('business-process-import-dropzone');
  };

  it('keeps the hover state while the pointer crosses the zone’s own children', () => {
    const zone = renderZone();
    fireEvent.dragOver(zone);

    dragLeave(zone, screen.getByText('hint'));

    expect(zone).toHaveClass(HOVER_CLASS);
  });

  it('drops the hover state when the pointer leaves the zone', () => {
    const zone = renderZone();
    fireEvent.dragOver(zone);

    dragLeave(zone, document.body);

    expect(zone.className.split(' ')).not.toContain(HOVER_CLASS);
  });
});
