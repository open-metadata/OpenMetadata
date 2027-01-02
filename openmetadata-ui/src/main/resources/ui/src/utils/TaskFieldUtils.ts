/*
 *  Copyright 2022 Collate.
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
import { isEmpty, isEqual, isUndefined } from 'lodash';
import { FQN_SEPARATOR_CHAR } from '../constants/char.constants';
import { EntityField } from '../constants/Feeds.constants';
import { EntityType, FqnPart } from '../enums/entity.enum';
import type { APIEndpoint } from '../generated/entity/data/apiEndpoint';
import type { Chart } from '../generated/entity/data/chart';
import type { Container } from '../generated/entity/data/container';
import type { Dashboard } from '../generated/entity/data/dashboard';
import type { DashboardDataModel } from '../generated/entity/data/dashboardDataModel';
import type { Glossary } from '../generated/entity/data/glossary';
import type { MlFeature, Mlmodel } from '../generated/entity/data/mlmodel';
import type {
  Pipeline,
  Task as PipelineTask,
} from '../generated/entity/data/pipeline';
import type { SearchIndex } from '../generated/entity/data/searchIndex';
import type { Column, Table } from '../generated/entity/data/table';
import type { Field, Topic } from '../generated/entity/data/topic';
import type { EntityReference } from '../generated/entity/type';
import type { TagLabel } from '../generated/type/tagLabel';
import type {
  EntityData,
  Option,
} from '../pages/TasksPage/TasksPage.interface';
import { getEntityName } from './EntityNameUtils';
import Fqn from './Fqn';
import { getPartialNameFromTableFQN } from './FqnUtils';
import { getOwnHandler } from './RecordUtils';
import { getTaskFieldContainer, getTaskFieldNames } from './TaskFieldPathUtils';

type EntityColumns = Column[] | PipelineTask[] | MlFeature[] | Field[];

const ENTITY_COLUMNS_DETAILS_GETTERS: Partial<
  Record<EntityType, (entityData: EntityData) => EntityColumns>
> = {
  [EntityType.TOPIC]: (entityData) =>
    (entityData as Topic).messageSchema?.schemaFields ?? [],
  [EntityType.DASHBOARD]: (entityData) =>
    (entityData as Dashboard).charts ?? [],
  [EntityType.PIPELINE]: (entityData) => (entityData as Pipeline).tasks ?? [],
  [EntityType.MLMODEL]: (entityData) =>
    (entityData as Mlmodel).mlFeatures ?? [],
  [EntityType.CONTAINER]: (entityData) =>
    (entityData as Container).dataModel?.columns ?? [],
  [EntityType.API_ENDPOINT]: (entityData) => {
    const entityDetails = entityData as APIEndpoint;
    const requestSchemaFields = entityDetails.requestSchema?.schemaFields ?? [];
    const responseSchemaFields =
      entityDetails.responseSchema?.schemaFields ?? [];

    return [...requestSchemaFields, ...responseSchemaFields];
  },
};

export const getEntityColumnsDetails = (
  entityType: string,
  entityData: EntityData
) => {
  const getColumns = getOwnHandler(ENTITY_COLUMNS_DETAILS_GETTERS, entityType);

  return (
    (getColumns ? getColumns(entityData) : undefined) ??
    (entityData as Table).columns ??
    []
  );
};

interface EntityColumnProps {
  description: string;
  tags: TagLabel[];
  fullyQualifiedName?: string;
}

export const getColumnObject = (
  columnName: string,
  columns: EntityColumns,
  entityType: EntityType,
  chartData?: Chart[]
): EntityColumnProps => {
  let columnObject: EntityColumnProps = {} as EntityColumnProps;

  for (let index = 0; index < columns.length; index++) {
    const column = columns[index];
    if (isEqual(column.name, columnName)) {
      columnObject = {
        description: column.description ?? '',
        tags:
          column.tags ??
          (entityType === EntityType.DASHBOARD
            ? chartData?.find((item) => item.name === columnName)?.tags ?? []
            : []),
      };

      break;
    } else {
      columnObject = getColumnObject(
        columnName,
        (column as Column).children || [],
        entityType,
        chartData
      );
    }
  }

  return columnObject;
};

export const getColumnObjectByPath = (
  pathSegments: string[],
  columns: EntityColumns,
  entityType: EntityType,
  chartData?: Chart[]
): EntityColumnProps => {
  const [currentSegment, ...remainingSegments] = pathSegments;
  const matchedColumn = columns.find(
    (column) => column.name === currentSegment
  );

  if (!matchedColumn) {
    return {} as EntityColumnProps;
  }

  if (remainingSegments.length === 0) {
    return {
      fullyQualifiedName: matchedColumn.fullyQualifiedName,
      description: matchedColumn.description ?? '',
      tags:
        matchedColumn.tags ??
        (entityType === EntityType.DASHBOARD
          ? chartData?.find((item) => item.name === currentSegment)?.tags ?? []
          : []),
    };
  }

  return getColumnObjectByPath(
    remainingSegments,
    (matchedColumn as Column).children || [],
    entityType,
    chartData
  );
};

export const getTaskFieldColumns = (
  entityType: EntityType,
  entityData: EntityData,
  field?: string | null
) => {
  switch (field) {
    case 'messageSchema.schemaFields':
      return (entityData as Topic).messageSchema?.schemaFields ?? [];
    case 'dataModel.columns':
      return (entityData as Container).dataModel?.columns ?? [];
    case 'requestSchema.schemaFields':
      return (entityData as APIEndpoint).requestSchema?.schemaFields ?? [];
    case 'responseSchema.schemaFields':
      return (entityData as APIEndpoint).responseSchema?.schemaFields ?? [];
    default:
      return getEntityColumnsDetails(entityType, entityData);
  }
};

export const getEntityTaskDetails = (
  entityType: EntityType
): {
  fqnPart: FqnPart[];
  entityField: string;
} => {
  let fqnPartTypes: FqnPart;
  let entityField: string;
  switch (entityType) {
    case EntityType.TABLE:
      fqnPartTypes = FqnPart.NestedColumn;
      entityField = EntityField.COLUMNS;

      break;

    case EntityType.TOPIC:
      fqnPartTypes = FqnPart.Topic;
      entityField = EntityField.MESSAGE_SCHEMA;

      break;

    case EntityType.DASHBOARD:
      fqnPartTypes = FqnPart.Database;
      entityField = EntityField.CHARTS;

      break;

    case EntityType.PIPELINE:
      fqnPartTypes = FqnPart.Schema;
      entityField = EntityField.TASKS;

      break;

    case EntityType.MLMODEL:
      fqnPartTypes = FqnPart.Schema;
      entityField = EntityField.ML_FEATURES;

      break;

    case EntityType.CONTAINER:
      fqnPartTypes = FqnPart.Topic;
      entityField = EntityField.DATA_MODEL;

      break;

    case EntityType.SEARCH_INDEX:
      fqnPartTypes = FqnPart.Topic;
      entityField = EntityField.FIELDS;

      break;
    case EntityType.API_COLLECTION:
      fqnPartTypes = FqnPart.Database;
      entityField = '';

      break;
    case EntityType.API_ENDPOINT:
      fqnPartTypes = FqnPart.ApiEndpoint;
      entityField = 'requestSchema';

      break;

    default:
      fqnPartTypes = FqnPart.Table;
      entityField = EntityField.COLUMNS;
  }

  return { fqnPart: [fqnPartTypes], entityField };
};

export const quoteTaskFieldName = (fieldName: string): string =>
  fieldName.includes(FQN_SEPARATOR_CHAR) ? `"${fieldName}"` : fieldName;

/**
 * The field and field name a task about a schema row targets. An API endpoint
 * field's name leads with the schema holding it, which becomes the field.
 */
