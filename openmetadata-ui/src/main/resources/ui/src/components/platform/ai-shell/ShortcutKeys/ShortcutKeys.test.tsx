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
import {
  KeyboardAlt,
  KeyboardCommand,
  KeyboardK,
} from '@openmetadata/ui-core-components/icons';
import { render } from '@testing-library/react';
import ShortcutKeys from './ShortcutKeys';

describe('ShortcutKeys', () => {
  it('draws every key as an icon, in order, at one scale', () => {
    const { container } = render(
      <ShortcutKeys keys={[KeyboardAlt, KeyboardCommand, KeyboardK]} />
    );
    const icons = container.querySelectorAll('kbd svg');

    expect(icons).toHaveLength(3);
    expect(icons[0]).toHaveAttribute('viewBox', '0 0 20 17');

    icons.forEach((icon) => {
      expect(icon).toHaveAttribute('width', '12');
      expect(icon).not.toHaveAttribute('height');
    });
  });
});
