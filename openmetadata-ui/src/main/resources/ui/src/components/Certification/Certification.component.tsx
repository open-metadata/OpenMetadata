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
import { FilterSelect } from '@openmetadata/ui-core-components';
import { Certification as CertificationIcon } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { isNil } from 'lodash';
import {
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  CERTIFICATION_CATEGORY,
  PAGE_SIZE_LARGE,
} from '../../constants/constants';
import { SearchIndex } from '../../enums/search.enum';
import { Tag } from '../../generated/entity/classification/tag';
import { useDebouncedValue } from '../../hooks/common/useDebouncedValue';
import { searchQuery } from '../../rest/searchAPI';
import { getEntityName } from '../../utils/EntityNameUtils';
import { getTermQuery } from '../../utils/SearchPureUtils';
import {
  escapeESReservedCharacters,
  getEncodedFqn,
} from '../../utils/StringUtils';
import { showErrorToast } from '../../utils/ToastUtils';
import { CertificationProps } from './Certification.interface';

// Lazy-loaded from the dedicated `@openmetadata/ui-core-components/icon`
// subpath (not the package root) so ICON_MAP's ~44 icon components — a plain
// object a bundler cannot tree-shake key-by-key — never enter this eagerly
// rendered component's chunk unless a certification actually has an iconURL.
const Icon = lazy(() =>
  import('@openmetadata/ui-core-components/icon').then((m) => ({
    default: m.Icon,
  }))
);

const renderCertificationIcon = (certification: Tag) => {
  const fallback = (
    <CertificationIcon className="tw:text-fg-secondary" size={18} />
  );
  const iconURL = certification.style?.iconURL;

  return iconURL ? (
    <Suspense fallback={fallback}>
      <Icon
        alt={getEntityName(certification)}
        fallback={fallback}
        iconValue={iconURL}
        size={18}
      />
    </Suspense>
  ) : (
    fallback
  );
};

const fetchCertificationPage = async (search: string, pageNumber: number) => {
  const res = await searchQuery({
    query: search
      ? `*${getEncodedFqn(escapeESReservedCharacters(search))}*`
      : '',
    pageNumber,
    pageSize: PAGE_SIZE_LARGE,
    queryFilter: getTermQuery({
      'classification.name.keyword': CERTIFICATION_CATEGORY,
      disabled: 'false',
    }),
    searchIndex: SearchIndex.TAG,
    sortField: 'name.keyword',
    sortOrder: 'asc',
  });

  return {
    tags: res.hits.hits.map(({ _source }) => _source as Tag),
    total: res.hits.total.value,
  };
};

