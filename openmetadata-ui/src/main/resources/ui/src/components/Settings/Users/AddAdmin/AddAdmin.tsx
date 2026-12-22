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
  Alert,
  Button,
  Dialog,
  Input,
  Modal,
  ModalOverlay,
  PaginationCardWithControls,
  RadioButton,
  RadioGroup,
} from '@openmetadata/ui-core-components';
import { Search } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { WILD_CARD_CHAR } from '../../../../constants/char.constants';
import {
  INITIAL_PAGING_VALUE,
  PAGE_SIZE,
} from '../../../../constants/constants';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import LimitWrapper from '../../../../hoc/LimitWrapper';
import { useDebouncedValue } from '../../../../hooks/common/useDebouncedValue';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { searchQuery } from '../../../../rest/searchAPI';
import { getUserById, updateUserDetail } from '../../../../rest/userAPI';
import { getTermQuery } from '../../../../utils/SearchPureUtils';
import { getPermissionErrorText } from '../../../../utils/StringUtils';
import { showInfoToast, showSuccessToast } from '../../../../utils/ToastUtils';
import {
  getUserIdentifier,
  getVisibleEmail,
} from '../../../../utils/UsersPureUtils';
import { AddAdminProps } from './AddAdmin.types';

const AddAdmin = ({ onCreate, onPromoted, size }: AddAdminProps) => {
  const { t } = useTranslation();
  const currentUserId = useApplicationStore((state) => state.currentUser?.id);
  const [step, setStep] = useState<'closed' | 'choose' | 'existing'>('closed');
  const existing = step === 'existing';
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(INITIAL_PAGING_VALUE);
  const [selectedId, setSelectedId] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const query = useDebouncedValue(search, 300);
  const { data, isFetching, isError, refetch } = useQuery({
    queryKey: ['admin-candidates', currentUserId, query, page],
    enabled: existing && query === search,
    gcTime: 0,
    retry: false,
    refetchOnWindowFocus: false,
    queryFn: ({ signal }) =>
      searchQuery({
        query: `${WILD_CARD_CHAR}${encodeURIComponent(
          query.trim()
        )}${WILD_CARD_CHAR}`,
        pageNumber: page,
        pageSize: PAGE_SIZE,
        searchIndex: SearchIndex.USER,
        includeDeleted: false,
        queryFilter: getTermQuery(
          {
            isAdmin: true,
            isBot: true,
            'id.keyword': currentUserId ?? '',
          },
          'must_not'
        ),
        signal,
      }),
    select: ({ hits }) => ({
      users: hits.hits
        .map(({ _source }) => _source)
        .filter(
          (user) =>
            !user.isAdmin &&
            !user.isBot &&
            !user.deleted &&
            user.id !== currentUserId
        ),
      pages: Math.ceil(hits.total.value / PAGE_SIZE),
    }),
  });
  const loading = isFetching || query !== search;
  const { users = [], pages = 0 } = data ?? {};
  const selected = users.find((user) => user.id === selectedId);
  const title = t('label.add-entity', { entity: t('label.admin') });

  const select = (id: string) => {
    setSelectedId(id);
    setError('');
  };

  const onClose = () => {
    setStep('closed');
    setSearch('');
    setPage(INITIAL_PAGING_VALUE);
    select('');
  };

  const canPromote = selected !== undefined && !saving && !loading;
  const promote = async () => {
    if (!canPromote) {
      return;
    }
    setSaving(true);
    setError('');
    try {
      // The search index can lag an email change, deletion or grant by another admin.
      const user = await getUserById(selected.id);
      const sameAccount =
        user.id === selected.id &&
        getUserIdentifier(user) === getUserIdentifier(selected);
      if (
        !sameAccount ||
        user.deleted ||
        user.isBot ||
        user.id === currentUserId
      ) {
        setSelectedId('');
        setError(
          t('message.no-entity-found-for-name', {
            entity: t('label.user'),
            name: getUserIdentifier(selected),
          })
        );
        void refetch();

        return;
      }
      if (user.isAdmin) {
        showInfoToast(t('message.user-already-admin', { user: user.name }));
      } else {
        const current =
          user.isAdmin === undefined ? {} : { isAdmin: user.isAdmin };
        const patch = compare(current, { isAdmin: true });
        await updateUserDetail(user.id, patch);
        showSuccessToast(
          t('message.admin-access-granted', { user: user.name })
        );
      }
      onClose();
      onPromoted();
    } catch (err) {
      const failure = err as AxiosError;
      if (failure.response?.status === ClientErrors.NOT_FOUND) {
        setSelectedId('');
        void refetch();
      }
      setError(
        getPermissionErrorText(
          failure,
          t('server.entity-updating-error', { entity: t('label.user') })
        )
      );
    } finally {
      setSaving(false);
    }
  };

  const renderResults = () => {
    if (loading) {
      return <output>{t('label.loading')}</output>;
    }
    if (isError) {
      return (
        <>
          <Alert
            title={t('server.entity-fetch-error', {
              entity: t('label.user-plural'),
            })}
            variant="error"
          />
          <Button color="secondary" onPress={() => void refetch()}>
            {t('label.retry')}
          </Button>
        </>
      );
    }
    if (!users.length) {
      return <output>{t('label.no-results-found')}</output>;
    }

    return (
      <>
        <RadioGroup
          aria-label={t('label.user-plural')}
          className="tw:max-h-64 tw:overflow-y-auto"
          isDisabled={saving}
          value={selectedId}
          onChange={select}>
          {users.map((user) => (
            <RadioButton
              hint={getVisibleEmail(user.email)}
              key={user.id}
              label={
                user.displayName && user.displayName !== user.name
                  ? `${user.displayName} (${user.name})`
                  : user.name
              }
              value={user.id}
              variant="card"
            />
          ))}
        </RadioGroup>
        {pages > 1 && !saving && (
          <PaginationCardWithControls
            minimal
            page={page}
            pageSize={PAGE_SIZE}
            total={pages}
            onPageChange={(next) => {
              select('');
              setPage(next);
            }}
          />
        )}
      </>
    );
  };

  const renderContent = () =>
    existing ? (
      <>
        <Input
          autoComplete="off"
          icon={Search}
          isDisabled={saving}
          label={t('label.search-entity', {
            entity: t('label.user-plural'),
          })}
          value={search}
          onChange={(value) => {
            select('');
            setSearch(value);
            setPage(INITIAL_PAGING_VALUE);
          }}
        />
        {renderResults()}
        {selected && (
          <Alert
            title={t('message.grant-admin-access', {
              user: getUserIdentifier(selected),
            })}
            variant="warning"
          />
        )}
        {error && <Alert title={error} variant="error" />}
      </>
    ) : (
      <>
        <Button onPress={() => setStep('existing')}>
          {t('label.add-existing-user')}
        </Button>
        <LimitWrapper resource="user">
          <Button
            color="secondary"
            onPress={() => {
              onClose();
              onCreate();
            }}>
            {t('label.create-new-admin')}
          </Button>
        </LimitWrapper>
      </>
    );

  return (
    <>
      <Button
        color="primary"
        data-testid="add-user"
        size={size}
        onPress={() => setStep('choose')}>
        {title}
      </Button>
      <ModalOverlay
        isDismissable={!saving}
        isKeyboardDismissDisabled={saving}
        isOpen={step !== 'closed'}
        onOpenChange={(open) => !open && !saving && onClose()}>
        <Modal>
          <Dialog
            dividers="scroll"
            showCloseButton={!saving}
            width={480}
            onClose={onClose}>
            <Dialog.Header
              title={existing ? t('label.add-existing-user') : title}
            />
            <Dialog.Content>{renderContent()}</Dialog.Content>
            <Dialog.Footer>
              <Button color="secondary" isDisabled={saving} onPress={onClose}>
                {t('label.cancel')}
              </Button>
              {existing && (
                <Button
                  isDisabled={!canPromote}
                  isLoading={saving}
                  onPress={promote}>
                  {t('label.grant-admin-access')}
                </Button>
              )}
            </Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
    </>
  );
};

export default AddAdmin;
