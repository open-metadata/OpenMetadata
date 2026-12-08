/*
 *  Copyright 2025 Collate.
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
import { dump } from 'js-yaml';
import { lazy, useMemo } from 'react';
import { CSMode } from '../../../enums/codemirror.enum';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { getUpdatedContractDetails } from '../../../utils/DataContract/DataContractUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';

const SchemaEditor = withSuspenseFallback(
  lazy(() => import('../../Database/SchemaEditor/SchemaEditor'))
);

const ContractYaml = ({ contract }: { contract: DataContract }) => {
  const schemaEditorValue = useMemo(() => {
    return dump(getUpdatedContractDetails(contract, contract));
  }, [contract]);

  return (
    <div className="contract-yaml-container tw:w-full">
      <SchemaEditor
        className="contract-yaml-schema-editor tw:overflow-hidden tw:rounded-xl tw:border tw:border-secondary"
        editorClass="custom-entity-schema"
        mode={{ name: CSMode.YAML }}
        value={schemaEditorValue}
      />
    </div>
  );
};

export default ContractYaml;