const Certification = ({
  currentCertificate = '',
  children,
  onCertificationUpdate,
  popoverProps,
  onClose,
  isDisabled,
  'data-testid': testId,
  'aria-labelledby': ariaLabelledBy,
  className,
}: CertificationProps) => {
  const { t } = useTranslation();
  const [isPopupOpen, setIsPopupOpen] = useState(false);
  const [isLoading, setIsLoading] = useState(false);
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const [certifications, setCertifications] = useState<Tag[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [searchText, setSearchText] = useState('');
  const debouncedSearchText = useDebouncedValue(searchText, 300);
  // Clearing the search reloads the full list at once; only typing waits.
  const effectiveSearchText = searchText ? debouncedSearchText : '';
  // Keeps the selected certification's label once a later search no longer lists it.
  const [selectedCertification, setSelectedCertification] = useState<Tag>();
  const isOpen = popoverProps?.open ?? isPopupOpen;
  const isFormField = isNil(children);
  // A pick or clear closes the picker itself; only a dismissal calls onClose.
  const isCommitRef = useRef(false);
  // Drops responses for a search or page the user has already moved past.
  const searchGeneration = useRef(0);
  // Scroll fires several times before a re-render, so the guard can't wait for state.
  const isFetchingMore = useRef(false);
  const hasLoaded = useRef(false);

  const showFetchError = useCallback(
    (err: unknown) =>
      showErrorToast(
        err as AxiosError,
        t('server.entity-fetch-error', {
          entity: t('label.certification-plural-lowercase'),
        })
      ),
    [t]
  );

  // A form field also loads on mount, so its trigger can show the label.
  useEffect(() => {
    if (!isOpen && !(isFormField && !hasLoaded.current)) {
      return;
    }
    const generation = ++searchGeneration.current;
    setIsLoading(true);
    setIsLoadingMore(false);
    isFetchingMore.current = false;
    fetchCertificationPage(effectiveSearchText, 1)
      .then((res) => {
        if (generation === searchGeneration.current) {
          setCertifications(res.tags);
          setTotal(res.total);
          setPage(1);
          hasLoaded.current = true;
        }
      })
      .catch((err) => {
        if (generation === searchGeneration.current) {
          // Rows from the previous search must not read as this one's results.
          setCertifications([]);
          setTotal(0);
          showFetchError(err);
        }
      })
      .finally(() => {
        if (generation === searchGeneration.current) {
          setIsLoading(false);
        }
      });
  }, [isOpen, isFormField, effectiveSearchText, showFetchError]);

  useEffect(() => {
    const loaded = certifications.find(
      (certification) => certification.fullyQualifiedName === currentCertificate
    );
    if (loaded) {
      setSelectedCertification(loaded);
    }
  }, [certifications, currentCertificate]);

  const handleLoadMore = async () => {
    if (isLoading || isFetchingMore.current || certifications.length >= total) {
      return;
    }
    const generation = searchGeneration.current;
    isFetchingMore.current = true;
    setIsLoadingMore(true);
    try {
      const res = await fetchCertificationPage(effectiveSearchText, page + 1);
      if (generation !== searchGeneration.current) {
        return;
      }
      setCertifications((prev) => [...prev, ...res.tags]);
      setTotal(res.total);
      setPage((prev) => prev + 1);
    } catch (err) {
      if (generation === searchGeneration.current) {
        showFetchError(err);
      }
    } finally {
      if (generation === searchGeneration.current) {
        isFetchingMore.current = false;
        setIsLoadingMore(false);
      }
    }
  };

  const options = useMemo(() => {
    // Sort certifications with Gold, Silver, Bronze first
    const order: Record<string, number> = { Gold: 0, Silver: 1, Bronze: 2 };

    return [...certifications]
      .sort(
        (a, b) =>
          (order[getEntityName(a)] ?? 3) - (order[getEntityName(b)] ?? 3)
      )
      .map((certification) => ({
        value: certification.fullyQualifiedName ?? '',
        label: getEntityName(certification),
        icon: renderCertificationIcon(certification),
      }));
  }, [certifications]);

  const handleOpenChange = (open: boolean) => {
    setIsPopupOpen(open);
    setSearchText('');
    popoverProps?.onOpenChange?.(open);
    if (!open && !isCommitRef.current) {
      onClose?.();
    }
    isCommitRef.current = false;
  };

  const handleChange = async ([value]: string[]) => {
    isCommitRef.current = true;
    await onCertificationUpdate?.(
      certifications.find((cert) => cert.fullyQualifiedName === value)
    );
  };

  const resolveLabel = (fqn: string) =>
    selectedCertification?.fullyQualifiedName === fqn
      ? getEntityName(selectedCertification)
      : fqn;

  return (
    <FilterSelect
      hideCounts
      searchable
      showRadio
      aria-labelledby={ariaLabelledBy}
      className={className}
      data-testid={testId}
      emptyState={t('label.no-entity-available', {
        entity: t('label.certification-plural-lowercase'),
      })}
      isDisabled={isDisabled}
      // Covers the search debounce too, so the previous results are not offered meanwhile.
      isLoading={isLoading || searchText !== effectiveSearchText}
      isLoadingMore={isLoadingMore}
      isOpen={isOpen}
      label={t('label.certification')}
      options={options}
      placeholder={t('label.select-field', {
        field: t('label.certification'),
      })}
      resolveMissingLabel={resolveLabel}
      selectedValues={currentCertificate ? [currentCertificate] : []}
      selectionMode="single"
      trigger={children}
      triggerVariant="input"
      onChange={handleChange}
      onLoadMore={handleLoadMore}
      onOpenChange={handleOpenChange}
      onSearch={setSearchText}
    />
  );
};

export default Certification;
