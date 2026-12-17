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

import '@testing-library/jest-dom';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { AxiosError } from 'axios';
import React from 'react';
import {
  DataContract,
  EntityStatus,
} from '../../../generated/entity/data/dataContract';
import {
  createContract,
  createOrUpdateContract,
  createOrUpdateContractFromODCSYaml,
  deleteContractById,
  getContractById,
  importContractFromODCSYaml,
  parseODCSYaml,
  updateContract,
  validateContract,
  validateODCSYaml,
} from '../../../rest/contractAPI';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import ContractImportModal from './ODCSImportModal.component';

jest.mock('@openmetadata/ui-core-components', () => ({
  Badge: jest.fn(({ children }: { children: React.ReactNode }) => (
    <span>{children}</span>
  )),
  BadgeWithIcon: jest.fn(({ children }: { children: React.ReactNode }) => (
    <span>{children}</span>
  )),
  Box: jest.fn(
    ({
      children,
      className,
      ...rest
    }: {
      children?: React.ReactNode;
      className?: string;
      [key: string]: unknown;
    }) => (
      <div className={className} {...rest}>
        {children}
      </div>
    )
  ),
  Button: jest.fn(
    ({
      children,
      isDisabled,
      onClick,
      ...rest
    }: {
      children: React.ReactNode;
      isDisabled?: boolean;
      onClick?: () => void;
      [key: string]: unknown;
    }) => (
      <button disabled={isDisabled} onClick={onClick} {...rest}>
        {children}
      </button>
    )
  ),
  ButtonUtility: jest.fn(
    ({
      onClick,
      ...rest
    }: {
      onClick?: () => void;
      [key: string]: unknown;
    }) => <button onClick={onClick} {...rest} />
  ),
  Checkbox: jest.fn(
    ({
      hint,
      isDisabled,
      isSelected,
      label,
      onChange,
      ...rest
    }: {
      hint?: React.ReactNode;
      isDisabled?: boolean;
      isSelected?: boolean;
      label?: React.ReactNode;
      onChange?: (selected: boolean) => void;
      [key: string]: unknown;
    }) => (
      <div>
        <input
          aria-label={String(label)}
          checked={isSelected}
          disabled={isDisabled}
          type="checkbox"
          onChange={(e) => onChange?.(e.target.checked)}
          {...rest}
        />
        <span>{hint}</span>
      </div>
    )
  ),
  Card: Object.assign(
    jest.fn(
      ({
        children,
        className,
      }: {
        children?: React.ReactNode;
        className?: string;
      }) => <div className={className}>{children}</div>
    ),
    {
      Content: jest.fn(({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      )),
      Footer: jest.fn(({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      )),
      Header: jest.fn(({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      )),
    }
  ),
  FileUploadDropZone: jest.fn(
    ({
      accept,
      clickToUploadLabel,
      hint,
      'input-data-testid': inputTestId,
      onDropFiles,
      orDragAndDropLabel,
    }: {
      accept?: string;
      clickToUploadLabel?: string;
      hint?: string;
      'input-data-testid'?: string;
      onDropFiles?: (f: FileList) => void;
      orDragAndDropLabel?: string;
    }) => {
      const isAccepted = (fileName: string) =>
        !accept ||
        accept.split(',').some((ext) => fileName.endsWith(ext.trim()));
      const handleDrop = (e: React.DragEvent<HTMLDivElement>) => {
        e.preventDefault();
        const raw = e.dataTransfer?.files;
        const files: File[] = raw ? Array.from(raw as unknown as File[]) : [];
        const accepted = files.filter((f) => isAccepted(f.name));
        if (accepted.length > 0) {
          onDropFiles?.(accepted as unknown as FileList);
        }
      };

      return (
        <div
          role="presentation"
          onDragLeave={(e) => e.preventDefault()}
          onDragOver={(e) => e.preventDefault()}
          onDrop={handleDrop}>
          <span>{clickToUploadLabel}</span>
          <span>{orDragAndDropLabel}</span>
          {hint && <span>{hint}</span>}
          <input
            aria-label={inputTestId ?? 'file-upload-input'}
            data-testid={inputTestId ?? 'file-upload-input'}
            type="file"
            onChange={(e) => e.target.files && onDropFiles?.(e.target.files)}
          />
        </div>
      );
    }
  ),
  Dialog: Object.assign(
    jest.fn(
      ({
        children,
        onClose,
      }: {
        children: React.ReactNode;
        onClose?: () => void;
      }) => (
        <div data-testid="import-contract-modal">
          <button data-testid="dialog-close-button" onClick={onClose}>
            close
          </button>
          {children}
        </div>
      )
    ),
    {
      Content: jest.fn(({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      )),
      Footer: jest.fn(({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      )),
      Header: jest.fn(({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      )),
    }
  ),
  Modal: jest.fn(({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  )),
  ModalOverlay: jest.fn(
    ({ children, isOpen }: { children: React.ReactNode; isOpen?: boolean }) =>
      isOpen ? <div data-testid="modal-overlay">{children}</div> : null
  ),
  RadioButton: jest.fn(
    ({
      value,
      className,
      checked,
      onChange,
    }: {
      value: string;
      className?: string;
      checked?: boolean;
      onChange?: React.ChangeEventHandler<HTMLInputElement>;
    }) => (
      <input
        aria-label={value}
        checked={checked}
        className={className}
        type="radio"
        value={value}
        onChange={onChange ?? (() => undefined)}
      />
    )
  ),
  RadioGroup: jest.fn(
    ({
      children,
      onChange,
      value,
    }: {
      children: React.ReactNode;
      onChange?: (value: string) => void;
      value?: string;
    }) => {
      const handleRadioChange = (e: React.ChangeEvent<HTMLInputElement>) =>
        onChange?.(e.target.value);
      const cloneChildren = (node: React.ReactNode): React.ReactNode =>
        React.Children.map(node, (c) => {
          if (!React.isValidElement(c)) {
            return c;
          }
          const cProps = c.props as Record<string, unknown>;
          const newProps: Record<string, unknown> = {};
          if (cProps.value !== undefined) {
            newProps.checked = cProps.value === value;
            newProps.onChange = handleRadioChange;
          }
          if (cProps.children) {
            newProps.children = cloneChildren(
              cProps.children as React.ReactNode
            );
          }

          return React.cloneElement(c, newProps);
        });
      const childrenWithChecked = React.Children.map(children, (child) => {
        if (!React.isValidElement(child)) {
          return child;
        }

        return cloneChildren(child);
      });

      return (
        <div
          data-testid="radio-group"
          data-value={value}
          onChange={(e: React.ChangeEvent<HTMLInputElement>) =>
            onChange?.(e.target.value)
          }>
          {childrenWithChecked}
        </div>
      );
    }
  ),
  Select: jest.fn(
    ({
      items,
      onSelectionChange,
      placeholder,
      selectedKey,
    }: {
      items?: Array<{ id: string; label?: string }>;
      onSelectionChange?: (key: string | null) => void;
      placeholder?: string;
      selectedKey?: string | null;
    }) => (
      <select
        data-testid="schema-object-select"
        value={selectedKey ?? ''}
        onChange={(e) => onSelectionChange?.(e.target.value || null)}>
        <option value="">{placeholder}</option>
        {items?.map((item) => (
          <option key={item.id} value={item.id}>
            {item.label}
          </option>
        ))}
      </select>
    )
  ),
  Typography: jest.fn(
    ({
      as: Tag = 'span',
      children,
      className,
      ...rest
    }: {
      as?: React.ElementType;
      children?: React.ReactNode;
      className?: string;
      [key: string]: unknown;
    }) => (
      <Tag className={className} {...rest}>
        {children}
      </Tag>
    )
  ),
}));

jest.mock('../../../rest/contractAPI', () => ({
  createContract: jest.fn(),
  createOrUpdateContract: jest.fn(),
  createOrUpdateContractFromODCSYaml: jest.fn(),
  deleteContractById: jest.fn(),
  getContractById: jest.fn(),
  importContractFromODCSYaml: jest.fn(),
  parseODCSYaml: jest.fn(),
  updateContract: jest.fn(),
  validateContract: jest.fn(),
  validateODCSYaml: jest.fn(),
}));

jest.mock(
  '../../data-contract/ODCSImportReport/ODCSImportReport',
  () =>
    function ODCSImportReportStub() {
      return <div data-testid="odcs-import-report" />;
    }
);

jest.mock(
  '../../data-contract/ODCSImportSummary/ODCSImportSummary',
  () =>
    function ODCSImportSummaryStub() {
      return <div data-testid="odcs-import-summary" />;
    }
);

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: Record<string, string>) => {
      const translations: Record<string, string> = {
        'label.cancel': 'Cancel',
        'label.import': 'Import',
        'label.import-odcs-contract': 'Import ODCS Contract',
        'label.import-contract': 'Import Contract',
        'label.file': 'File',
        'label.contract-preview': 'Contract Preview',
        'label.name': 'Name',
        'label.display-name': 'Display Name',
        'label.version': 'Version',
        'label.status': 'Status',
        'label.includes': 'Includes',
        'label.schema': 'Schema',
        'label.sla': 'SLA',
        'label.security': 'Security',
        'label.team': 'Team',
        'label.semantic-plural': 'Semantics',
        'label.none': 'None',
        'label.not-specified': 'Not specified',
        'label.what-will-happen': 'What will happen',
        'label.merge-with-existing': 'Merge with existing',
        'label.replace-existing': 'Replace existing',
        'label.odcs-contract': 'ODCS Contract',
        'label.contract': 'Contract',
        'message.drag-drop-odcs-file': 'Drag and drop ODCS file here',
        'message.drag-drop-openmetadata-file':
          'Drag and drop OpenMetadata file here',
        'label.supports-yaml-format': 'Supports YAML format',
        'message.invalid-odcs-contract-format': 'Invalid ODCS contract format',
        'message.invalid-openmetadata-contract-format':
          'Invalid OpenMetadata contract format',
        'message.existing-contract-detected': 'Existing contract detected',
        'message.choose-import-mode': 'Choose import mode',
        'message.import-mode-merge-description':
          'Merge imported data with existing contract',
        'message.import-mode-replace-description':
          'Overwrite all contract fields with imported ODCS',
        'message.import-odcs-merge-preserve-id':
          'Preserve existing contract ID',
        'message.import-odcs-merge-update-fields':
          'Update fields from imported contract',
        'message.import-odcs-merge-preserve-reviewers':
          'Preserve existing reviewers',
        'message.import-odcs-merge-deep-merge-sla': 'Deep merge SLA properties',
        'message.import-odcs-replace-overwrite-all':
          'All contract fields will be overwritten',
        'message.import-odcs-replace-preserve-id':
          'Contract ID will be preserved',
        'message.import-odcs-replace-preserve-history':
          'Execution history will be preserved',
        'message.entity-imported-successfully': `${options?.entity} imported successfully`,
        'message.multi-object-contract-detected':
          'This contract contains multiple schema objects',
        'message.select-schema-object-to-import':
          'Select which schema object to import',
        'label.select-schema-object': 'Select Schema Object',
        'label.parse-error': 'Parse Error',
        'label.failed': 'Failed',
        'message.invalid-odcs-contract-format-required-fields':
          'The following fields are required: APIVersion, Kind, Status',
        'label.syntax': 'Syntax',
        'label.invalid': 'Invalid',
        'label.valid': 'Valid',
        'message.validating-contract-schema': 'Validating contract schema...',
        'label.schema-validation': 'Schema Validation',
        'label.passed': 'Passed',
        'message.schema-validation-passed':
          'Schema validation passed ({{count}} field(s) verified)',
        'message.contract-syntax-valid': 'Contract syntax is valid',
        'label.field-plural-lowercase': 'fields',
        'label.verified': 'verified',
        'label.error': 'error',
        'label.not-found-lowercase': 'not found',
        'label.replace-entire-contract': 'Replace entire contract',
        'message.please-select-action-below': 'Please select an action below.',
        'label.click-to-upload': 'Click to upload',
        'label.or-drag-and-drop': 'or drag and drop',
        'message.upload-file-description':
          'Upload a contract file to import or validate',
        'label.contract-validation': 'Contract Validation',
        'label.validation-failed': 'Validation Failed',
        'label.error-plural': 'Errors',
        'label.import-with-warnings': 'Import with Warnings',
        'label.create-test-cases-from-quality-rules':
          'Create Test Cases from Quality Rules',
      };

      return translations[key] || key;
    },
  }),
}));

const mockOnClose = jest.fn();
const mockOnSuccess = jest.fn();

const mockExistingContract: DataContract = {
  id: 'existing-contract-id',
  name: 'Existing Contract',
  entity: { id: 'table-1', type: 'table' },
};

const mockImportedContract: DataContract = {
  id: 'imported-contract-id',
  name: 'Imported Contract',
  entity: { id: 'table-1', type: 'table' },
};

const validODCSYaml = `apiVersion: v3.1.0
kind: DataContract
id: test-contract
name: Test Contract
version: '1.0.0'
status: active
description:
  purpose: Test contract for unit testing
schema:
  - name: users
    properties:
      - name: id
        logicalType: string
slaProperties:
  - property: freshness
    value: '24'
    unit: hours
roles:
  - name: admin
    access: readWrite
team:
  - name: data-team
    role: owner`;

const validODCSYamlMinimal = `apiVersion: v3.1.0
kind: DataContract
id: minimal-contract
version: '1.0.0'
status: draft`;

const invalidODCSYaml = `name: Invalid Contract
version: '1.0.0'`;

const malformedYaml = `apiVersion: v3.1.0
kind: DataContract
  invalid: indentation
    broken: yaml`;

const validOpenMetadataYaml = `name: om-contract
displayName: OM Contract
description: Test OpenMetadata contract
entity:
  id: table-1
  type: table
schema:
  - name: users
sla:
  target: 99.9
security:
  level: high
semantics:
  - name: customer`;

const multiObjectODCSYaml = `apiVersion: v3.1.0
kind: DataContract
id: multi-object-contract
name: Multi Object Contract
version: '1.0.0'
status: active
schema:
  - name: users
  - name: orders
  - name: products`;

describe('ContractImportModal', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getContractById as jest.Mock).mockResolvedValue(mockExistingContract);
    (parseODCSYaml as jest.Mock).mockResolvedValue({
      schemaObjects: ['users'],
      hasMultipleObjects: false,
    });
    (validateODCSYaml as jest.Mock).mockResolvedValue({
      valid: true,
      schemaValidation: {
        passed: 1,
        failed: 0,
        total: 1,
        failedFields: [],
      },
    });
    (validateContract as jest.Mock).mockResolvedValue({
      valid: true,
      schemaValidation: {
        passed: 1,
        failed: 0,
        total: 1,
        failedFields: [],
      },
    });
  });

  describe('Rendering', () => {
    it('should render modal when visible is true', () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      expect(screen.getByText('Import ODCS Contract')).toBeInTheDocument();
    });

    it('should not render modal content when visible is false', () => {
      render(
        <ContractImportModal
          entityId="table-1"
          entityType="table"
          format="odcs"
          visible={false}
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      expect(
        screen.queryByText('Import ODCS Contract')
      ).not.toBeInTheDocument();
    });

    it('should show file upload area initially', () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      expect(screen.getByText('Click to upload')).toBeInTheDocument();
      expect(screen.getByText(/or drag and drop/)).toBeInTheDocument();
      expect(screen.getByText('Supports YAML format')).toBeInTheDocument();
    });

    it('should have Import button disabled initially', () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const importButton = screen.getByRole('button', { name: 'Import' });

      expect(importButton).toBeDisabled();
    });

    it('should render OpenMetadata format modal title', () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      expect(screen.getByText('Import Contract')).toBeInTheDocument();
    });
  });

  describe('File Upload', () => {
    it('should accept YAML files and show preview', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('contract.yaml')).toBeInTheDocument();
      });
    });

    it('should show contract preview after valid file upload', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
        expect(screen.getByText(/Test Contract/)).toBeInTheDocument();
        expect(screen.getByText(/1.0.0/)).toBeInTheDocument();
        expect(screen.getByText(/active/)).toBeInTheDocument();
      });
    });

    it('should show includes section with detected features', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
      });

      await waitFor(() => {
        expect(screen.getByText('Schema')).toBeInTheDocument();
        expect(screen.getByText('SLA')).toBeInTheDocument();
        expect(screen.getByText('Security')).toBeInTheDocument();
        expect(screen.getByText('Team')).toBeInTheDocument();
      });
    });

    it('should show error for invalid ODCS format', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([invalidODCSYaml], 'invalid.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(
          screen.getByText(
            'The following fields are required: APIVersion, Kind, Status'
          )
        ).toBeInTheDocument();
        expect(screen.getByText('Parse Error')).toBeInTheDocument();
      });
    });

    it('should disable Import button when parse error occurs', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([invalidODCSYaml], 'invalid.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        const importButton = screen.getByRole('button', { name: 'Import' });

        expect(importButton).toBeDisabled();
      });
    });

    it('should enable Import button for valid file', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYamlMinimal], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        const importButton = screen.getByRole('button', { name: 'Import' });

        expect(importButton).not.toBeDisabled();
      });
    });

    it('should not process file if no file is selected', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [] } });
      });

      expect(screen.queryByText('contract.yaml')).not.toBeInTheDocument();
    });
  });

  describe('Drag and Drop', () => {
    it('should handle drag over event', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const dropZone = screen
        .getByText('Click to upload')
        .closest('div') as HTMLElement;

      await act(async () => {
        fireEvent.dragOver(dropZone, { preventDefault: jest.fn() });
      });

      expect(dropZone).toBeInTheDocument();
    });

    it('should handle drag leave event', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const dropZone = screen
        .getByText('Click to upload')
        .closest('div') as HTMLElement;

      await act(async () => {
        fireEvent.dragLeave(dropZone, { preventDefault: jest.fn() });
      });

      expect(dropZone).toBeInTheDocument();
    });

    it('should handle valid file drop', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const dropZone = screen
        .getByText('Click to upload')
        .closest('div') as HTMLElement;

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      await act(async () => {
        fireEvent.drop(dropZone, {
          dataTransfer: { files: [file] },
        });
      });

      await waitFor(() => {
        expect(screen.getByText('contract.yaml')).toBeInTheDocument();
      });
    });

    it('should ignore invalid file extensions on drop', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const dropZone = screen
        .getByText('Click to upload')
        .closest('div') as HTMLElement;

      const file = new File(['invalid'], 'contract.txt', {
        type: 'text/plain',
      });

      await act(async () => {
        fireEvent.drop(dropZone, {
          dataTransfer: { files: [file] },
        });
      });

      expect(screen.queryByText('contract.txt')).not.toBeInTheDocument();
    });

    it('should handle drop with no files', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const dropZone = screen
        .getByText('Click to upload')
        .closest('div') as HTMLElement;

      await act(async () => {
        fireEvent.drop(dropZone, {
          dataTransfer: { files: [] },
        });
      });

      expect(screen.getByText('Click to upload')).toBeInTheDocument();
    });
  });

  describe('File Removal', () => {
    it('should remove file when delete button is clicked', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('contract.yaml')).toBeInTheDocument();
      });

      const removeButton = screen.getByTestId('remove-file-button');

      await act(async () => {
        fireEvent.click(removeButton);
      });

      await waitFor(() => {
        expect(screen.getByText('Click to upload')).toBeInTheDocument();
      });
    });
  });

  describe('Existing Contract Detection', () => {
    it('should show merge/replace options when existing contract is provided', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(
          screen.getByText('Existing contract detected')
        ).toBeInTheDocument();
        expect(screen.getByText('Merge with existing')).toBeInTheDocument();
        expect(screen.getByText('Replace entire contract')).toBeInTheDocument();
      });
    });

    it('should not show merge/replace options when no existing contract', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={null}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(
          screen.queryByText('Existing contract detected')
        ).not.toBeInTheDocument();
        expect(
          screen.queryByText('Merge with existing')
        ).not.toBeInTheDocument();
      });
    });

    it('should default to merge mode', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Merge with existing')).toBeInTheDocument();
      });

      const mergeRadio = screen.getByDisplayValue('merge');

      expect(mergeRadio).toBeChecked();
    });

    it('should show merge description when merge mode is selected', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(
          screen.getByText('Merge imported data with existing contract')
        ).toBeInTheDocument();
      });
    });

    it('should switch to replace mode when replace option is clicked', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Replace entire contract')).toBeInTheDocument();
      });

      const replaceRadio = screen.getByDisplayValue('replace');
      fireEvent.click(replaceRadio);

      await waitFor(() => {
        expect(replaceRadio).toBeChecked();
      });
    });
  });

  describe('Validation Panel', () => {
    it('should show validation loading state', async () => {
      (validateODCSYaml as jest.Mock).mockImplementation(
        () =>
          new Promise((resolve) =>
            setTimeout(
              () =>
                resolve({ passed: 1, failed: 0, total: 1, failedFields: [] }),
              100
            )
          )
      );

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(
          screen.getByText('Validating contract schema...')
        ).toBeInTheDocument();
      });
    });

    it('should show validation passed state', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Schema Validation')).toBeInTheDocument();
        expect(screen.getByText('Passed')).toBeInTheDocument();
      });
    });

    it('should show validation failed state with failed fields', async () => {
      (validateODCSYaml as jest.Mock).mockResolvedValue({
        valid: false,
        schemaValidation: {
          passed: 0,
          failed: 2,
          total: 2,
          failedFields: ['field1', 'field2'],
        },
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Failed')).toBeInTheDocument();
        expect(screen.getByText(/field1.*not found/i)).toBeInTheDocument();
        expect(screen.getByText(/field2.*not found/i)).toBeInTheDocument();
      });
    });

    it('should show server validation error', async () => {
      (validateODCSYaml as jest.Mock).mockRejectedValue(
        new Error('Server validation error')
      );

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Server validation error')).toBeInTheDocument();
      });
    });

    it('should show entity validation errors when entityErrors are present', async () => {
      (validateODCSYaml as jest.Mock).mockResolvedValue({
        valid: false,
        entityErrors: [
          'name must match "^((?!::).)*$"',
          'name size must be between 1 and 256',
        ],
        schemaValidation: {
          passed: 1,
          failed: 0,
          total: 1,
          failedFields: [],
        },
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('entity-validation-error-panel')
        ).toBeInTheDocument();
        expect(screen.getByText('Contract Validation')).toBeInTheDocument();
        expect(screen.getByText('Failed')).toBeInTheDocument();
        expect(
          screen.getByText('name must match "^((?!::).)*$"')
        ).toBeInTheDocument();
        expect(
          screen.getByText('name size must be between 1 and 256')
        ).toBeInTheDocument();
      });
    });

    it('should show constraint errors when constraintErrors are present', async () => {
      (validateODCSYaml as jest.Mock).mockResolvedValue({
        valid: false,
        constraintErrors: [
          'Entity type "unsupported" is not supported for data contracts',
        ],
        schemaValidation: {
          passed: 0,
          failed: 0,
          total: 0,
          failedFields: [],
        },
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('entity-validation-error-panel')
        ).toBeInTheDocument();
        expect(
          screen.getByText(
            'Entity type "unsupported" is not supported for data contracts'
          )
        ).toBeInTheDocument();
      });
    });

    it('should disable import button when entity errors are present', async () => {
      (validateODCSYaml as jest.Mock).mockResolvedValue({
        valid: false,
        entityErrors: ['name size must be between 1 and 256'],
        schemaValidation: {
          passed: 1,
          failed: 0,
          total: 1,
          failedFields: [],
        },
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        const importButton = screen.getByRole('button', { name: 'Import' });

        expect(importButton).toBeDisabled();
      });
    });
  });

  describe('Multiple Schema Objects', () => {
    it('should call parseODCSYaml when multiple schema objects exist', async () => {
      (parseODCSYaml as jest.Mock).mockResolvedValue({
        schemaObjects: ['users', 'orders', 'products'],
        hasMultipleObjects: true,
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityName="users"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([multiObjectODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(parseODCSYaml).toHaveBeenCalledWith(multiObjectODCSYaml);
      });
    });

    it('should auto-select matching entity name and call validateODCSYaml', async () => {
      (parseODCSYaml as jest.Mock).mockResolvedValue({
        schemaObjects: ['users', 'orders', 'products'],
        hasMultipleObjects: true,
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityName="users"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([multiObjectODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(validateODCSYaml).toHaveBeenCalledWith(
          expect.any(String),
          'table-1',
          'table',
          'users',
          true
        );
      });
    });

    it('should disable import button when no object is selected for multi-object contract', async () => {
      (parseODCSYaml as jest.Mock).mockResolvedValue({
        schemaObjects: ['users', 'orders', 'products'],
        hasMultipleObjects: true,
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([multiObjectODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        const importButton = screen.getByRole('button', { name: 'Import' });

        expect(importButton).toBeDisabled();
      });
    });

    it('should allow selecting a schema object from the selector', async () => {
      (parseODCSYaml as jest.Mock).mockResolvedValue({
        schemaObjects: ['users', 'orders', 'products'],
        hasMultipleObjects: true,
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([multiObjectODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        const objectSelector = screen.getByTestId('schema-object-select');

        expect(objectSelector).toBeInTheDocument();
      });

      const objectSelector = screen.getByTestId('schema-object-select');

      await act(async () => {
        fireEvent.change(objectSelector, { target: { value: 'orders' } });
      });

      await waitFor(() => {
        expect(validateODCSYaml).toHaveBeenCalledWith(
          expect.any(String),
          'table-1',
          'table',
          'orders',
          true
        );
      });
    });
  });

  describe('Import Flow', () => {
    const uploadOpenMetadataFileForReplace = async (content: string) => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, {
          target: {
            files: [
              new File([content], 'contract.yaml', {
                type: 'application/x-yaml',
              }),
            ],
          },
        });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
      });

      fireEvent.click(screen.getByDisplayValue('replace'));
    };

    it('should call importContractFromODCSYaml for new contract', async () => {
      (importContractFromODCSYaml as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={null}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Passed')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(importContractFromODCSYaml).toHaveBeenCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'users',
          true
        );
      });
    });

    it('should call createOrUpdateContractFromODCSYaml with merge mode', async () => {
      (createOrUpdateContractFromODCSYaml as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Passed')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(createOrUpdateContractFromODCSYaml).toHaveBeenCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'merge',
          'users',
          true
        );
        expect(deleteContractById).not.toHaveBeenCalled();
      });
    });

    it('should call createOrUpdateContractFromODCSYaml with replace mode', async () => {
      (createOrUpdateContractFromODCSYaml as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Passed')).toBeInTheDocument();
      });

      const replaceRadio = screen.getByDisplayValue('replace');
      fireEvent.click(replaceRadio);

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(createOrUpdateContractFromODCSYaml).toHaveBeenCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'replace',
          'users',
          true
        );
      });
    });

    it('should show success toast on successful import', async () => {
      (importContractFromODCSYaml as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={null}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Passed')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(showSuccessToast).toHaveBeenCalledWith(
          'ODCS Contract imported successfully'
        );
        expect(mockOnSuccess).toHaveBeenCalledWith(mockImportedContract);
      });
    });

    it('should show error toast on import failure', async () => {
      const mockError = new AxiosError('Import failed');
      (importContractFromODCSYaml as jest.Mock).mockRejectedValue(mockError);

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={null}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Passed')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalledWith(mockError);
        expect(mockOnSuccess).not.toHaveBeenCalled();
      });
    });

    it('should close modal on successful import', async () => {
      (importContractFromODCSYaml as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={null}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Passed')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(mockOnClose).toHaveBeenCalled();
      });
    });

    it('should handle OpenMetadata import for new contract', async () => {
      (createContract as jest.Mock).mockResolvedValue(mockImportedContract);

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={null}
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validOpenMetadataYaml], 'om-contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(createContract).toHaveBeenCalled();
        expect(showSuccessToast).toHaveBeenCalledWith(
          'Contract imported successfully'
        );
        expect(mockOnSuccess).toHaveBeenCalledWith(mockImportedContract);
      });
    });

    it('should replace an existing contract with one upsert that keeps its name', async () => {
      (createOrUpdateContract as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      await uploadOpenMetadataFileForReplace(validOpenMetadataYaml);

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Import' }));
      });

      await waitFor(() => {
        expect(mockOnSuccess).toHaveBeenCalledWith(mockImportedContract);
      });

      expect(createOrUpdateContract).toHaveBeenCalledTimes(1);
      expect(createOrUpdateContract).toHaveBeenCalledWith(
        expect.objectContaining({
          name: mockExistingContract.name,
          displayName: 'OM Contract',
          entity: { id: 'table-1', type: 'table' },
          odcsQualityRules: [],
          odcsElementExtensions: [],
          odcsPreservedFields: {},
        })
      );
      expect(deleteContractById).not.toHaveBeenCalled();
      expect(createContract).not.toHaveBeenCalled();
    });

    it('should keep the ODCS fields a replace file sets', async () => {
      (createOrUpdateContract as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      await uploadOpenMetadataFileForReplace(`${validOpenMetadataYaml}
odcsPreservedFields:
  slaDefaultElement: id`);

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Import' }));
      });

      await waitFor(() => {
        expect(createOrUpdateContract).toHaveBeenCalledWith(
          expect.objectContaining({
            odcsQualityRules: [],
            odcsPreservedFields: { slaDefaultElement: 'id' },
          })
        );
      });
    });

    it('should leave the existing contract in place when a replace import is rejected', async () => {
      const rejection = new AxiosError(
        'Schema validation failed. The following fields specified in the data contract do not exist in the table: only_in_b'
      );
      (createOrUpdateContract as jest.Mock).mockRejectedValue(rejection);

      await uploadOpenMetadataFileForReplace(validOpenMetadataYaml);

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Import' }));
      });

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalledWith(rejection);
      });

      expect(deleteContractById).not.toHaveBeenCalled();
      expect(mockOnSuccess).not.toHaveBeenCalled();
    });

    it('should validate the file against the asset it is imported into', async () => {
      const yamlFromOtherTable = `name: repro_contract_from_b
entity:
  id: table-b
  type: table
schema:
  - name: only_in_b
    dataType: STRING`;

      await uploadOpenMetadataFileForReplace(yamlFromOtherTable);

      await waitFor(() => {
        expect(validateContract).toHaveBeenCalledWith(
          expect.objectContaining({
            name: 'repro_contract_from_b',
            entity: { id: 'table-1', type: 'table' },
          })
        );
      });
    });

    it('should handle OpenMetadata import with merge mode for existing contract', async () => {
      (updateContract as jest.Mock).mockResolvedValue(mockImportedContract);

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={mockExistingContract}
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validOpenMetadataYaml], 'om-contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(updateContract).toHaveBeenCalled();
        expect(deleteContractById).not.toHaveBeenCalled();
        expect(mockOnSuccess).toHaveBeenCalledWith(mockImportedContract);
      });
    });

    it('should diff a merge against the stored contract, not the effective one shown', async () => {
      (updateContract as jest.Mock).mockResolvedValue(mockImportedContract);
      (getContractById as jest.Mock).mockResolvedValue({
        ...mockExistingContract,
        entityStatus: EntityStatus.Draft,
      });

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={{
            ...mockExistingContract,
            entityStatus: EntityStatus.Approved,
          }}
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File(
        ['name: om-contract\nentityStatus: Approved'],
        'om-contract.yaml',
        { type: 'application/x-yaml' }
      );

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Import' }));
      });

      await waitFor(() => {
        expect(getContractById).toHaveBeenCalledWith('existing-contract-id', [
          'owners',
        ]);

        const [contractId, patchOps] = (updateContract as jest.Mock).mock
          .calls[0];

        expect(contractId).toBe('existing-contract-id');
        expect(patchOps).toContainEqual({
          op: 'replace',
          path: '/entityStatus',
          value: 'Approved',
        });
      });
    });

    it('should convert termsOfUse from string to object in merge mode patch', async () => {
      (updateContract as jest.Mock).mockResolvedValue(mockImportedContract);

      const existingWithTerms: DataContract = {
        ...mockExistingContract,
        termsOfUse: { content: 'Original terms', inherited: true },
      };
      (getContractById as jest.Mock).mockResolvedValue(existingWithTerms);

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={existingWithTerms}
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const yamlWithStringTerms = `name: om-contract
termsOfUse: Updated terms`;

      const file = new File([yamlWithStringTerms], 'om-contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
      });

      const importButton = screen.getByRole('button', { name: 'Import' });

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(updateContract).toHaveBeenCalled();

        const [, patchOps] = (updateContract as jest.Mock).mock.calls[0];

        const termsOfUsePatch = patchOps.find(
          (op: { path: string }) => op.path === '/termsOfUse/content'
        );

        expect(termsOfUsePatch).toBeDefined();
        expect(termsOfUsePatch.value).toBe('Updated terms');

        const noStringReplace = patchOps.every(
          (op: { path: string; value: unknown }) =>
            !(op.path === '/termsOfUse' && typeof op.value === 'string')
        );

        expect(noStringReplace).toBe(true);
      });
    });
  });

  describe('Modal Actions', () => {
    it('should call onClose when Cancel button is clicked', () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const cancelButton = screen.getByRole('button', { name: 'Cancel' });
      fireEvent.click(cancelButton);

      expect(mockOnClose).toHaveBeenCalled();
    });

    it('should reset state when modal is closed', async () => {
      const { rerender } = render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('contract.yaml')).toBeInTheDocument();
      });

      const cancelButton = screen.getByRole('button', { name: 'Cancel' });
      fireEvent.click(cancelButton);

      rerender(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      expect(screen.getByText('Click to upload')).toBeInTheDocument();
    });

    it('should call onClose when close icon is clicked', () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const closeButton = screen.getByTestId('dialog-close-button');
      fireEvent.click(closeButton);

      expect(mockOnClose).toHaveBeenCalled();
    });
  });

  describe('Edge Cases', () => {
    it('should handle contract without name gracefully', async () => {
      const noNameYaml = `apiVersion: v3.1.0
kind: DataContract
version: '1.0.0'
status: active`;

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([noNameYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText(/Not specified/)).toBeInTheDocument();
      });
    });

    it('should handle contract with no optional sections', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYamlMinimal], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
        expect(screen.queryByText('Schema')).not.toBeInTheDocument();
        expect(screen.queryByText('SLA')).not.toBeInTheDocument();
      });
    });

    it('should handle malformed YAML gracefully', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([malformedYaml], 'malformed.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Parse Error')).toBeInTheDocument();
        expect(screen.getByText('Failed')).toBeInTheDocument();
      });
    });

    it('should handle OpenMetadata contract with display name', async () => {
      const omWithDisplayName = `name: test-contract
displayName: Test Display Name
description: Test
entity:
  id: table-1
  type: table`;

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([omWithDisplayName], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Test Display Name')).toBeInTheDocument();
      });
    });

    it('should handle parseODCSYaml error gracefully', async () => {
      (parseODCSYaml as jest.Mock).mockRejectedValue(new Error('Parse error'));

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
      });
    });

    it('should handle invalid OpenMetadata format', async () => {
      const invalidOMYaml = `description: No name field
version: 1.0`;

      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([invalidOMYaml], 'invalid-om.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Parse Error')).toBeInTheDocument();
        expect(screen.getByText('Failed')).toBeInTheDocument();
      });
    });
  });

  describe('OpenMetadata Format Preview', () => {
    it('should show OpenMetadata contract features in preview', async () => {
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          format="openmetadata"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

      const file = new File([validOpenMetadataYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });

      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });

      await waitFor(() => {
        expect(screen.getByText('Contract Preview')).toBeInTheDocument();
        expect(screen.getByText('Schema')).toBeInTheDocument();
        expect(screen.getByText('SLA')).toBeInTheDocument();
        expect(screen.getByText('Security')).toBeInTheDocument();
        expect(screen.getByText('Semantics')).toBeInTheDocument();
      });
    });
  });

  describe('ODCS Import Report', () => {
    const reportWithWarnings = {
      odcsVersion: 'v3.1.0',
      canImport: true,
      canCreateTestCases: true,
      issues: [
        {
          severity: 'warning',
          category: 'schema',
          field: 'businessName',
          message: '`businessName` is not imported.',
        },
      ],
      qualityRules: [
        {
          name: 'Row count range',
          outcome: 'testCase',
          testDefinition: 'tableRowCountToBeBetween',
          testCaseName: 'odcs_row_count_range',
        },
      ],
    };

    const uploadODCSFile = async () => {
      const file = new File([validODCSYaml], 'contract.yaml', {
        type: 'application/x-yaml',
      });
      const input = document.querySelector(
        'input[type="file"]'
      ) as HTMLInputElement;

      await act(async () => {
        fireEvent.change(input, { target: { files: [file] } });
      });
    };

    const renderModal = () =>
      render(
        <ContractImportModal
          visible
          entityId="table-1"
          entityType="table"
          existingContract={null}
          format="odcs"
          onClose={mockOnClose}
          onSuccess={mockOnSuccess}
        />
      );

    it('shows the import report and says the import comes with warnings', async () => {
      (validateODCSYaml as jest.Mock).mockResolvedValue({
        valid: true,
        odcsImportReport: reportWithWarnings,
      });

      renderModal();
      await uploadODCSFile();

      await waitFor(() => {
        expect(screen.getByTestId('odcs-import-summary')).toBeInTheDocument();
      });

      expect(screen.getByTestId('odcs-import-report')).toBeInTheDocument();
      expect(
        screen.getByRole('button', { name: 'Import with Warnings' })
      ).toBeEnabled();
    });

    it('turning test case creation off re-validates and imports without test cases', async () => {
      (validateODCSYaml as jest.Mock).mockResolvedValue({
        valid: true,
        odcsImportReport: reportWithWarnings,
      });
      (importContractFromODCSYaml as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      renderModal();
      await uploadODCSFile();

      const checkbox = await screen.findByTestId('create-test-cases-checkbox');

      await act(async () => {
        fireEvent.click(checkbox);
      });

      await waitFor(() => {
        expect(validateODCSYaml).toHaveBeenLastCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'users',
          false
        );
      });

      await act(async () => {
        fireEvent.click(
          screen.getByRole('button', { name: 'Import with Warnings' })
        );
      });

      await waitFor(() => {
        expect(importContractFromODCSYaml).toHaveBeenCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'users',
          false
        );
      });
    });

    it('lets a user without test case permission clear the option to unblock the import', async () => {
      (validateODCSYaml as jest.Mock)
        .mockResolvedValueOnce({
          valid: false,
          odcsImportReport: {
            ...reportWithWarnings,
            canImport: false,
            canCreateTestCases: false,
            issues: [
              ...reportWithWarnings.issues,
              {
                severity: 'blocking',
                category: 'quality',
                field: 'quality',
                message:
                  'You may not create test cases on this table. Import with createTestCases=false to keep the rules without running them.',
              },
            ],
          },
        })
        .mockResolvedValueOnce({
          valid: true,
          odcsImportReport: {
            ...reportWithWarnings,
            canCreateTestCases: false,
            qualityRules: [
              { ...reportWithWarnings.qualityRules[0], outcome: 'notExecuted' },
            ],
          },
        });
      (importContractFromODCSYaml as jest.Mock).mockResolvedValue(
        mockImportedContract
      );

      renderModal();
      await uploadODCSFile();

      const checkbox = await screen.findByTestId('create-test-cases-checkbox');

      await waitFor(() => {
        expect(screen.getByTestId('import-button')).toBeDisabled();
      });

      expect(checkbox).toBeEnabled();
      expect(checkbox).toBeChecked();
      expect(
        screen.getByText('message.no-permission-to-create-test-cases')
      ).toBeInTheDocument();

      await act(async () => {
        fireEvent.click(checkbox);
      });

      await waitFor(() => {
        expect(validateODCSYaml).toHaveBeenLastCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'users',
          false
        );
      });

      const importButton = await screen.findByRole('button', {
        name: 'Import with Warnings',
      });

      expect(importButton).toBeEnabled();
      expect(
        screen.queryByText('message.no-permission-to-create-test-cases')
      ).not.toBeInTheDocument();

      await act(async () => {
        fireEvent.click(importButton);
      });

      await waitFor(() => {
        expect(importContractFromODCSYaml).toHaveBeenCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'users',
          false
        );
      });
    });

    it('lets the user turn test case creation back on after clearing it', async () => {
      (validateODCSYaml as jest.Mock)
        .mockResolvedValueOnce({
          valid: true,
          odcsImportReport: reportWithWarnings,
        })
        .mockResolvedValueOnce({
          valid: true,
          odcsImportReport: {
            ...reportWithWarnings,
            canCreateTestCases: false,
          },
        })
        .mockResolvedValueOnce({
          valid: true,
          odcsImportReport: reportWithWarnings,
        });

      renderModal();
      await uploadODCSFile();

      const checkbox = await screen.findByTestId('create-test-cases-checkbox');

      await act(async () => {
        fireEvent.click(checkbox);
      });

      await waitFor(() => {
        expect(checkbox).toBeEnabled();
      });

      expect(checkbox).not.toBeChecked();
      expect(
        screen.queryByText('message.no-permission-to-create-test-cases')
      ).not.toBeInTheDocument();

      await act(async () => {
        fireEvent.click(checkbox);
      });

      await waitFor(() => {
        expect(validateODCSYaml).toHaveBeenLastCalledWith(
          validODCSYaml,
          'table-1',
          'table',
          'users',
          true
        );
      });

      expect(checkbox).toBeChecked();
    });

    it('keeps the test case checkbox disabled until re-validation answers', async () => {
      let answerRevalidation: (validation: unknown) => void = jest.fn();
      (validateODCSYaml as jest.Mock)
        .mockResolvedValueOnce({
          valid: true,
          odcsImportReport: reportWithWarnings,
        })
        .mockImplementationOnce(
          () =>
            new Promise((resolve) => {
              answerRevalidation = resolve;
            })
        );

      renderModal();
      await uploadODCSFile();

      const checkbox = await screen.findByTestId('create-test-cases-checkbox');

      await act(async () => {
        fireEvent.click(checkbox);
      });

      expect(checkbox).toBeDisabled();

      await act(async () => {
        answerRevalidation({
          valid: true,
          odcsImportReport: reportWithWarnings,
        });
      });

      expect(checkbox).toBeEnabled();
      expect(checkbox).not.toBeChecked();
    });

    it('ignores a validation that answers after a newer one', async () => {
      let answerFirstUpload: (validation: unknown) => void = jest.fn();
      (validateODCSYaml as jest.Mock)
        .mockImplementationOnce(
          () =>
            new Promise((resolve) => {
              answerFirstUpload = resolve;
            })
        )
        .mockResolvedValueOnce({
          valid: true,
          odcsImportReport: reportWithWarnings,
        });

      renderModal();
      await uploadODCSFile();
      const removeFile = await screen.findByTestId('remove-file-button');
      await act(async () => {
        fireEvent.click(removeFile);
      });
      await uploadODCSFile();

      await waitFor(() => {
        expect(
          screen.getByRole('button', { name: 'Import with Warnings' })
        ).toBeEnabled();
      });

      await act(async () => {
        answerFirstUpload({
          valid: false,
          odcsImportReport: { ...reportWithWarnings, canImport: false },
        });
      });

      expect(
        screen.getByRole('button', { name: 'Import with Warnings' })
      ).toBeEnabled();
    });

    it('disables the import when the report has blocking issues', async () => {
      (validateODCSYaml as jest.Mock).mockResolvedValue({
        valid: false,
        odcsImportReport: {
          ...reportWithWarnings,
          canImport: false,
          issues: [
            {
              severity: 'blocking',
              category: 'document',
              field: 'apiVersion',
              message: 'ODCS v9.0.0 is not supported.',
            },
          ],
        },
      });

      renderModal();
      await uploadODCSFile();

      await waitFor(() => {
        expect(screen.getByTestId('odcs-import-summary')).toBeInTheDocument();
      });

      expect(screen.getByTestId('import-button')).toBeDisabled();
    });
  });
});
