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

import { Tabs } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { PersonaListType } from './Personas.types';
import {
  customPersonaCountQuery,
  prebuiltPersonasQuery,
} from './prebuiltPersona.queries';

interface PersonaTypeTabsProps {
  selectedType: PersonaListType;
  onChange: (type: PersonaListType) => void;
}

const PersonaTypeTabs = ({ selectedType, onChange }: PersonaTypeTabsProps) => {
  const { t } = useTranslation();
  const { data: customCount } = useQuery(customPersonaCountQuery);
  const { data: prebuiltPersonas } = useQuery(prebuiltPersonasQuery);

  return (
    <Tabs
      selectedKey={selectedType}
      onSelectionChange={(key) => onChange(key as PersonaListType)}>
      <Tabs.List
        aria-label={t('label.persona-plural')}
        size="sm"
        type="underline">
        <Tabs.Item
          badge={customCount}
          data-testid="persona-tab-custom"
          id="custom"
          label={t('label.custom')}
        />
        <Tabs.Item
          badge={prebuiltPersonas?.length}
          data-testid="persona-tab-prebuilt"
          id="prebuilt"
          label={t('label.prebuilt')}
        />
      </Tabs.List>
    </Tabs>
  );
};

export default PersonaTypeTabs;
