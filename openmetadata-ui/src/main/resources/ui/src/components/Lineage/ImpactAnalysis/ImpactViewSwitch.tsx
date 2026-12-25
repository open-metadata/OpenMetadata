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
import { ButtonGroup, ButtonGroupItem } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { ImpactView } from './ImpactAnalysis.types';

interface ImpactViewSwitchProps {
  view: ImpactView;
  onChange: (changes: { view: ImpactView }) => void;
}

const ImpactViewSwitch = ({ view, onChange }: ImpactViewSwitchProps) => {
  const { t } = useTranslation();

  return (
    <ButtonGroup
      disallowEmptySelection
      aria-label={t('label.view')}
      selectedKeys={new Set([view])}
      selectionMode="single"
      size="sm"
      onSelectionChange={([chosen]) => {
        if (chosen) {
          onChange({ view: chosen as ImpactView });
        }
      }}>
      <ButtonGroupItem id={ImpactView.Table}>
        {t('label.table')}
      </ButtonGroupItem>
      <ButtonGroupItem id={ImpactView.Graph}>
        {t('label.graph')}
      </ButtonGroupItem>
    </ButtonGroup>
  );
};

export default ImpactViewSwitch;