export const getEntityTaskTarget = (
  entityType: EntityType,
  fieldName: string
): { field: string; value: string } => {
  const [schema, ...names] =
    entityType === EntityType.API_ENDPOINT ? Fqn.split(fieldName) : [];
  const schemaContainer = getTaskFieldContainer(schema);
  const [field, name] =
    schemaContainer && !isEmpty(names)
      ? [schemaContainer, Fqn.build(...names)]
      : [getEntityTaskDetails(entityType).entityField, fieldName];

  return { field, value: quoteTaskFieldName(name) };
};

type NamedEntityRef = { name?: string; displayName?: string };

const ENTITY_TABLE_NAME_FINDERS: Partial<
  Record<
    EntityType,
    (entityData: EntityData, name: string) => NamedEntityRef | undefined
  >
> = {
  [EntityType.TABLE]: (entityData, name) =>
    (entityData as Table).columns?.find((item) => item.name === name),
  [EntityType.TOPIC]: (entityData, name) =>
    (entityData as Topic).messageSchema?.schemaFields?.find(
      (item) => item.name === name
    ),
  [EntityType.DASHBOARD]: (entityData, name) =>
    (entityData as Dashboard).charts?.find((item) => item.name === name),
  [EntityType.PIPELINE]: (entityData, name) =>
    (entityData as Pipeline).tasks?.find((item) => item.name === name),
  [EntityType.MLMODEL]: (entityData, name) =>
    (entityData as Mlmodel).mlFeatures?.find((item) => item.name === name),
  [EntityType.CONTAINER]: (entityData, name) =>
    (entityData as Container).dataModel?.columns?.find(
      (item) => item.name === name
    ),
  [EntityType.SEARCH_INDEX]: (entityData, name) =>
    (entityData as SearchIndex).fields?.find((item) => item.name === name),
  [EntityType.DASHBOARD_DATA_MODEL]: (entityData, name) =>
    (entityData as DashboardDataModel).columns?.find(
      (item) => item.name === name
    ),
};

