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

import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { ReactFlowProvider } from 'reactflow';
import CanvasControls from './CanvasControls';
import ContextPad from './ContextPad';
import ProcessPalette from './ProcessPalette';

const mockIsAppleDevice = jest.fn();

jest.mock('@react-aria/utils', () => ({
  ...jest.requireActual('@react-aria/utils'),
  isAppleDevice: () => mockIsAppleDevice(),
}));

jest.mock('react-i18next', () => ({
  ...jest.requireActual('react-i18next'),
  useTranslation: () => ({
    t: (key: string, options?: { label: string; shortcut: string }) =>
      key === 'label.with-shortcut'
        ? `${options?.label} (${options?.shortcut})`
        : key,
    i18n: { language: 'en-US', dir: () => 'ltr' },
  }),
}));

beforeEach(() => {
  jest.useFakeTimers();
  mockIsAppleDevice.mockReturnValue(true);
});

afterEach(() => {
  jest.useRealTimers();
});

/**
 * react-aria gates the first tooltip of a session behind a global warmup and
 * opens later ones immediately; hovering twice makes the assertion independent
 * of which side of that warmup a test lands on.
 */
const hoverForTooltip = async (element: HTMLElement) => {
  const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
  const settle = () =>
    act(async () => {
      jest.advanceTimersByTime(1000);
    });

  await user.hover(element);
  await settle();
  await user.unhover(element);
  await user.hover(element);
  await settle();

  return screen.getByRole('tooltip');
};

const renderControls = () =>
  render(
    <ReactFlowProvider>
      <CanvasControls
        edit={{
          canRedo: false,
          canUndo: false,
          isSnapOn: false,
          routing: 'orthogonal',
          onRedo: jest.fn(),
          onSnapChange: jest.fn(),
          onRoutingChange: jest.fn(),
          onUndo: jest.fn(),
        }}
        onFit={jest.fn()}
      />
    </ReactFlowProvider>
  );

describe('canvas zoom bar tooltips', () => {
  it('names undo with the Apple shortcut, on a disabled button too', async () => {
    renderControls();

    expect(
      await hoverForTooltip(screen.getByTestId('canvas-undo'))
    ).toHaveTextContent('label.undo (⌘Z)');
  });

  it('names redo with the Apple shortcut', async () => {
    renderControls();

    expect(
      await hoverForTooltip(screen.getByTestId('canvas-redo'))
    ).toHaveTextContent('label.redo (⇧⌘Z)');
  });

  it('names undo with the Ctrl shortcut off Apple devices', async () => {
    mockIsAppleDevice.mockReturnValue(false);
    renderControls();

    expect(
      await hoverForTooltip(screen.getByTestId('canvas-undo'))
    ).toHaveTextContent('label.undo (Ctrl+Z)');
  });

  it('says what the zoom level button does and keeps one button per control', async () => {
    renderControls();
    const level = screen.getByTestId('canvas-zoom-level');

    expect(await hoverForTooltip(level)).toHaveTextContent(
      'label.reset-to-100-percent'
    );
    expect(level).toHaveAccessibleName('label.reset-zoom');
    expect(screen.getAllByRole('button')).toHaveLength(8);
  });
});

describe('context pad tooltips', () => {
  const renderPad = () =>
    render(
      <ContextPad
        canConnect
        height={80}
        right={100}
        top={50}
        zoom={1}
        onAppend={jest.fn()}
        onConnect={jest.fn()}
        onDelete={jest.fn()}
        onHandleDown={jest.fn()}
      />
    );

  it('names the connect button "Connect to…" while its accessible name stays', async () => {
    renderPad();
    const connect = screen.getByTestId('pad-connect');

    expect(await hoverForTooltip(connect)).toHaveTextContent(
      'label.connect-to'
    );
    expect(connect).toHaveAccessibleName('label.connect');
  });

  it('names an append button', async () => {
    renderPad();

    expect(
      await hoverForTooltip(screen.getByTestId('pad-append-userTask'))
    ).toHaveTextContent('label.append-user-task');
  });
});

describe('palette entry tooltip', () => {
  it('tells the drag or click gesture and keeps the entry draggable', async () => {
    render(<ProcessPalette onAdd={jest.fn()} />);
    const entry = screen.getByTestId('palette-task');

    expect(await hoverForTooltip(entry)).toHaveTextContent(
      'message.bpmn-palette-entry-hint'
    );
    expect(entry).toHaveAttribute('draggable', 'true');
  });
});
