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

import {
  ADDITIONAL_PROPERTY_FLAG,
  ArrayFieldItemTemplateProps,
  ArrayFieldTemplateProps,
  FieldErrorProps,
  FieldTemplateProps,
  ObjectFieldTemplatePropertyType,
  ObjectFieldTemplateProps,
  WrapIfAdditionalTemplateProps,
} from '@rjsf/utils';
import { fireEvent, render, screen } from '@testing-library/react';
import {
  CoreArrayFieldItemTemplate,
  CoreArrayFieldTemplate,
} from './CoreArrayFieldTemplate';
import { CoreFieldErrorTemplate } from './CoreFieldErrorTemplate';
import { CoreFieldTemplate } from './CoreFieldTemplate';
import { CoreObjectFieldTemplate } from './CoreObjectFieldTemplate';
import { CoreWrapIfAdditionalTemplate } from './CoreWrapIfAdditionalTemplate';

const coreArrayRegistry = {
  templates: { ArrayFieldTemplate: CoreArrayFieldTemplate },
} as unknown as ArrayFieldItemTemplateProps['registry'];

const wrapIfAdditionalRegistry = {
  templates: {
    WrapIfAdditionalTemplate: ({ children }: { children: React.ReactNode }) => (
      <div>{children}</div>
    ),
  },
} as unknown as FieldTemplateProps['registry'];

jest.mock('@openmetadata/ui-core-components', () => {
  const ActualReact = jest.requireActual('react');
  const AccordionContext = ActualReact.createContext({
    expandedItem: undefined,
    setExpandedItem: jest.fn(),
  });
  const AccordionItemContext = ActualReact.createContext(undefined);

  return {
    Badge: jest.fn(({ children }: { children: React.ReactNode }) => (
      <span>{children}</span>
    )),
    useFieldDoc: jest.fn(() => ({})),
    Accordion: jest.fn(({ children }: { children: React.ReactNode }) => {
      const [expandedItem, setExpandedItem] = ActualReact.useState(
        undefined as string | undefined
      );

      return (
        <AccordionContext.Provider value={{ expandedItem, setExpandedItem }}>
          {children}
        </AccordionContext.Provider>
      );
    }),
    AccordionHeader: jest.fn(({ children }: { children: React.ReactNode }) => {
      const { expandedItem, setExpandedItem } =
        ActualReact.useContext(AccordionContext);
      const itemId = ActualReact.useContext(AccordionItemContext);
      const isExpanded = expandedItem === itemId;

      return (
        <button
          aria-expanded={isExpanded}
          type="button"
          onClick={() => setExpandedItem(isExpanded ? undefined : itemId)}>
          {children}
        </button>
      );
    }),
    AccordionItem: jest.fn(
      ({ children, id }: { children: React.ReactNode; id: string }) => (
        <AccordionItemContext.Provider value={id}>
          {children}
        </AccordionItemContext.Provider>
      )
    ),
    AccordionPanel: jest.fn(
      ({ children, ...props }: { children: React.ReactNode }) => {
        const { expandedItem } = ActualReact.useContext(AccordionContext);
        const itemId = ActualReact.useContext(AccordionItemContext);

        return expandedItem === itemId ? (
          <div {...props}>{children}</div>
        ) : null;
      }
    ),
    Button: jest.fn(
      ({
        children,
        isDisabled,
        onClick,
        iconLeading: _iconLeading,
        iconTrailing: _iconTrailing,
        ...props
      }: {
        children: React.ReactNode;
        isDisabled?: boolean;
        onClick?: () => void;
        iconLeading?: React.ReactNode;
        iconTrailing?: React.ReactNode;
      }) => (
        <button
          disabled={isDisabled}
          type="button"
          onClick={onClick}
          {...props}>
          {children}
        </button>
      )
    ),
    ButtonUtility: jest.fn(
      ({
        icon: _icon,
        isDisabled,
        onClick,
        size: _size,
        tooltip,
        ...props
      }: {
        icon?: unknown;
        isDisabled?: boolean;
        onClick?: () => void;
        size?: string;
        tooltip?: string;
      }) => (
        <button
          aria-label={tooltip}
          disabled={isDisabled}
          type="button"
          onClick={onClick}
          {...props}
        />
      )
    ),
    Input: jest.fn(
      ({
        id,
        label,
        placeholder,
        value,
        onBlur,
        onChange,
      }: {
        id?: string;
        label?: string;
        placeholder?: string;
        value?: string;
        onBlur?: () => void;
        onChange?: (v: string) => void;
      }) => (
        <div>
          {label && <label htmlFor={id}>{label}</label>}
          <input
            aria-label={label}
            id={id}
            placeholder={placeholder}
            value={value}
            onBlur={onBlur}
            onChange={(e) => onChange?.(e.target.value)}
          />
        </div>
      )
    ),
    Typography: jest.fn(
      ({
        children,
        as: Tag = 'span',
        ...props
      }: {
        children: React.ReactNode;
        as?: React.ElementType;
      }) => <Tag {...props}>{children}</Tag>
    ),
  };
});

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  ChevronDown: () => <span aria-hidden="true">chevron-down-icon</span>,
  Plus: () => <span>plus-icon</span>,
  Trash01: () => <span>trash-icon</span>,
}));

