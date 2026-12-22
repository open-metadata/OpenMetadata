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

import { render, screen } from '@testing-library/react';
import datalakeSchema from '../../public/jsons/connectionSchemas/connections/database/datalakeConnection.json';
import teradataSchema from '../../public/jsons/connectionSchemas/connections/database/teradataConnection.json';
import mlflowSchema from '../../public/jsons/connectionSchemas/connections/mlmodel/mlflowConnection.json';
import {
  getKeyValues,
  getSchemaProperties,
} from './ServiceConnectionDetailsUtils';

const SFTP_SCHEMA = {
  properties: {
    host: { title: 'Host', type: 'string' },
    authType: {
      title: 'Authentication Type',
      oneOf: [
        {
          title: 'Username/Password Authentication',
          type: 'object',
          properties: {
            username: { title: 'Username', type: 'string' },
            password: { title: 'Password', type: 'string', format: 'password' },
          },
        },
        {
          title: 'Private Key Authentication',
          type: 'object',
          properties: {
            username: { title: 'Username', type: 'string' },
            privateKey: {
              title: 'Private Key',
              type: 'string',
              format: 'password',
            },
          },
        },
      ],
    },
  },
};

describe('getSchemaProperties', () => {
  it('resolves the properties of the oneOf branch matching the stored value', () => {
    expect(
      getSchemaProperties(
        SFTP_SCHEMA.properties.authType,
        { username: 'sftp-user', password: '*********' },
        SFTP_SCHEMA
      )
    ).toEqual({
      username: { title: 'Username', type: 'string' },
      password: { title: 'Password', type: 'string', format: 'password' },
      privateKey: { title: 'Private Key', type: 'string', format: 'password' },
    });
  });

  it('keeps every branch so a secret declared in any of them stays marked', () => {
    const resolved = getSchemaProperties(
      SFTP_SCHEMA.properties.authType,
      {},
      SFTP_SCHEMA
    );

    expect(resolved.password).toHaveProperty('format', 'password');
    expect(resolved.privateKey).toHaveProperty('format', 'password');
  });

  it('follows a local $ref before reading the branches', () => {
    const schema = {
      definitions: { auth: SFTP_SCHEMA.properties.authType },
      properties: { authType: { $ref: '#/definitions/auth' } },
    };

    expect(
      getSchemaProperties(schema.properties.authType, { password: 'x' }, schema)
    ).toHaveProperty('password.format', 'password');
  });

  it('matches a branch by its nested keys when branches share a top-level key', () => {
    // Azure, GCS and S3 all declare `securityConfig`; only S3's declares the AWS keys.
    const resolved = getSchemaProperties(
      datalakeSchema.properties.configSource,
      { securityConfig: { awsSecretAccessKey: '*********' } },
      datalakeSchema
    );

    expect(resolved.securityConfig).toHaveProperty(
      'properties.awsSecretAccessKey.format',
      'password'
    );
  });

  it('returns an empty object for a property with neither properties nor branches', () => {
    expect(getSchemaProperties({ type: 'string' }, {}, SFTP_SCHEMA)).toEqual(
      {}
    );
    expect(getSchemaProperties(undefined, {}, SFTP_SCHEMA)).toEqual({});
  });

  it('stops at a $ref that points nowhere instead of throwing', () => {
    const schema = {
      definitions: {},
      properties: { authType: { $ref: '#/definitions/missing' } },
    };

    expect(getSchemaProperties(schema.properties.authType, {}, schema)).toEqual(
      {}
    );
  });

  it('does not loop on a self-referential $ref', () => {
    const schema = {
      definitions: { loop: { $ref: '#/definitions/loop' } },
      properties: { authType: { $ref: '#/definitions/loop' } },
    };

    expect(getSchemaProperties(schema.properties.authType, {}, schema)).toEqual(
      {}
    );
  });
});

