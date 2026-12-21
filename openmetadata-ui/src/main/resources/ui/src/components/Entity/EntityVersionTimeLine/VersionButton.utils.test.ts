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
import { KeyboardEvent } from 'react';
import { getInteractiveProps } from './VersionButton.utils';

const keyDown = (key: string, fromChild = false) => {
  const row = {};
  const event = {
    key,
    currentTarget: row,
    target: fromChild ? {} : row,
    preventDefault: jest.fn(),
  } as unknown as KeyboardEvent;

  return event;
};

describe('getInteractiveProps', () => {
  it('returns no props for a read-only row', () => {
    expect(getInteractiveProps()).toEqual({});
  });

  it('makes the row a focusable button that selects on click', () => {
    const select = jest.fn();
    const props = getInteractiveProps(select);

    expect(props).toMatchObject({ role: 'button', tabIndex: 0 });

    props.onClick?.();

    expect(select).toHaveBeenCalledTimes(1);
  });

  it.each(['Enter', ' '])(
    'selects on %p and prevents the default scroll',
    (key) => {
      const select = jest.fn();
      const event = keyDown(key);

      getInteractiveProps(select).onKeyDown?.(event);

      expect(select).toHaveBeenCalledTimes(1);
      expect(event.preventDefault).toHaveBeenCalled();
    }
  );

  it('ignores other keys and keys from nested controls', () => {
    const select = jest.fn();
    const { onKeyDown } = getInteractiveProps(select);

    onKeyDown?.(keyDown('a'));
    onKeyDown?.(keyDown('Enter', true));

    expect(select).not.toHaveBeenCalled();
  });
});
