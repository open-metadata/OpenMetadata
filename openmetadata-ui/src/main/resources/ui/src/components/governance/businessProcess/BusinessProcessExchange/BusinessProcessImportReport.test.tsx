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
import { ImportedAsset } from './bpmnImport.utils';
import BusinessProcessImportReport from './BusinessProcessImportReport';

const assets = (count: number): ImportedAsset[] =>
  Array.from({ length: count }, (_, index) => ({
    elementId: `Task_${index}`,
    type: 'table',
    fullyQualifiedName: `svc.db.sch.t${index}`,
  }));

const renderReport = async (
  language: CatalogLanguage,
  counts: { unresolved?: number; refused?: number }
) => {
  await mockCatalogTranslation(language);

  return render(
    <BusinessProcessImportReport
      report={{
        unresolved: assets(counts.unresolved ?? 0),
        refused: assets(counts.refused ?? 0),
      }}
    />
  );
};

afterEach(restoreKeyTranslation);

describe('BusinessProcessImportReport counts', () => {
  it.each([
    [1, '1 asset was not found'],
    [2, '2 assets were not found'],
  ])('reads %i unresolved assets in English', async (unresolved, expected) => {
    await renderReport('en-US', { unresolved });

    expect(screen.getByText(expected)).toBeInTheDocument();
  });

  it.each([
    [1, '1 link was refused. You may lack permission to edit it.'],
    [2, '2 links were refused. You may lack permission to edit them.'],
  ])('reads %i refused links in English', async (refused, expected) => {
    await renderReport('en-US', { refused });

    expect(screen.getByText(expected)).toBeInTheDocument();
  });

  it.each([
    [1, 'Не найден 1 актив'],
    [3, 'Не найдено 3 актива'],
    [5, 'Не найдено 5 активов'],
  ])('reads %i unresolved assets in Russian', async (unresolved, expected) => {
    await renderReport('ru-RU', { unresolved });

    expect(screen.getByText(expected)).toBeInTheDocument();
  });

  it.each([
    [1, 'Отклонена 1 связь. Возможно, у вас нет прав на её изменение.'],
    [3, 'Отклонено 3 связи. Возможно, у вас нет прав на их изменение.'],
    [5, 'Отклонено 5 связей. Возможно, у вас нет прав на их изменение.'],
  ])('reads %i refused links in Russian', async (refused, expected) => {
    await renderReport('ru-RU', { refused });

    expect(screen.getByText(expected)).toBeInTheDocument();
  });
});
