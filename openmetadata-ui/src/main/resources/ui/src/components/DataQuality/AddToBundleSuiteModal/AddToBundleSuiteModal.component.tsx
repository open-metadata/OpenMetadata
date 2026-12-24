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
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Select,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { debounce } from 'lodash';
import { Key, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { PAGE_SIZE_BASE } from '../../../constants/constants';
import { TestSuiteType } from '../../../enums/TestSuite.enum';
import { TestSuite } from '../../../generated/tests/testSuite';
import {
  addTestCasesToLogicalTestSuiteBulk,
  getListTestSuitesBySearch,
} from '../../../rest/testAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import observabilityRouterClassBase from '../../../utils/ObservabilityRouterClassBase';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { AddToBundleSuiteModalProps } from './AddToBundleSuiteModal.interface';
const AddToBundleSuiteModal: React.FC<AddToBundleSuiteModalProps> = ({
  open,
  selectedTestCases,
  onCancel,
  onAddedToExisting,
}) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [selectedSuiteId, setSelectedSuiteId] = useState<string | undefined>(
    undefined
  );
  const [options, setOptions] = useState<
    { label: string; value: string; suite: TestSuite }[]
  >([]);
  const [optionsLoading, setOptionsLoading] = useState(false);
  const [inputValue, setInputValue] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const latestSearch = useRef(0);

  const selectedIds = useMemo(
    () =>
      selectedTestCases
        .map((tc) => tc.id)
        .filter((id): id is string => Boolean(id)),
    [selectedTestCases]
  );

  const fetchLogicalSuites = useCallback(async (searchText: string) => {
    const request = ++latestSearch.current;
    setOptionsLoading(true);
    try {
      const result = await getListTestSuitesBySearch({
        q: searchText || undefined,
        limit: PAGE_SIZE_BASE,
        testSuiteType: TestSuiteType.logical,
        includeEmptyTestSuites: true,
      });
      if (request !== latestSearch.current) {
        return;
      }
      setOptions(
        result.data.map((ts: TestSuite) => ({
          label: getEntityName(ts),
          value: ts.id ?? '',
          suite: ts,
        }))
      );
    } catch (error) {
      if (request === latestSearch.current) {
        showErrorToast(error as AxiosError);
        setOptions([]);
      }
    } finally {
      if (request === latestSearch.current) {
        setOptionsLoading(false);
      }
    }
  }, []);

  const debouncedSearch = useMemo(
    () => debounce((value: string) => fetchLogicalSuites(value), 400),
    [fetchLogicalSuites]
  );

  useEffect(() => {
    return () => {
      debouncedSearch.cancel();
    };
  }, [debouncedSearch]);

  useEffect(() => {
    if (open) {
      setSelectedSuiteId(undefined);
      setInputValue('');
      fetchLogicalSuites('');
    }
  }, [open, fetchLogicalSuites]);

  const suiteItems = useMemo(
    () => options.map((option) => ({ id: option.value, label: option.label })),
    [options]
  );

  const handleInputChange = (value: string) => {
    setInputValue(value);
    setSelectedSuiteId(undefined);
    setOptionsLoading(true);
    debouncedSearch(value);
  };

  const handleSelectionChange = (key: Key | null) => {
    const suiteId = key === null ? undefined : String(key);
    setSelectedSuiteId(suiteId);
    if (suiteId) {
      debouncedSearch.cancel();
      latestSearch.current++;
      setOptionsLoading(false);
      setInputValue(
        options.find((option) => option.value === suiteId)?.label ?? ''
      );
    }
  };

  const handleOk = async () => {
    if (selectedIds.length === 0) {
      onCancel();

      return;
    }

    if (!selectedSuiteId) {
      return;
    }

    try {
      setSubmitting(true);
      await addTestCasesToLogicalTestSuiteBulk(selectedSuiteId, {
        selectAll: false,
        includeIds: selectedIds,
        excludeIds: [],
      });
      showSuccessToast(t('message.test-cases-added-to-bundle-suite'));

      const selectedSuite = options.find(
        (opt) => opt.value === selectedSuiteId
      );
      if (selectedSuite?.suite.fullyQualifiedName) {
        navigate(
          observabilityRouterClassBase.getTestSuitePath(
            selectedSuite.suite.fullyQualifiedName
          )
        );
      }

      onAddedToExisting();
      onCancel();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <ModalOverlay isDismissable isOpen={open} onOpenChange={onCancel}>
      <Modal>
        <Dialog
          showCloseButton
          title={t('label.add-test-cases-to-bundle-suite')}
          onClose={onCancel}>
          <Dialog.Content className="tw:min-h-45">
            <Select.ComboBox
              allowsEmptyCollection
              aria-label={t('label.bundle-suite')}
              data-testid="bundle-suite-select"
              entityLabel={t('label.bundle-suite-plural')}
              fontSize="sm"
              inputValue={inputValue}
              isDisabled={submitting}
              isLoading={optionsLoading}
              items={suiteItems}
              placeholder={t('label.select-field', {
                field: t('label.bundle-suite'),
              })}
              selectedKey={selectedSuiteId ?? null}
              shortcut={false}
              showSearchIcon={false}
              onInputChange={handleInputChange}
              onSelectionChange={handleSelectionChange}>
              {(item) => <Select.Item id={item.id}>{item.label}</Select.Item>}
            </Select.ComboBox>
          </Dialog.Content>
          <Dialog.Footer>
            <div className="tw:col-span-2 tw:flex tw:justify-end tw:gap-3">
              <Button
                color="secondary"
                data-testid="cancel-button"
                disabled={submitting}
                onPress={onCancel}>
                {t('label.cancel')}
              </Button>
              <Button
                color="primary"
                data-testid="add-button"
                isDisabled={
                  !selectedSuiteId || selectedIds.length === 0 || submitting
                }
                isLoading={submitting}
                onPress={handleOk}>
                {t('label.add')}
              </Button>
            </div>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default AddToBundleSuiteModal;
