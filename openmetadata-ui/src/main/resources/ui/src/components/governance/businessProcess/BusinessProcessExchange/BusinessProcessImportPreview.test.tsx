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
  CatalogLanguage,
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import { ImportSummary } from './bpmnImport.utils';
import BusinessProcessImportPreview from './BusinessProcessImportPreview';

const renderPreview = async (
  language: CatalogLanguage,
  counts: Partial<ImportSummary>
) => {
  await mockCatalogTranslation(language);

  return render(
    <BusinessProcessImportPreview
      summary={{
        elements: 1,
        flows: 1,
        hasLayout: true,
        keptElements: 0,
        ...counts,
      }}
    />
  );
};

afterEach(restoreKeyTranslation);

describe('BusinessProcessImportPreview counts', () => {
  it.each([
    [1, 1, '1 element · 1 flow · layout included'],
    [2, 3, '2 elements · 3 flows · layout included'],
  ])(
    'reads %i elements and %i flows in English',
    async (elements, flows, expected) => {
      await renderPreview('en-US', { elements, flows });

      expect(screen.getByText(expected)).toBeInTheDocument();
    }
  );

  it.each([
    [1, '1 element is kept in the file but cannot be edited here'],
    [2, '2 elements are kept in the file but cannot be edited here'],
  ])('reads %i kept elements in English', async (keptElements, expected) => {
    await renderPreview('en-US', { keptElements });

    expect(screen.getByText(expected)).toBeInTheDocument();
  });

  it.each([
    [1, 1, '1 элемент · 1 поток · раскладка включена'],
    [3, 3, '3 элемента · 3 потока · раскладка включена'],
    [5, 5, '5 элементов · 5 потоков · раскладка включена'],
  ])(
    'reads %i elements and %i flows in Russian',
    async (elements, flows, expected) => {
      await renderPreview('ru-RU', { elements, flows });

      expect(screen.getByText(expected)).toBeInTheDocument();
    }
  );

  it.each([
    [1, '1 элемент сохранён в файле, но недоступен для редактирования здесь'],
    [3, '3 элемента сохранены в файле, но недоступны для редактирования здесь'],
    [
      5,
      '5 элементов сохранены в файле, но недоступны для редактирования здесь',
    ],
  ])('reads %i kept elements in Russian', async (keptElements, expected) => {
    await renderPreview('ru-RU', { keptElements });

    expect(screen.getByText(expected)).toBeInTheDocument();
  });
});