export const getEntityTableName = (
  entityType: EntityType,
  name: string,
  entityData: EntityData
): string => {
  const finder = getOwnHandler(ENTITY_TABLE_NAME_FINDERS, entityType);
  if (!finder) {
    return name;
  }

  const entityReference = finder(entityData, name);

  if (isUndefined(entityReference)) {
    return name;
  }

  return getEntityName(entityReference);
};

export const getTaskMessage = ({
  value,
  entityType,
  entityData,
  field,
  startMessage,
}: {
  value: string | null;
  entityType: EntityType;
  entityData: EntityData;
  field: string | null;
  startMessage: string;
}) => {
  // The task name must not carry the quotes of a dotted name: the server
  // rejects a task whose name contains a double quote. Only a top-level field
  // is looked up for its display name, so a nested path such as address.city
  // never matches a top-level column literally named "address.city".
  const fieldNames = getTaskFieldNames(value);
  const fieldName =
    fieldNames.length === 1
      ? getEntityTableName(entityType, fieldNames[0], entityData)
      : fieldNames.join(FQN_SEPARATOR_CHAR);

  const entityColumnsName = field ? `${field}/${fieldName}` : '';

  return `${startMessage} for ${entityType} ${getEntityName(
    entityData
  )} ${entityColumnsName}`;
};

export const getTaskAssignee = (entityData: Glossary): Option[] => {
  const { owners, reviewers } = entityData;
  let assignee: EntityReference[] = [];

  if (!isEmpty(reviewers)) {
    assignee = reviewers as EntityReference[];
  } else if (!isEmpty(owners)) {
    assignee = owners ?? [];
  }

  let defaultAssignee: Option[] = [];
  if (!isUndefined(assignee)) {
    defaultAssignee = assignee.map((item) => ({
      label: getEntityName(item),
      value: item.id || '',
      type: item.type,
      name: item.name,
    }));
  }

  return defaultAssignee;
};

export const getTaskEntityFQN = (entityType: EntityType, fqn: string) => {
  if (entityType === EntityType.TABLE) {
    return getPartialNameFromTableFQN(
      fqn,
      [FqnPart.Service, FqnPart.Database, FqnPart.Schema, FqnPart.Table],
      FQN_SEPARATOR_CHAR
    );
  }

  return fqn;
};
