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
import { uuid } from './common';

export interface CustomPropertyDetails {
  name: string;
  description: string;
  propertyType: {
    name: string;
    type: string;
    id: string;
  };
  customPropertyConfig?: {
    config:
      | string
      | string[]
      | { values: string[]; multiSelect: boolean }
      | { columns: string[] };
  };
}

export interface CPASTestData {
  types: { name: string; id: string }[];
  cpMetadataType: { name: string; id: string };
  createdCPData: CustomPropertyDetails[];
}

export const getCustomPropertyCreationData = (types: CPASTestData['types']) => {
  const namePrefix = `cp-${uuid()}-`;
  const typeIdMapping = types.reduce((acc, type) => {
    acc[type.name] = type.id;

    return acc;
  }, {} as Record<string, string>);

  return {
    'date-cp': {
      name: `${namePrefix}datecp`,
      description: `Description for ${namePrefix}date-cp`,
      propertyType: {
        name: 'date-cp',
        type: 'type',
        id: typeIdMapping['date-cp'],
      },
      customPropertyConfig: { config: 'dd-MM-yyyy' },
    },
    'dateTime-cp': {
      name: `${namePrefix}dateTimecp`,
      description: `Description for ${namePrefix}dateTime-cp`,
      propertyType: {
        name: 'dateTime-cp',
        type: 'type',
        id: typeIdMapping['dateTime-cp'],
      },
      customPropertyConfig: { config: 'dd-MM-yyyy HH:mm:ss' },
    },
    duration: {
      name: `${namePrefix}duration`,
      description: `Description for ${namePrefix}duration`,
      propertyType: {
        name: 'duration',
        type: 'type',
        id: typeIdMapping['duration'],
      },
    },
    email: {
      name: `${namePrefix}email`,
      description: `Description for ${namePrefix}email`,
      propertyType: { name: 'email', type: 'type', id: typeIdMapping['email'] },
    },
    entityReference: {
      name: `${namePrefix}entityReference`,
      description: `Description for ${namePrefix}entityReference`,
      propertyType: {
        name: 'entityReference',
        type: 'type',
        id: typeIdMapping['entityReference'],
      },
      customPropertyConfig: { config: ['topic'] },
    },
    entityReferenceList: {
      name: `${namePrefix}entityReferenceList`,
      description: `Description for ${namePrefix}entityReferenceList`,
      propertyType: {
        name: 'entityReferenceList',
        type: 'type',
        id: typeIdMapping['entityReferenceList'],
      },
      customPropertyConfig: { config: ['topic'] },
    },
    enum: {
      name: `${namePrefix}enum`,
      description: `Description for ${namePrefix}enum`,
      propertyType: { name: 'enum', type: 'type', id: typeIdMapping['enum'] },
      customPropertyConfig: {
        config: {
          values: ['Option 1', 'Option 2', 'Option 3'],
          multiSelect: false,
        },
      },
    },
    'hyperlink-cp': {
      name: `${namePrefix}hyperlink-cp`,
      description: `Description for ${namePrefix}hyperlink-cp`,
      propertyType: {
        name: 'hyperlink-cp',
        type: 'type',
        id: typeIdMapping['hyperlink-cp'],
      },
    },
    integer: {
      name: `${namePrefix}integer`,
      description: `Description for ${namePrefix}integer`,
      propertyType: {
        name: 'integer',
        type: 'type',
        id: typeIdMapping['integer'],
      },
    },
    markdown: {
      name: `${namePrefix}markdown`,
      description: `Description for ${namePrefix}markdown`,
      propertyType: {
        name: 'markdown',
        type: 'type',
        id: typeIdMapping['markdown'],
      },
    },
    number: {
      name: `${namePrefix}number`,
      description: `Description for ${namePrefix}number`,
      propertyType: {
        name: 'number',
        type: 'type',
        id: typeIdMapping['number'],
      },
    },
    sqlQuery: {
      name: `${namePrefix}sqlQuery`,
      description: `Description for ${namePrefix}sqlQuery`,
      propertyType: {
        name: 'sqlQuery',
        type: 'type',
        id: typeIdMapping['sqlQuery'],
      },
    },
    string: {
      name: `${namePrefix}string`,
      description: `Description for ${namePrefix}string`,
      propertyType: {
        name: 'string',
        type: 'type',
        id: typeIdMapping['string'],
      },
    },
    'table-cp': {
      name: `${namePrefix}tablecp`,
      description: `Description for ${namePrefix}tablecp`,
      propertyType: {
        name: 'table-cp',
        type: 'type',
        id: typeIdMapping['table-cp'],
      },
      customPropertyConfig: {
        config: {
          columns: ['Sr No', 'Name', 'Role'],
        },
      },
    },
    'time-cp': {
      name: `${namePrefix}timecp`,
      description: `Description for ${namePrefix}timecp`,
      propertyType: {
        name: 'time-cp',
        type: 'type',
        id: typeIdMapping['time-cp'],
      },
      customPropertyConfig: { config: 'HH:mm:ss' },
    },
    timeInterval: {
      name: `${namePrefix}timeInterval`,
      description: `Description for ${namePrefix}timeInterval`,
      propertyType: {
        name: 'timeInterval',
        type: 'type',
        id: typeIdMapping['timeInterval'],
      },
    },
    timestamp: {
      name: `${namePrefix}timestamp`,
      description: `Description for ${namePrefix}timestamp`,
      propertyType: {
        name: 'timestamp',
        type: 'type',
        id: typeIdMapping['timestamp'],
      },
    },
  };
};