jest.mock('react-i18next', () => ({
  ...jest.requireActual('react-i18next'),
  useTranslation: jest.fn().mockReturnValue({
    t: (key: string, params?: Record<string, string>) =>
      params?.entity ? `${key}:${params.entity}` : key,
  }),
}));

describe('FormBuilderV1 templates', () => {
  let consoleErrorSpy: jest.SpyInstance;

  beforeEach(() => {
    consoleErrorSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
  });

  afterEach(() => {
    expect(consoleErrorSpy).not.toHaveBeenCalled();

    consoleErrorSpy.mockRestore();
  });

  it('does not repeat a map entry key as the title of its list or object value', () => {
    const { rerender } = render(
      <CoreArrayFieldTemplate
        {...({
          canAdd: true,
          fieldPathId: {
            $id: 'root/tagsByEntity/table',
            path: ['tagsByEntity', 'table'],
          },
          registry: {} as ArrayFieldTemplateProps['registry'],
          schema: { type: 'array', [ADDITIONAL_PROPERTY_FLAG]: true },
          title: 'table',
          onAddClick: jest.fn(),
          items: [],
        } as unknown as ArrayFieldTemplateProps)}
      />
    );

    expect(screen.queryByText('table')).not.toBeInTheDocument();
    expect(screen.getByTestId('add-item-table')).toBeInTheDocument();

    rerender(
      <CoreObjectFieldTemplate
        {...({
          fieldPathId: {
            $id: 'root/liveIndexSettingsByEntity/table',
            path: ['liveIndexSettingsByEntity', 'table'],
          },
          registry: {} as ObjectFieldTemplateProps['registry'],
          schema: { type: 'object', [ADDITIONAL_PROPERTY_FLAG]: true },
          title: 'table',
          description: 'Applies to live indexing only.',
          onAddProperty: jest.fn(),
          properties: [
            {
              content: <div>batch size</div>,
              hidden: false,
              name: 'batchSize',
            },
          ],
        } as unknown as ObjectFieldTemplateProps)}
      />
    );

    expect(screen.getByText('batch size')).toBeInTheDocument();
    expect(
      screen.getByText('Applies to live indexing only.')
    ).toBeInTheDocument();
    expect(screen.queryByText('table')).not.toBeInTheDocument();
  });

  it('renders array items and the add control', () => {
    const onAddClick = jest.fn();

    render(
      <CoreArrayFieldTemplate
        {...({
          canAdd: true,
          fieldPathId: { $id: 'array-field', path: [] },
          registry: {} as ArrayFieldTemplateProps['registry'],
          schema: {},
          title: 'Tags',
          onAddClick,
          items: [
            <div key="first">first child</div>,
            <div key="second">second child</div>,
          ],
        } as unknown as ArrayFieldTemplateProps)}
      />
    );

    fireEvent.click(screen.getByTestId('add-item-Tags'));

    expect(onAddClick).toHaveBeenCalled();
    expect(screen.getByText('first child')).toBeInTheDocument();
    expect(screen.getByText('second child')).toBeInTheDocument();
  });

  it('renders an array item with a remove control only when it can be removed', () => {
    const onRemoveItem = jest.fn();
    const itemProps = (hasRemove: boolean) =>
      ({
        buttonsProps: { hasRemove, onRemoveItem },
        children: <div>item child</div>,
        index: 0,
        itemKey: 'first',
        registry: coreArrayRegistry,
        schema: { type: 'string' },
      } as unknown as ArrayFieldItemTemplateProps);

    const { rerender } = render(
      <CoreArrayFieldItemTemplate {...itemProps(true)} />
    );

    expect(screen.getByText('item child')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.remove' }));

    expect(onRemoveItem).toHaveBeenCalled();

    rerender(<CoreArrayFieldItemTemplate {...itemProps(false)} />);

    expect(
      screen.queryByRole('button', { name: 'label.remove' })
    ).not.toBeInTheDocument();
  });

  it('renders an object array item as a numbered card', () => {
    const onRemoveItem = jest.fn();

    render(
      <CoreArrayFieldItemTemplate
        {...({
          buttonsProps: { hasRemove: true, onRemoveItem },
          children: <div>rule fields</div>,
          index: 1,
          itemKey: 'second',
          registry: coreArrayRegistry,
          schema: { type: 'object', title: 'Rule', properties: {} },
        } as unknown as ArrayFieldItemTemplateProps)}
      />
    );

    expect(screen.getByTestId('array-item-1')).toBeInTheDocument();
    expect(screen.getByText('label.entity-number:Rule')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('remove-item-1'));

    expect(onRemoveItem).toHaveBeenCalled();
  });

  it('leaves an array item bare when another array template draws the list', () => {
    render(
      <CoreArrayFieldItemTemplate
        {...({
          buttonsProps: { hasRemove: true, onRemoveItem: jest.fn() },
          children: <div>plain item</div>,
          index: 0,
          itemKey: 'first',
          registry: { templates: { ArrayFieldTemplate: () => null } },
          schema: { type: 'object', title: 'Rule', properties: {} },
        } as unknown as ArrayFieldItemTemplateProps)}
      />
    );

    expect(screen.getByText('plain item')).toBeInTheDocument();
    expect(screen.queryByTestId('array-item-0')).not.toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it("follows a field's own array template over the form's", () => {
    const itemProps = (parentUiSchema: Record<string, unknown>) =>
      ({
        buttonsProps: { hasRemove: true, onRemoveItem: jest.fn() },
        children: <div>rule fields</div>,
        index: 0,
        itemKey: 'first',
        parentUiSchema,
        registry: coreArrayRegistry,
        schema: { type: 'object', title: 'Rule', properties: {} },
      } as unknown as ArrayFieldItemTemplateProps);

    const { rerender } = render(
      <CoreArrayFieldItemTemplate
        {...itemProps({ 'ui:ArrayFieldTemplate': () => null })}
      />
    );

    expect(screen.getByText('rule fields')).toBeInTheDocument();
    expect(screen.queryByTestId('array-item-0')).not.toBeInTheDocument();

    rerender(
      <CoreArrayFieldItemTemplate
        {...({
          ...itemProps({ 'ui:ArrayFieldTemplate': CoreArrayFieldTemplate }),
          registry: { templates: { ArrayFieldTemplate: () => null } },
        } as unknown as ArrayFieldItemTemplateProps)}
      />
    );

    expect(screen.getByTestId('array-item-0')).toBeInTheDocument();
  });

  it('renders hidden and visible field templates correctly', () => {
    const fieldTemplateBase = {
      classNames: 'field-wrapper',
      disabled: false,
      id: 'field-id',
      label: 'Field',
      onChange: jest.fn(),
      rawDescription: undefined,
      rawErrors: [],
      rawHelp: undefined,
      readonly: false,
      registry: wrapIfAdditionalRegistry,
      required: false,
      schema: { type: 'string' as const },
      onRemoveProperty: jest.fn(),
      onKeyRename: jest.fn(),
      onKeyRenameBlur: jest.fn(),
    } as unknown as FieldTemplateProps;

    const { rerender, container } = render(
      <CoreFieldTemplate
        {...fieldTemplateBase}
        hidden={false}
        style={{ marginTop: '8px' } as unknown as FieldTemplateProps['style']}>
        <div>content</div>
      </CoreFieldTemplate>
    );

    expect(container.firstChild).not.toHaveClass('field-wrapper');
    expect(screen.getByText('content')).toBeVisible();

    rerender(
      <CoreFieldTemplate {...fieldTemplateBase} hidden>
        <div>hidden content</div>
      </CoreFieldTemplate>
    );

    expect(container.firstChild).toHaveClass('tw:hidden');
    expect(screen.getByText('hidden content')).toBeInTheDocument();
  });

  it('renders object template content and toggles advanced properties', () => {
    const onAddProperty = jest.fn();

    render(
      <CoreObjectFieldTemplate
        {...{
          fieldPathId: { $id: 'object-field', path: [] },
          registry: {} as ObjectFieldTemplateProps['registry'],
          schema: { additionalProperties: true },
          title: 'Connection',
          onAddProperty,
          properties: [
            {
              content: <div>basic property</div>,
              hidden: false,
              name: 'name',
            },
            {
              content: <div>advanced property</div>,
              hidden: false,
              name: 'connectionOptions',
            },
          ],
        }}
      />
    );

    expect(screen.getByText('basic property')).toBeInTheDocument();
    expect(screen.queryByText('advanced property')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('add-item-Connection'));

    expect(onAddProperty).toHaveBeenCalled();

    const advancedConfigToggle = screen.getByRole('button', {
      name: 'Connection label.advanced-config',
    });

    expect(advancedConfigToggle).toHaveAttribute('aria-expanded', 'false');

    fireEvent.click(advancedConfigToggle);

    expect(screen.getByText('advanced property')).toBeInTheDocument();
    expect(advancedConfigToggle).toHaveAttribute('aria-expanded', 'true');

    fireEvent.click(advancedConfigToggle);

    expect(screen.queryByText('advanced property')).not.toBeInTheDocument();
    expect(advancedConfigToggle).toHaveAttribute('aria-expanded', 'false');
  });

  it('lays out a gated credential block and gates its static AWS fields', () => {
    const { container } = render(
      <CoreObjectFieldTemplate
        {...{
          fieldPathId: { $id: 'root/securityConfig', path: ['securityConfig'] },
          formData: { enabled: true },
          registry: {} as ObjectFieldTemplateProps['registry'],
          schema: {},
          title: 'Security Config',
          onAddProperty: jest.fn(),
          properties: [
            {
              content: <div>assume role field</div>,
              hidden: false,
              name: 'assumeRoleArn',
            },
            {
              content: <div>region field</div>,
              hidden: false,
              name: 'awsRegion',
            },
            {
              content: <div>enabled field</div>,
              hidden: false,
              name: 'enabled',
            },
            {
              content: (
                <input
                  aria-label="awsSecretAccessKey"
                  data-testid="field-awsSecretAccessKey"
                />
              ),
              hidden: false,
              name: 'awsSecretAccessKey',
            },
            {
              content: (
                <input
                  aria-label="awsAccessKeyId"
                  data-testid="field-awsAccessKeyId"
                />
              ),
              hidden: false,
              name: 'awsAccessKeyId',
            },
            {
              content: (
                <input
                  aria-label="awsSessionToken"
                  data-testid="field-awsSessionToken"
                />
              ),
              hidden: false,
              name: 'awsSessionToken',
            },
          ],
        }}
      />
    );

    expect(
      container.querySelector(
        '.core-object-field-template-gated-credential-block'
      )
    ).toBeInTheDocument();
    expect(
      container.querySelector('.core-object-field-template-property-enabled')
    ).toHaveTextContent('enabled field');
    expect(
      container.querySelector('.core-object-field-template-property-enabled')
    ).toHaveClass('core-object-field-template-property-toggle-banner');
    expect(
      container.querySelector('.core-object-field-template-property-awsRegion')
    ).toHaveTextContent('region field');
    expect(
      Array.from(
        container.querySelectorAll(
          '.core-object-field-template-gated-credential-block > .core-object-field-template-body-gated > .core-object-field-template-property'
        )
      ).map((element) => element.getAttribute('data-field-name'))
    ).toEqual(['enabled']);
    expect(
      Array.from(
        container.querySelectorAll(
          '.core-object-field-template-gated-credential-block .core-object-field-template-credential-field-grid > .core-object-field-template-property'
        )
      ).map((element) => element.getAttribute('data-field-name'))
    ).toEqual(['awsAccessKeyId', 'awsSecretAccessKey', 'awsRegion']);
    expect(screen.getByTestId('field-awsAccessKeyId')).toBeDisabled();
    expect(screen.getByTestId('field-awsSecretAccessKey')).toBeDisabled();
    expect(
      container.querySelector(
        '.core-object-field-template-property-awsAccessKeyId'
      )
    ).toHaveClass('core-object-field-template-property-disabled');

    const advancedCredentialToggle = screen.getByRole('button', {
      name: 'label.show label.advanced-config (2)',
    });

    expect(
      screen.queryByTestId('field-awsSessionToken')
    ).not.toBeInTheDocument();

    fireEvent.click(advancedCredentialToggle);

    expect(screen.getByTestId('field-awsSessionToken')).toBeDisabled();
    expect(
      container.querySelector('.core-object-field-template-advanced-grid')
    ).toBeInTheDocument();
    expect(
      container.querySelector(
        '.core-object-field-template-property-assumeRoleArn'
      )
    ).not.toHaveClass('core-object-field-template-property-full-width');
  });

  it('uses a generic two-column layout for nested credential configs', () => {
    const { container } = render(
      <CoreObjectFieldTemplate
        {...({
          fieldPathId: {
            $id: 'root/authType/cloudConfig/cloudConfig',
            path: ['authType', 'cloudConfig', 'cloudConfig'],
          },
          registry: {} as ObjectFieldTemplateProps['registry'],
          schema: {
            type: 'object',
            properties: {
              connectTimeout: {
                title: 'Connect Timeout',
                type: 'integer',
              },
              requestTimeout: {
                title: 'Request Timeout',
                type: 'integer',
              },
              token: {
                title: 'Token',
                type: 'string',
              },
              secureConnectBundle: {
                description:
                  'File path to the Secure Connect Bundle (.zip) used for a secure connection.',
                title: 'Secure Connect Bundle',
                type: 'string',
              },
            },
          },
          title: 'DataStax Astra DB Configuration',
          onAddProperty: jest.fn(),
          properties: [
            {
              content: <div>connect timeout field</div>,
              hidden: false,
              name: 'connectTimeout',
            } as ObjectFieldTemplatePropertyType,
            {
              content: <div>request timeout field</div>,
              hidden: false,
              name: 'requestTimeout',
            } as ObjectFieldTemplatePropertyType,
            {
              content: <div>token field</div>,
              hidden: false,
              name: 'token',
            } as ObjectFieldTemplatePropertyType,
            {
              content: <div>secure bundle field</div>,
              hidden: false,
              name: 'secureConnectBundle',
            } as ObjectFieldTemplatePropertyType,
          ],
        } as unknown as ObjectFieldTemplateProps)}
      />
    );

    expect(
      container.querySelector('.core-object-field-template-credential-block')
    ).toBeInTheDocument();
    expect(
      container.querySelector('.core-object-field-template-body-grid')
    ).toBeInTheDocument();
    expect(
      container.querySelector(
        '.core-object-field-template-property-connectTimeout'
      )
    ).not.toHaveClass('core-object-field-template-property-full-width');
    expect(
      container.querySelector(
        '.core-object-field-template-property-requestTimeout'
      )
    ).not.toHaveClass('core-object-field-template-property-full-width');
    expect(
      container.querySelector('.core-object-field-template-property-token')
    ).toHaveClass('core-object-field-template-property-full-width');
    expect(
      container.querySelector(
        '.core-object-field-template-property-secureConnectBundle'
      )
    ).toHaveClass('core-object-field-template-property-full-width');
  });

  it('disables static AWS credentials at the root when IAM auth is enabled', () => {
    render(
      <CoreObjectFieldTemplate
        {...{
          fieldPathId: { $id: 'root/securityConfig', path: ['securityConfig'] },
          formData: { enabled: true },
          registry: {} as ObjectFieldTemplateProps['registry'],
          schema: {},
          title: 'AWS S3 Storage Config',
          onAddProperty: jest.fn(),
          properties: [
            {
              content: <div>enabled field</div>,
              hidden: false,
              name: 'enabled',
            },
            {
              content: (
                <input
                  aria-label="awsAccessKeyId"
                  data-testid="generic-awsAccessKeyId"
                />
              ),
              hidden: false,
              name: 'awsAccessKeyId',
            },
            {
              content: (
                <input
                  aria-label="awsSecretAccessKey"
                  data-testid="generic-awsSecretAccessKey"
                />
              ),
              hidden: false,
              name: 'awsSecretAccessKey',
            },
            {
              content: <div>region field</div>,
              hidden: false,
              name: 'awsRegion',
            },
          ],
        }}
      />
    );

    expect(screen.getByTestId('generic-awsAccessKeyId')).toBeDisabled();
    expect(screen.getByTestId('generic-awsSecretAccessKey')).toBeDisabled();
  });

  it('renders wrap-if-additional as plain children when not an additional property', () => {
    render(
      <CoreWrapIfAdditionalTemplate
        {...({
          id: 'field-id',
          label: 'myKey',
          schema: {},
          disabled: false,
          readonly: false,
          onKeyRename: jest.fn(),
          onRemoveProperty: jest.fn(),
          registry: {} as WrapIfAdditionalTemplateProps['registry'],
        } as unknown as WrapIfAdditionalTemplateProps)}>
        <div>plain child</div>
      </CoreWrapIfAdditionalTemplate>
    );

    expect(screen.getByText('plain child')).toBeInTheDocument();
    expect(screen.queryByPlaceholderText('label.key')).not.toBeInTheDocument();
  });

  it('renders wrap-if-additional key input and calls handlers for additional properties', () => {
    const onKeyRename = jest.fn();
    const onRemoveProperty = jest.fn();

    render(
      <CoreWrapIfAdditionalTemplate
        {...({
          id: 'field-id',
          label: 'myKey',
          schema: { [ADDITIONAL_PROPERTY_FLAG]: true },
          disabled: false,
          readonly: false,
          onKeyRename,
          onRemoveProperty,
          registry: {} as WrapIfAdditionalTemplateProps['registry'],
        } as unknown as WrapIfAdditionalTemplateProps)}>
        <div>value child</div>
      </CoreWrapIfAdditionalTemplate>
    );

    expect(screen.getByText('value child')).toBeInTheDocument();
    expect(screen.getByText('=')).toBeInTheDocument();
    expect(screen.getByPlaceholderText('label.key')).toHaveValue('myKey');

    const keyInput = screen.getByDisplayValue('myKey');

    fireEvent.change(keyInput, { target: { value: 'newKey' } });
    fireEvent.blur(keyInput);

    expect(onKeyRename).toHaveBeenCalledWith('newKey');

    fireEvent.click(screen.getByRole('button', { name: 'label.remove' }));

    expect(onRemoveProperty).toHaveBeenCalled();
  });

  it('renders de-duplicated field errors only when errors exist', () => {
    const fieldErrorBase: Omit<FieldErrorProps, 'errors'> = {
      fieldPathId: { $id: 'field-id', path: [] },
      registry: {} as FieldErrorProps['registry'],
      schema: { $id: 'schema-id' },
    };

    const { rerender } = render(
      <CoreFieldErrorTemplate
        {...fieldErrorBase}
        errors={['Required', 'Required', 'Invalid']}
      />
    );

    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(screen.getByText('Required')).toBeInTheDocument();
    expect(screen.getByText('Invalid')).toBeInTheDocument();

    rerender(<CoreFieldErrorTemplate {...fieldErrorBase} errors={[]} />);

    expect(screen.queryByRole('list')).not.toBeInTheDocument();
  });
});