describe('getKeyValues', () => {
  it.each([
    {
      schema: mlflowSchema,
      field: 'registryUri',
      value: 'http://localhost:5000',
      serviceCategory: 'mlmodelServices',
    },
    {
      schema: teradataSchema,
      field: 'logdata',
      value: 'EXAMPLE.REALM',
      serviceCategory: 'databaseServices',
    },
  ])(
    'renders $field as a password input using the generated schema',
    ({ schema, field, value, serviceCategory }) => {
      render(
        <>
          {getKeyValues({
            obj: { [field]: value },
            schemaPropertyObject: schema.properties,
            schema,
            serviceCategory,
          })}
        </>
      );

      expect(screen.getByTestId('input-field')).toHaveAttribute(
        'type',
        'password'
      );
      expect(screen.getByTestId('input-field')).toHaveValue(value);
    }
  );

  const renderConnection = (connection: Record<string, unknown>) =>
    render(
      <div>
        {getKeyValues({
          obj: connection,
          schemaPropertyObject: SFTP_SCHEMA.properties,
          schema: SFTP_SCHEMA,
          serviceCategory: 'driveServices',
        })}
      </div>
    );

  it('renders a secret nested in a oneOf branch as a password input', () => {
    renderConnection({
      host: 'sftp.example.com',
      authType: { username: 'sftp-user', password: '*********' },
    });

    const inputs = screen.getAllByTestId('input-field');
    const password = inputs.find(
      (input) => (input as HTMLInputElement).value === '*********'
    );

    expect(password).toHaveAttribute('type', 'password');
  });

  it('masks a Datalake S3 secret while keeping the access key id readable', () => {
    render(
      <div>
        {getKeyValues({
          obj: {
            configSource: {
              securityConfig: {
                awsAccessKeyId: 'AKIA-EXAMPLE',
                awsSecretAccessKey: '*********',
                awsRegion: 'us-east-1',
              },
            },
          },
          schemaPropertyObject: datalakeSchema.properties,
          schema: datalakeSchema,
          serviceCategory: 'databaseServices',
        })}
      </div>
    );

    expect(screen.getByRole('textbox', { name: 'awsAccessKeyId' })).toHaveValue(
      'AKIA-EXAMPLE'
    );
    expect(screen.getByLabelText('awsSecretAccessKey')).toHaveAttribute(
      'type',
      'password'
    );
  });

  it('leaves non-secret fields readable', () => {
    renderConnection({
      host: 'sftp.example.com',
      authType: { username: 'sftp-user', password: '*********' },
    });

    const username = screen
      .getAllByTestId('input-field')
      .find((input) => (input as HTMLInputElement).value === 'sftp-user');

    expect(username).toHaveAttribute('type', 'text');
    expect(username).toHaveAttribute('readonly');
  });

  it('keeps all array values visible without an editable selector', () => {
    renderConnection({ hosts: ['host-one', 'host-two'] });

    expect(screen.getByText('host-one')).toBeVisible();
    expect(screen.getByText('host-two')).toBeVisible();
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
  });

  it('shows each object in an array as one labelled line per field', () => {
    renderConnection({
      hosts: [
        { purviewType: 'sql_table', qualifiedNamePattern: '^mssql://(.+)$' },
        { purviewType: 'adls_path', groups: ['a', 'b'] },
      ],
    });

    const [rule, other] = screen.getAllByTestId('array-item');

    expect(rule).toHaveTextContent(
      'Purview Type: sql_tableQualified Name Pattern: ^mssql://(.+)$'
    );
    expect(other).toHaveTextContent('Groups: ["a","b"]');
    expect(screen.queryByText(/\[object Object\]/)).not.toBeInTheDocument();
  });

  it('skips a filter pattern whose includes and excludes are both empty', () => {
    render(
      <div>
        {getKeyValues({
          obj: {
            databaseFilterPattern: { includes: [], excludes: [] },
            schemaFilterPattern: { includes: ['public'], excludes: [] },
          },
          schemaPropertyObject: {},
          schema: {},
          serviceCategory: 'databaseServices',
        })}
      </div>
    );

    expect(
      screen.queryByText('databaseFilterPattern:')
    ).not.toBeInTheDocument();
    expect(screen.getByText('schemaFilterPattern:')).toBeInTheDocument();
    expect(screen.getByText('public')).toBeInTheDocument();
  });

  it('renders false and zero rather than dropping them as empty values', () => {
    renderConnection({ enabled: false, retries: 0 });

    expect(screen.getByRole('textbox', { name: 'enabled' })).toHaveValue(
      'false'
    );
    expect(screen.getByRole('textbox', { name: 'retries' })).toHaveValue('0');
  });
});

describe('getKeyValues for a GCS config source', () => {
  const renderGcsConfigSource = (gcpConfig: Record<string, unknown>) =>
    render(
      <div>
        {getKeyValues({
          obj: { configSource: { securityConfig: { gcpConfig } } },
          schemaPropertyObject: datalakeSchema.properties,
          schema: datalakeSchema,
          serviceCategory: 'databaseServices',
        })}
      </div>
    );

  const inputWithValue = (value: string) =>
    screen
      .getAllByTestId('input-field')
      .find((input) => (input as HTMLInputElement).value === value);

  it('renders the private key of GCP credential values as a password input', () => {
    renderGcsConfigSource({
      type: 'service_account',
      projectId: 'analytics',
      privateKey: '*********',
    });

    expect(inputWithValue('*********')).toHaveAttribute('type', 'password');
  });

  it('leaves the path of a GCP credentials path option readable', () => {
    renderGcsConfigSource({
      type: 'gcp_credential_path',
      path: '/keys/service-account.json',
    });

    expect(inputWithValue('/keys/service-account.json')).toHaveAttribute(
      'type',
      'text'
    );
  });
});
