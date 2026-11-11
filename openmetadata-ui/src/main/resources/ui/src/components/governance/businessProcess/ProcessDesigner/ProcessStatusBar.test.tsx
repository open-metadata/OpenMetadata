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
import { render, screen } from '@testing-library/react';
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import ProcessStatusBar from './ProcessStatusBar';

const renderBar = (elementCount: number, flowCount: number) =>
  render(
    <ProcessStatusBar
      elementCount={elementCount}
      flowCount={flowCount}
      isIssueListOpen={false}
      nameOf={() => undefined}
      onIssueListOpenChange={jest.fn()}
      onSelectIssue={jest.fn()}
    />
  );

afterEach(restoreKeyTranslation);

describe('ProcessStatusBar counts', () => {
  it.each([
    ['en-US', 1, 1, '1 element · 1 flow'],
    ['en-US', 2, 3, '2 elements · 3 flows'],
    ['ru-RU', 1, 1, '1 элемент · 1 поток'],
    ['ru-RU', 3, 3, '3 элемента · 3 потока'],
    ['ru-RU', 5, 5, '5 элементов · 5 потоков'],
  ] as const)(
    'reads %s with %i elements and %i flows',
    async (language, elements, flows, expected) => {
      await mockCatalogTranslation(language);
      renderBar(elements, flows);

      expect(screen.getByText(expected)).toBeInTheDocument();
    }
  );
});
