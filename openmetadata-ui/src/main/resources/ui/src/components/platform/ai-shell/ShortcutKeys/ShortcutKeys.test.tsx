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
import { KeyboardCommand } from '@openmetadata/ui-core-components/icons';
import { render } from '@testing-library/react';
import ShortcutKeys from './ShortcutKeys';

describe('ShortcutKeys', () => {
  it('draws symbol keys as icons and letters as text, in order', () => {
    const { container } = render(
      <ShortcutKeys keys={[KeyboardCommand, 'K']} />
    );
    const kbd = container.querySelector('kbd');

    expect(kbd?.children[0].tagName).toBe('svg');
    expect(kbd?.children[1]).toHaveTextContent('K');
  });

  it('renders named keys as text', () => {
    const { container } = render(<ShortcutKeys keys={['ctrl', 'alt', 'A']} />);

    expect(container.querySelector('svg')).toBeNull();
    expect(container.querySelector('kbd')).toHaveTextContent('ctrlaltA');
  });
});
