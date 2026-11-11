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
import i18next, { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import ruRU from '../../locale/languages/ru-ru.json';
import { getInitOptions } from '../../utils/i18next/i18nextUtil';

const CATALOGS = { 'en-US': undefined, 'ru-RU': ruRU } as const;

export type CatalogLanguage = keyof typeof CATALOGS;

const keyTranslation = (useTranslation as jest.Mock).getMockImplementation();

/**
 * Makes useTranslation return the real application catalog for one language,
 * for a test that asserts the wording a user reads. The global mock in
 * setupTests.js returns the key instead; call restoreKeyTranslation afterwards.
 */
export const mockCatalogTranslation = async (
  language: CatalogLanguage
): Promise<TFunction> => {
  const instance = i18next.createInstance();
  await instance.init({ ...getInitOptions(), lng: language });
  const catalog = CATALOGS[language];
  if (catalog) {
    instance.addResourceBundle(language, 'translation', catalog);
  }
  (useTranslation as jest.Mock).mockReturnValue({
    t: instance.t.bind(instance),
    i18n: instance,
  });

  return instance.t.bind(instance);
};

export const restoreKeyTranslation = () =>
  (useTranslation as jest.Mock).mockImplementation(keyTranslation);
