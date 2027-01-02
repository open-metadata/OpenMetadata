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
import { Button } from '@openmetadata/ui-core-components';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, test } from 'vitest';
import { render } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';

const decoration = (testId: string) =>
  getComputedStyle(page.getByTestId(testId).element()).textDecorationLine;

const colour = (testId: string) =>
  getComputedStyle(page.getByTestId(testId).element()).color;

describe('app-wide anchor hover styles', () => {
  test('a core Button rendered as a link keeps its own hover styles', async () => {
    await render(
      <MemoryRouter>
        <Button color="primary" data-testid="primary-link" href="/a">
          Primary
        </Button>
        <Button color="secondary" data-testid="secondary-link" href="/b">
          Secondary
        </Button>
      </MemoryRouter>
    );
    const primaryColour = colour('primary-link');

    await userEvent.hover(page.getByTestId('primary-link'));

    expect(decoration('primary-link')).toBe('none');
    expect(colour('primary-link')).toBe(primaryColour);

    await userEvent.hover(page.getByTestId('secondary-link'));

    expect(decoration('secondary-link')).toBe('none');
  });

  test('a plain link still underlines on hover', async () => {
    await render(
      <a data-testid="plain-link" href="/c">
        Plain
      </a>
    );

    await userEvent.hover(page.getByTestId('plain-link'));

    expect(decoration('plain-link')).toBe('underline');
  });
});
