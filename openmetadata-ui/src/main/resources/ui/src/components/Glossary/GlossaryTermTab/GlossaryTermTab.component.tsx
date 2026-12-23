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
  ButtonUtility,
  Checkbox,
  CheckboxBase,
  Dialog,
  FeaturedIcon,
  Input,
  Modal,
  ModalOverlay,
  Owner,
  Popover,
  PopoverTrigger,
  TableCard,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { Icon as EntityStyleIcon } from '@openmetadata/ui-core-components/icon';
import {
  Alert,
  ChevronCollapseVertical,
  ChevronDown,
  ChevronRight,
  ChevronSelectorVertical,
  Edit01,
  Plus,
  Reorder,
} from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { compare } from 'fast-json-patch';
import { TFunction } from 'i18next';
import { debounce, isEmpty, isUndefined, uniqBy } from 'lodash';
import {
  lazy,
  MouseEvent,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useHover, useInteractOutside } from 'react-aria';
import {
  Button as AriaButton,
  Checkbox as AriaCheckbox,
  DropOperation,
  Heading,
  useDragAndDrop,
} from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import StatusBadge from '../../../components/common/StatusBadge/StatusBadge.component';
import {
  NO_DATA_PLACEHOLDER,
  PAGE_SIZE_LARGE,
} from '../../../constants/constants';
import {
  DEFAULT_VISIBLE_COLUMNS,
  GLOSSARY_TERM_STATUS_OPTIONS,
  GLOSSARY_TERM_TABLE_COLUMNS_KEYS,
  STATIC_VISIBLE_COLUMNS,
} from '../../../constants/Glossary.contant';
import { useOnAsyncDeleteCompleted } from '../../../context/AsyncDeleteProvider/AsyncDeleteProvider';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { CursorType } from '../../../enums/pagination.enum';
import type { ResolveTask } from '../../../generated/api/tasks/resolveTask';
import {
  EntityReference,
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { User } from '../../../generated/entity/teams/user';
import {
  APPROVAL_TASKS_QUERY_KEY,
  GLOSSARY_PROPOSALS_QUERY_KEY,
  isApprovalTasksQuery,
  useTermApprovalTasks,
  useTermDerivations,
} from '../../../hooks/governance/glossary/useGlossaryProposals';
import {
  isGlossaryTermMoveBlocked,
  useGlossaryTermMoveCheck,
} from '../../../hooks/governance/useGlossaryTermMoveCheck';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  getFirstLevelGlossaryTermsPaginated,
  getGlossaryTermChildrenLazy,
  getGlossaryTerms,
  getGlossaryTermsByIds,
  patchGlossaryTerm,
  searchGlossaryTermsPaginated,
} from '../../../rest/glossaryAPI';
import {
  resolveTask as resolveTaskAPI,
  Task,
  TaskResolutionType,
} from '../../../rest/tasksAPI';
import { getBulkEditButton } from '../../../utils/EntityBulkEdit/EntityBulkEditUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityBulkEditPath } from '../../../utils/EntityPureUtils';
import { EntityStatusClass } from '../../../utils/EntityStatusUtils';
import Fqn from '../../../utils/Fqn';
import {
  buildTree,
  getGlossaryEntityLink,
  glossaryTermTableColumnsWidth,
  permissionForApproveOrReject,
} from '../../../utils/GlossaryPureUtils';
import {
  chunkPendingReviewIds,
  collectAiDraftIds,
  findTermsDecidedElsewhere,
  getProposalSource,
  getRequestAuthor,
  groupApprovalTasksByTerm,
  withTermStatuses,
} from '../../../utils/GlossaryReview/GlossaryReview.utils';
import { hasEffectiveProperties } from '../../../utils/governance/glossary/GlossaryTermProperties.utils';
import { Transi18next } from '../../../utils/i18next/LocalUtil';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { getGlossaryPath } from '../../../utils/RouterUtils';
import { ownerTableObject } from '../../../utils/TableColumn.util';
import { isTaskPendingFurtherApproval } from '../../../utils/TaskNavigationUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import NoFilteredResultsPlaceholder from '../../common/EmptyPlaceholder/NoFilteredResultsPlaceholder';
import NoSearchResultsPlaceholder from '../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import Loader from '../../common/Loader/Loader';
import NextPrevious from '../../common/NextPrevious/NextPrevious';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import RichTextEditorPreviewerNew from '../../common/RichTextEditor/RichTextEditorPreviewNew';
import StatusAction from '../../common/StatusAction/StatusAction';
import {
  ColumnsType,
  ExpandableConfig,
} from '../../common/Table/Table.interface';
import Table from '../../common/Table/TableV2';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import ProposalSourceMark from '../../governance/glossary/GlossaryReview/ProposalSourceMark';
import ProposalStatusBadge from '../../governance/glossary/GlossaryReview/ProposalStatusBadge';
import GlossaryTermMoveCheckAlert from '../../governance/glossary/GlossaryTermMoveCheck/GlossaryTermMoveCheckAlert';
import GlossaryTermPropertyCounts from '../../governance/glossary/GlossaryTermProperties/GlossaryTermPropertyCounts';
import { SynonymBadge } from '../GlossaryTermBadges/GlossaryTermBadges';
import { ModifiedGlossary, useGlossaryStore } from '../useGlossary.store';
import GlossaryTermEmptyPlaceholder from './GlossaryTermEmptyPlaceholder.component';
import {
  GlossaryTermMoveConfirmationModalProps,
  GlossaryTermTabProps,
  ModifiedGlossaryTerm,
  MoveGlossaryTermType,
} from './GlossaryTermTab.interface';
import {
  computeShowExpandTreeLoadMore,
  hasActiveSearchTerm,
  isStaleFetchResponse,
  mergeChildTermsIntoHierarchy,
  reconcileGlossaryTermHierarchy,
  resolveTotalTermsCount,
  shouldShowEmptyPlaceholder,
} from './GlossaryTermTab.utils';
const WorkflowHistory = withSuspenseFallback(
  lazy(
    () => import('../GlossaryTerms/tabs/WorkFlowTab/WorkflowHistory.component')
  )
);

const GLOSSARY_TERM_DRAG_TYPE = 'application/x-om-glossary-term';

const GLOSSARY_TABLE_SCROLL = { x: 'max-content', y: 'calc(100vh - 350px)' };

// Grace period that lets the pointer travel from the status badge into its
// workflow-history popover without the popover closing underneath it.
const STATUS_POPOVER_CLOSE_DELAY_MS = 120;

type GlossaryResolveTask = ResolveTask & { newValue: string };

interface PendingGlossaryTermRejection {
  glossaryTermFqn: string;
  taskId: string | number;
}

// A drop outside any row sends no parent, which places the term at the root of its own glossary,
// whatever glossary or term page the table is shown on.
const getMoveDestination = (
  movedGlossaryTerm: GlossaryTermMoveConfirmationModalProps['movedGlossaryTerm']
) => movedGlossaryTerm?.to ?? movedGlossaryTerm?.from.glossary;

const GlossaryTermMoveConfirmationModal = ({
  isModalOpen,
  isTableLoading,
  hasReviewers,
  confirmCheckboxChecked,
  onConfirmCheckboxChange,
  movedGlossaryTerm,
  onDragConfirmationModalClose,
  onChangeGlossaryTerm,
  t,
}: GlossaryTermMoveConfirmationModalProps) => {
  const destination = getMoveDestination(movedGlossaryTerm);
  const moveCheck = useGlossaryTermMoveCheck(
    isModalOpen ? movedGlossaryTerm?.from.id : undefined,
    destination && {
      id: destination.id,
      type: movedGlossaryTerm?.to ? 'glossaryTerm' : 'glossary',
    }
  );

  return (
    <ModalOverlay
      isDismissable={false}
      isOpen={isModalOpen}
      onOpenChange={(isOpen) => !isOpen && onDragConfirmationModalClose()}>
      <Modal>
        <Dialog
          data-testid="confirmation-modal"
          width={520}
          onClose={onDragConfirmationModalClose}>
          <Dialog.Header>
            <div className="tw:flex tw:items-center tw:gap-3">
              <FeaturedIcon
                color="warning"
                icon={Alert}
                size="md"
                theme="light"
              />
              <Heading
                className="tw:text-md tw:font-semibold tw:text-primary"
                slot="title">
                {t('label.move-the-entity', {
                  entity: t('label.glossary-term'),
                })}
              </Heading>
            </div>
          </Dialog.Header>
          <Dialog.Content>
            <Typography as="p" size="text-sm">
              <Transi18next
                i18nKey="message.entity-transfer-message"
                renderElement={<strong />}
                values={{
                  from: movedGlossaryTerm?.from.name,
                  to: movedGlossaryTerm?.to
                    ? movedGlossaryTerm.to.name
                    : destination && getEntityName(destination),
                  entity: isUndefined(movedGlossaryTerm?.to)
                    ? ''
                    : t('label.term-lowercase'),
                }}
              />
            </Typography>
            <GlossaryTermMoveCheckAlert state={moveCheck} />
            {hasReviewers && (
              // StatusBadge renders a <div>, which the core Checkbox label's <p> cannot
              // hold, so the row is composed from the aria Checkbox and CheckboxBase.
              <AriaCheckbox
                className="tw:flex tw:cursor-pointer tw:items-start tw:gap-2"
                data-testid="confirm-status-checkbox"
                isSelected={confirmCheckboxChecked}
                onChange={onConfirmCheckboxChange}>
                {({ isSelected, isFocusVisible }) => (
                  <>
                    <CheckboxBase
                      className="tw:mt-0.5"
                      isFocusVisible={isFocusVisible}
                      isSelected={isSelected}
                    />
                    <div className="tw:select-none tw:text-sm tw:text-secondary">
                      <Transi18next
                        i18nKey="message.entity-transfer-confirmation-message"
                        renderElement={<strong />}
                        values={{
                          from: movedGlossaryTerm?.from.name,
                        }}
                      />
                      <span className="tw:ml-1 tw:inline-block">
                        <StatusBadge
                          className="p-x-xs p-y-xss"
                          dataTestId=""
                          label={EntityStatus.InReview}
                          status={EntityStatusClass[EntityStatus.InReview]}
                        />
                      </span>
                    </div>
                  </>
                )}
              </AriaCheckbox>
            )}
          </Dialog.Content>
          <Dialog.Footer>
            <Button
              color="secondary"
              isDisabled={isTableLoading}
              onPress={onDragConfirmationModalClose}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              isDisabled={
                isGlossaryTermMoveBlocked(moveCheck) ||
                (hasReviewers && !confirmCheckboxChecked)
              }
              isLoading={isTableLoading}
              onPress={onChangeGlossaryTerm}>
              {t('label.move')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

const renderGlossaryExpandIcon = (
  {
    expanded,
    onExpand,
    record,
  }: Parameters<
    NonNullable<ExpandableConfig<ModifiedGlossaryTerm>['expandIcon']>
  >[0],
  loadingChildren: Record<string, boolean>,
  t: TFunction
) => {
  const isLoadMoreRow = record.isLoadMoreButton;

  if (isLoadMoreRow) {
    return (
      <>
        <AriaButton
          aria-label={t('label.move-the-entity', {
            entity: t('label.term-lowercase'),
          })}
          className="glossary-term-drag-handle-hidden tw:hidden"
          slot="drag">
          <span />
        </AriaButton>
        <span className="expand-cell-empty-icon-container" />
      </>
    );
  }

  const { children, childrenCount } = record;
  const isLoading = loadingChildren[record.fullyQualifiedName || ''];
  const dragHandle = (
    <AriaButton
      aria-label={t('label.move-the-entity', {
        entity: t('label.term-lowercase'),
      })}
      className="glossary-term-drag-handle m-r-xs tw:inline-flex tw:items-center tw:border-0 tw:bg-transparent tw:p-0 tw:align-baseline tw:leading-none tw:text-inherit"
      slot="drag">
      <Reorder className="drag-icon" size={16} />
    </AriaButton>
  );

  const totalChildrenCount = childrenCount ?? children?.length ?? 0;

  return totalChildrenCount > 0 ? (
    <>
      {dragHandle}
      {isLoading ? (
        <span className="m-r-xs expand-loader">
          <Loader size="x-small" />
        </span>
      ) : (
        <ButtonUtility
          aria-expanded={expanded}
          aria-label={t(expanded ? 'label.collapse' : 'label.expand')}
          className="tw:mr-1"
          data-testid="expand-icon"
          icon={expanded ? ChevronDown : ChevronRight}
          size="xs"
          onClick={(e: MouseEvent<HTMLButtonElement>) => onExpand(record, e)}
        />
      )}
    </>
  ) : (
    <>
      {dragHandle}
      <span className="expand-cell-empty-icon-container" />
    </>
  );
};

interface LoadMoreNameCellProps {
  record: ModifiedGlossaryTerm;
  loadingChildren: Record<string, boolean>;
  onLoadMore: (record: ModifiedGlossaryTerm) => void;
}

const LoadMoreNameCell = ({
  record,
  loadingChildren,
  onLoadMore,
}: LoadMoreNameCellProps) => {
  const { t } = useTranslation();
  const parentRecord = (
    record as ModifiedGlossaryTerm & {
      parentRecord?: ModifiedGlossaryTerm;
    }
  ).parentRecord;
  const isLoading = loadingChildren[parentRecord?.fullyQualifiedName || ''];
  const loadedCount = parentRecord?.children?.length ?? 0;
  const totalCount = parentRecord?.childrenCount ?? 0;
  const remainingCount = totalCount - loadedCount;

  return (
    <Button
      showTextWhileLoading
      color="link-color"
      data-testid="load-more-children-button"
      isLoading={isLoading}
      size="sm"
      onPress={() => parentRecord && onLoadMore(parentRecord)}>
      {t('label.view-more-count', {
        countValue: remainingCount,
      })}
    </Button>
  );
};

interface GlossaryTermNameCellProps {
  record: ModifiedGlossaryTerm;
  expandedRowKeys: string[];
  loadedNestedCountByFqn: Map<string, number>;
}

const GlossaryTermNameCell = ({
  record,
  expandedRowKeys,
  loadedNestedCountByFqn,
}: GlossaryTermNameCellProps) => {
  const { t } = useTranslation();
  const name = getEntityName(record);
  const totalNested = record.childrenCount ?? 0;
  const loadedNested =
    loadedNestedCountByFqn.get(record.fullyQualifiedName ?? '') ?? 0;
  // Collapsed shows the total ("N terms"); expanded shows load
  // progress ("x of y loaded", reaching "y of y loaded" once done).
  const isRowExpanded = expandedRowKeys.includes(
    record.fullyQualifiedName ?? ''
  );
  const termCountKey =
    totalNested === 1 ? 'label.count-term' : 'label.count-term-plural';
  const proposalSource = getProposalSource(record);

  return (
    <div className="tw:flex tw:min-w-0 tw:items-center">
      <EntityStyleIcon
        alt={record.name}
        className="m-r-xs tw:shrink-0"
        iconValue={record.style?.iconURL}
        imageClassName="tw:block"
        size={18}
      />
      {proposalSource && (
        <span className="tw:mr-1.5 tw:inline-flex">
          <ProposalSourceMark source={proposalSource} />
        </span>
      )}
      <Link
        className="cursor-pointer tw:inline-block tw:max-w-50 tw:truncate"
        data-testid={name}
        style={{ color: record.style?.color }}
        title={name}
        to={getGlossaryPath(record.fullyQualifiedName ?? record.name)}>
        {name}
      </Link>
      {totalNested > 0 && (
        <span
          className="tw:ml-2 tw:shrink-0 tw:whitespace-nowrap tw:text-xs tw:text-tertiary"
          data-testid="nested-term-count">
          {isRowExpanded
            ? t('label.count-of-total-loaded', {
                count: loadedNested,
                total: totalNested,
              })
            : t(termCountKey, { count: totalNested })}
        </span>
      )}
    </div>
  );
};

interface GlossaryTermStatusCellProps {
  record: ModifiedGlossaryTerm;
  status: EntityStatus;
  children?: ReactNode;
}

const GlossaryTermStatusCell = ({
  record,
  status,
  children,
}: GlossaryTermStatusCellProps) => {
  const [isOpen, setIsOpen] = useState(false);
  const closeTimeoutRef = useRef<ReturnType<typeof setTimeout>>();
  const triggerRef = useRef<HTMLButtonElement>(null);
  const popoverContentRef = useRef<HTMLDivElement>(null);

  const clearCloseTimeout = useCallback(() => {
    if (closeTimeoutRef.current) {
      clearTimeout(closeTimeoutRef.current);
      closeTimeoutRef.current = undefined;
    }
  }, []);

  const openPopover = useCallback(() => {
    clearCloseTimeout();
    setIsOpen(true);
  }, [clearCloseTimeout]);

  const closePopover = useCallback(() => {
    clearCloseTimeout();
    closeTimeoutRef.current = setTimeout(
      () => setIsOpen(false),
      STATUS_POPOVER_CLOSE_DELAY_MS
    );
  }, [clearCloseTimeout]);

  useEffect(() => clearCloseTimeout, [clearCloseTimeout]);

  // Hovering the popover itself keeps it open, as antd's hover Popover did.
  const { hoverProps: popoverHoverProps } = useHover({
    onHoverStart: openPopover,
    onHoverEnd: closePopover,
  });

  // `isNonModal` turns off react-aria's own outside-press and Escape dismissal,
  // so a popover opened by tap or keyboard needs them wired here. The trigger is
  // excluded because its own press already toggles the popover.
  useInteractOutside({
    ref: popoverContentRef,
    isDisabled: !isOpen,
    onInteractOutside: (event) => {
      if (!triggerRef.current?.contains(event.target as Node)) {
        setIsOpen(false);
      }
    },
  });

  return (
    <PopoverTrigger isOpen={isOpen} onOpenChange={setIsOpen}>
      <AriaButton
        className="tw:cursor-default tw:rounded-md tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2"
        data-testid={`${record.fullyQualifiedName ?? ''}-status`}
        ref={triggerRef}
        onHoverEnd={closePopover}
        onHoverStart={openPopover}
        onKeyDown={(event) => event.key === 'Escape' && setIsOpen(false)}>
        {children ?? (
          <StatusBadge label={status} status={EntityStatusClass[status]} />
        )}
      </AriaButton>
      {/* The flex chain hands react-aria's max-height down to the timeline, so
          only the steps scroll and the header stays in view. */}
      <Popover
        isNonModal
        className="tw:flex tw:flex-col"
        containerClassName="tw:flex tw:min-h-0 tw:flex-col"
        placement="top start">
        <div
          className="tw:flex tw:min-h-0 tw:min-w-65 tw:flex-col tw:p-3"
          data-testid="workflow-history-popover"
          ref={popoverContentRef}
          {...popoverHoverProps}>
          <WorkflowHistory glossaryTerm={record as GlossaryTerm} />
        </div>
      </Popover>
    </PopoverTrigger>
  );
};

const GlossaryTermTab = ({ isGlossary, className }: GlossaryTermTabProps) => {
  const navigate = useNavigate();
  const { currentUser } = useApplicationStore();
  const tableContainerRef = useRef<HTMLDivElement>(null);
  const scrollContainerRef = useRef<HTMLDivElement>(null);
  const draggedGlossaryTermRef = useRef<GlossaryTerm>();
  const fetchRequestSeqRef = useRef(0);
  const childFetchSeqRef = useRef<Record<string, number>>({});
  const {
    activeGlossary,
    glossaryChildTerms,
    setGlossaryChildTerms,
    onAddGlossaryTerm,
    onEditGlossaryTerm,
    refreshGlossaryTerms,
  } = useGlossaryStore();
  const { permissions } = useGenericContext<GlossaryTerm>();
  const { t } = useTranslation();
  const selectedProposalId = useGlossaryStore(
    (state) => state.selectedProposalId
  );
  const queryClient = useQueryClient();
  // Consumer via useGenericContext(). No `deleted` argument: the old expression here
  // (bare permissions.EditAll, bulk-edit button gate) never referenced a deleted
  // concept, so getDerivedPermissionFlags defaults to its `deleted = false` — nothing
  // to gate. permissions.Create sites left untouched — Create isn't a flagged
  // operation for the no-raw-permission-access lint rule.
  const { canEditAll } = useMemo(
    () => getDerivedPermissionFlags(permissions),
    [permissions]
  );
  const [pendingRejection, setPendingRejection] =
    useState<PendingGlossaryTermRejection>();
  const [rejectionComment, setRejectionComment] = useState('');
  const [isRejecting, setIsRejecting] = useState(false);
  const [expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);

  const glossaryTerms = useMemo(
    () =>
      reconcileGlossaryTermHierarchy(
        Array.isArray(glossaryChildTerms)
          ? (glossaryChildTerms as ModifiedGlossaryTerm[])
          : [],
        expandedRowKeys
      ),
    [glossaryChildTerms, expandedRowKeys]
  );

  // The column stays out of glossaries that do not use properties.
  const termsUseProperties = useMemo(
    () => hasEffectiveProperties(glossaryTerms),
    [glossaryTerms]
  );

  // The evidence behind the AI drafts among the loaded rows, for their status badges.
  const aiDraftIds = useMemo(
    () => Array.from(new Set(collectAiDraftIds(glossaryTerms))),
    [glossaryTerms]
  );
  const derivations = useTermDerivations(aiDraftIds);
  const derivationByTermId = useMemo(
    () =>
      new Map(
        derivations.map((derivation) => [derivation.entity.id, derivation])
      ),
    [derivations]
  );

  // The approval requests of the loaded rows awaiting review, behind their approve and reject actions.
  const pendingReviewIdPages = useMemo(
    () => chunkPendingReviewIds(glossaryTerms),
    [glossaryTerms]
  );
  const {
    tasks: approvalTasks,
    error: approvalTasksError,
    isPlaceholderData: isApprovalTasksPlaceholder,
    isFetching: isFetchingApprovalTasks,
  } = useTermApprovalTasks(pendingReviewIdPages);
  const termTaskThreads = useMemo(
    () => groupApprovalTasksByTerm(approvalTasks),
    [approvalTasks]
  );
  const updateApprovalTasks = (update: (tasks: Task[]) => Task[]) =>
    queryClient.setQueriesData<Task[]>(
      { queryKey: APPROVAL_TASKS_QUERY_KEY },
      (tasks) => tasks && update(tasks)
    );

  // Once per glossary until a read succeeds. A refetch of a query that never had data clears its
  // error while it runs, so only a settled read without an error counts as recovered.
  const approvalErrorToastedForRef = useRef<string>();
  useEffect(() => {
    const glossaryFqn = activeGlossary?.fullyQualifiedName ?? '';
    if (approvalTasksError) {
      if (approvalErrorToastedForRef.current !== glossaryFqn) {
        approvalErrorToastedForRef.current = glossaryFqn;
        showErrorToast(approvalTasksError as AxiosError);
      }
    } else if (!isFetchingApprovalTasks) {
      approvalErrorToastedForRef.current = undefined;
    }
  }, [
    approvalTasksError,
    isFetchingApprovalTasks,
    activeGlossary?.fullyQualifiedName,
  ]);

  // Precompute each term's loaded-descendant count once per data change (the
  // API's childrenCount is the whole subtree size, so this must be recursive).
  // The name column looks it up in O(1) rather than re-walking every subtree
  // on each render.
  const loadedNestedCountByFqn = useMemo(() => {
    const counts = new Map<string, number>();
    const walk = (term: ModifiedGlossaryTerm): number => {
      const children = (term.children ?? []) as ModifiedGlossaryTerm[];
      const count = children.reduce((sum, child) => sum + 1 + walk(child), 0);
      if (term.fullyQualifiedName) {
        counts.set(term.fullyQualifiedName, count);
      }

      return count;
    };
    glossaryTerms.forEach(walk);

    return counts;
  }, [glossaryTerms]);

  const [movedGlossaryTerm, setMovedGlossaryTerm] =
    useState<MoveGlossaryTermType>();
  const [isModalOpen, setIsModalOpen] = useState<boolean>(false);
  const [isTableLoading, setIsTableLoading] = useState(true);
  const [isStatusDropdownVisible, setIsStatusDropdownVisible] =
    useState<boolean>(false);
  const [statusDropdownSelection, setStatusDropdownSelection] = useState<
    string[]
  >([EntityStatus.Approved, EntityStatus.Draft, EntityStatus.InReview]);
  const [selectedStatus, setSelectedStatus] = useState<string[]>([
    ...statusDropdownSelection,
  ]);
  const selectedStatusRef = useRef(selectedStatus);
  selectedStatusRef.current = selectedStatus;

  // A request that drops out of a refetch was decided elsewhere; re-read those rows' status so they
  // do not stay "in review" with no actions until a reload.
  const previousTaskLinksRef = useRef<ReadonlySet<string>>(new Set());
  useEffect(() => {
    if (isApprovalTasksPlaceholder) {
      return;
    }
    const decidedIds = findTermsDecidedElsewhere(
      previousTaskLinksRef.current,
      termTaskThreads,
      glossaryTerms
    );
    previousTaskLinksRef.current = new Set(Object.keys(termTaskThreads));
    if (decidedIds.length > 0) {
      getGlossaryTermsByIds(decidedIds)
        .then((terms) => {
          const statuses = terms.flatMap(
            (term): Array<[string, EntityStatus]> =>
              term.entityStatus && term.entityStatus !== EntityStatus.InReview
                ? [[term.fullyQualifiedName ?? '', term.entityStatus]]
                : []
          );
          if (statuses.length > 0) {
            setGlossaryChildTerms(
              withTermStatuses(
                useGlossaryStore.getState().glossaryChildTerms,
                statuses,
                selectedStatusRef.current
              )
            );
          }
        })
        .catch((error: AxiosError) => showErrorToast(error));
    }
  }, [termTaskThreads, isApprovalTasksPlaceholder]);
  const [confirmCheckboxChecked, setConfirmCheckboxChecked] = useState(false);
  const [totalTermsCount, setTotalTermsCount] = useState<number>(0);

  const { paging, handlePagingChange, pageSize, handlePageSizeChange } =
    usePaging();
  const [currentPage, setCurrentPage] = useState(1);
  const [loadingChildren, setLoadingChildren] = useState<
    Record<string, boolean>
  >({});

  const [previousGlossaryFQN, setPreviousGlossaryFQN] = useState<
    string | undefined
  >(undefined);
  const [searchTerm, setSearchTerm] = useState('');
  const searchTermRef = useRef(searchTerm);
  searchTermRef.current = searchTerm;
  const [searchInput, setSearchInput] = useState('');
  const [isExpandingAll, setIsExpandingAll] = useState(false);
  const [isLoadingMoreTree, setIsLoadingMoreTree] = useState(false);
  const [expandTree, setExpandTree] = useState<{
    after?: string;
    loaded: number;
    total: number;
  }>({ loaded: 0, total: 0 });
  const expandedTreeFlatRef = useRef<GlossaryTerm[]>([]);
  const [isDraggingTerm, setIsDraggingTerm] = useState(false);
  const [isTopLevelDropActive, setIsTopLevelDropActive] = useState(false);
  const [toggleExpandBtn, setToggleExpandBtn] = useState(false);

  // handle search
  const handleSearch = useCallback(async (value: string) => {
    setSearchTerm(value);
  }, []);

  const debouncedSetSearchTerm = useCallback(debounce(handleSearch, 500), [
    handleSearch,
  ]);

  const fetchChildTerms = useCallback(
    async (parentFQN: string, after?: string) => {
      const childReqSeq = (childFetchSeqRef.current[parentFQN] ?? 0) + 1;
      childFetchSeqRef.current[parentFQN] = childReqSeq;
      const fetchGlossaryFqn = activeGlossary?.fullyQualifiedName;
      const fetchSearch = searchTermRef.current;
      const fetchPageSeq = fetchRequestSeqRef.current;

      // Read the store live: the render closure is stale once the request
      // resolves, and a concurrent expand of another parent may have written.
      const isStaleChildContext = () =>
        childFetchSeqRef.current[parentFQN] !== childReqSeq ||
        fetchPageSeq !== fetchRequestSeqRef.current ||
        fetchGlossaryFqn !==
          useGlossaryStore.getState().activeGlossary?.fullyQualifiedName ||
        fetchSearch !== searchTermRef.current;

      setLoadingChildren((prev) => ({ ...prev, [parentFQN]: true }));
      try {
        const response = await getGlossaryTermChildrenLazy(
          parentFQN,
          50,
          after
        );
        const currentTerms = useGlossaryStore.getState().glossaryChildTerms;

        if (isStaleChildContext() || !Array.isArray(currentTerms)) {
          return;
        }

        setGlossaryChildTerms(
          mergeChildTermsIntoHierarchy(
            currentTerms,
            parentFQN,
            response.data,
            response.paging?.after,
            Boolean(after)
          )
        );
      } catch (error) {
        if (!isStaleChildContext()) {
          showErrorToast(error as AxiosError);
        }
      } finally {
        if (childFetchSeqRef.current[parentFQN] === childReqSeq) {
          setLoadingChildren((prev) => ({ ...prev, [parentFQN]: false }));
        }
      }
    },
    [activeGlossary?.fullyQualifiedName, setGlossaryChildTerms]
  );

  // Search uses offset-based paging; the first-level listing uses cursor
  // (before/after) paging. Either way the response replaces the current
  // page of rows — navigation is now explicit Previous/Next, not appending.
  const fetchGlossaryTermsPage = async (options?: {
    after?: string;
    before?: string;
    offset?: number;
  }) => {
    const isStatusFilterActive = !selectedStatus.includes('all');
    const entityStatusParam = isStatusFilterActive
      ? selectedStatus.filter((s) => s !== 'all').join(',')
      : undefined;

    if (searchTerm) {
      const response = await searchGlossaryTermsPaginated({
        q: searchTerm,
        glossaryFqn: activeGlossary?.fullyQualifiedName,
        // limit must match the pageSize used to compute the offset, else
        // Previous/Next would skip or repeat results if pageSize changes.
        limit: pageSize,
        offset: options?.offset ?? 0,
        fields:
          'relatedTerms,reviewers,owners,tags,usageCount,domains,extension,childrenCount,effectiveProperties',
        entityStatus: entityStatusParam,
      });

      return {
        data: response.data,
        pagingResponse: response.paging,
        isStatusFilterActive,
      };
    }

    const response = await getFirstLevelGlossaryTermsPaginated(
      activeGlossary?.fullyQualifiedName || '',
      pageSize,
      options?.after,
      entityStatusParam,
      options?.before
    );

    return {
      data: response.data,
      pagingResponse: response.paging,
      isStatusFilterActive,
    };
  };

  const fetchAllTerms = async (options?: {
    after?: string;
    before?: string;
    offset?: number;
  }) => {
    // `fetchSearchTerm` / `fetchStatusKey` record the search and status filter
    // this request was issued for so its response can be discarded if either has
    // since changed. `requestSeq` tracks the most recent fetch so only the
    // latest one clears the loading indicator, avoiding flicker when requests
    // overlap.
    const requestSeq = ++fetchRequestSeqRef.current;
    const fetchSearchTerm = searchTerm;
    const fetchStatusKey = selectedStatus.join(',');
    setIsTableLoading(true);

    try {
      const { data, pagingResponse, isStatusFilterActive } =
        await fetchGlossaryTermsPage(options);

      // Apply the response only when it still matches the active search context.
      // A response computed for a different (now-outdated) search term or status
      // filter — e.g. a listing request in flight when the user typed a query —
      // is discarded so it cannot repopulate or clear the table against the
      // user's current intent.
      // Only the latest request may write; a stale page re-collapses rows.
      if (requestSeq !== fetchRequestSeqRef.current) {
        return;
      }

      if (
        isStaleFetchResponse(
          data,
          fetchSearchTerm,
          searchTermRef.current,
          fetchStatusKey,
          selectedStatusRef.current.join(',')
        )
      ) {
        return;
      }

      setTotalTermsCount(
        await resolveTotalTermsCount(
          data,
          isStatusFilterActive,
          pagingResponse?.total,
          activeGlossary?.fullyQualifiedName
        )
      );

      // Search mode has no cursor; clear before/after so the footer falls back
      // to number-based (offset) paging driven by currentPage + total.
      handlePagingChange((prev) => ({
        ...prev,
        after: searchTerm ? undefined : pagingResponse?.after,
        before: searchTerm ? undefined : pagingResponse?.before,
        total: pagingResponse?.total ?? prev.total,
      }));

      setGlossaryChildTerms(data as ModifiedGlossary[]);
      // A freshly loaded page starts with every row collapsed.
      setExpandedRowKeys([]);
    } catch (error) {
      if (requestSeq === fetchRequestSeqRef.current) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (requestSeq === fetchRequestSeqRef.current) {
        setIsTableLoading(false);
      }
    }
  };

  const fetchExpadedTree = async (loadMore = false) => {
    // Shares fetchAllTerms' sequence so a first-level page still in flight
    // (e.g. the tab's mount fetch) cannot land after this and re-collapse
    // the tree while the button already reads "Collapse All".
    const requestSeq = ++fetchRequestSeqRef.current;
    if (loadMore) {
      setIsLoadingMoreTree(true);
    } else {
      setIsTableLoading(true);
      setIsExpandingAll(true);
      expandedTreeFlatRef.current = [];
    }

    try {
      const key = isGlossary ? 'glossary' : 'parent';
      const { data, paging } = await getGlossaryTerms({
        [key]: activeGlossary?.id || '',
        limit: PAGE_SIZE_LARGE,
        after: loadMore ? expandTree.after : undefined,
        fields: [
          TabSpecificField.OWNERS,
          TabSpecificField.PARENT,
          TabSpecificField.CHILDREN,
          TabSpecificField.CHILDREN_COUNT,
          TabSpecificField.EFFECTIVE_PROPERTIES,
        ],
      });

      if (requestSeq !== fetchRequestSeqRef.current) {
        return;
      }

      // Accumulate the flat term list across pages and rebuild the tree from
      // it; nesting fills in progressively as parents/children load.
      const mergedFlat = uniqBy(
        [...expandedTreeFlatRef.current, ...data],
        'fullyQualifiedName'
      );
      expandedTreeFlatRef.current = mergedFlat;

      setGlossaryChildTerms(
        buildTree(
          mergedFlat,
          activeGlossary?.fullyQualifiedName
        ) as ModifiedGlossary[]
      );

      const keys = mergedFlat.reduce((prev, curr) => {
        if (curr.children?.length) {
          prev.push(curr.fullyQualifiedName ?? '');
        }

        return prev;
      }, [] as string[]);
      setExpandedRowKeys(keys);

      setExpandTree({
        after: paging?.after,
        loaded: mergedFlat.length,
        total: paging?.total ?? mergedFlat.length,
      });
      // Keep the pager showing a single, non-navigable page while expanded.
      setCurrentPage(1);
      handlePagingChange((prev) => ({
        ...prev,
        after: undefined,
        before: undefined,
        total: 0,
      }));
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      if (requestSeq === fetchRequestSeqRef.current) {
        setIsTableLoading(false);
      }
      setIsExpandingAll(false);
      setIsLoadingMoreTree(false);
    }
  };
  useEffect(() => {
    const currentFQN = activeGlossary?.fullyQualifiedName;

    if (
      currentFQN &&
      currentFQN !== previousGlossaryFQN &&
      !toggleExpandBtn &&
      !searchTerm // Don't fetch if there's an active search
    ) {
      // Clear existing terms when switching glossaries
      setGlossaryChildTerms([]);
      handlePagingChange((prev) => ({
        ...prev,
        after: undefined,
        before: undefined,
      }));
      setCurrentPage(1);
      setPreviousGlossaryFQN(currentFQN);
      fetchAllTerms();
    }
  }, [
    activeGlossary?.fullyQualifiedName,
    previousGlossaryFQN,
    toggleExpandBtn,
    searchTerm,
  ]);

  // Clear terms and invalidate in-flight page/child requests when component unmounts
  useEffect(() => {
    return () => {
      fetchRequestSeqRef.current += 1;
      setGlossaryChildTerms([]);
    };
  }, []);

  const glossaryTermStatus: EntityStatus | null = useMemo(() => {
    if (!isGlossary) {
      return (
        (activeGlossary as GlossaryTerm).entityStatus ?? EntityStatus.Approved
      );
    }

    return null;
  }, [isGlossary, activeGlossary]);

  const tableColumnsWidth = useMemo(() => glossaryTermTableColumnsWidth(), []);

  // `resolveTaskAPI` accepts a resolutionType that mirrors the vote value;
  // extracted so the ternary lives in its own (already-low) complexity unit.
  const getTaskResolutionType = (newValue: string) =>
    newValue === 'approved'
      ? TaskResolutionType.Approved
      : TaskResolutionType.Rejected;

  const getTaskResolutionStatus = (newValue: string) =>
    newValue === 'approved' ? EntityStatus.Approved : EntityStatus.Rejected;

  const notifyPendingApprovalTasks = (updatedTask: Task) => {
    updateApprovalTasks((tasks) =>
      tasks.map((task) => (task.id === updatedTask.id ? updatedTask : task))
    );
  };

  const applyGlossaryTermApprovalOutcome = (
    glossaryTermFqn: string,
    newStatus: EntityStatus,
    taskId: string | number
  ) => {
    setGlossaryChildTerms(
      withTermStatuses(
        glossaryChildTerms,
        [[glossaryTermFqn, newStatus]],
        selectedStatus
      )
    );

    updateApprovalTasks((tasks) =>
      tasks.filter((task) => String(task.id) !== String(taskId))
    );
  };

  const updateTaskData = useCallback(
    async (
      data: GlossaryResolveTask,
      taskId: string | number,
      glossaryTermFqn: string
    ) => {
      try {
        if (!taskId) {
          return false;
        }

        const updatedTask = await resolveTaskAPI(taskId + '', {
          comment: data.comment,
          resolutionType: getTaskResolutionType(data.newValue),
          newValue: data.newValue,
        });
        const isPendingFurtherApproval =
          isTaskPendingFurtherApproval(updatedTask);
        // The table's own task pages are left out: the decided row leaves its page, which re-reads
        // that page (and, when the row leaves the table, the later pages of its sibling list, which
        // show their cached requests meanwhile); a vote that keeps the request open was applied to
        // the cache above.
        void queryClient.invalidateQueries({
          queryKey: GLOSSARY_PROPOSALS_QUERY_KEY,
          predicate: (query) => !isApprovalTasksQuery(query.queryKey),
        });

        showSuccessToast(
          isPendingFurtherApproval
            ? t('message.vote-recorded')
            : t('server.task-resolved-successfully')
        );

        const currentExpandedKeys = [...expandedRowKeys];
        setExpandedRowKeys(currentExpandedKeys);

        if (!glossaryChildTerms || !glossaryTermFqn) {
          return true;
        }

        if (isPendingFurtherApproval) {
          notifyPendingApprovalTasks(updatedTask);

          return true;
        }

        applyGlossaryTermApprovalOutcome(
          glossaryTermFqn,
          getTaskResolutionStatus(data.newValue),
          taskId
        );

        return true;
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
      }
    },
    [expandedRowKeys, glossaryChildTerms, selectedStatus]
  );

  const handleApproveGlossaryTerm = useCallback(
    (taskId: string | number, glossaryTermFqn: string) => {
      const data: GlossaryResolveTask = { newValue: 'approved' };
      updateTaskData(data, taskId, glossaryTermFqn);
    },
    [updateTaskData]
  );

  const handleRejectGlossaryTerm = useCallback(
    (taskId: string | number, glossaryTermFqn: string) => {
      setPendingRejection({ glossaryTermFqn, taskId });
      setRejectionComment('');
    },
    []
  );

  const handleRejectDialogClose = useCallback(() => {
    if (!isRejecting) {
      setPendingRejection(undefined);
      setRejectionComment('');
    }
  }, [isRejecting]);

  const handleRejectConfirm = useCallback(async () => {
    const comment = rejectionComment.trim();
    if (!pendingRejection || !comment) {
      return;
    }

    setIsRejecting(true);
    const didReject = await updateTaskData(
      { comment, newValue: 'rejected' },
      pendingRejection.taskId,
      pendingRejection.glossaryTermFqn
    );
    setIsRejecting(false);
    if (didReject) {
      setPendingRejection(undefined);
      setRejectionComment('');
    }
  }, [pendingRejection, rejectionComment, updateTaskData]);

  const handleLoadMoreChildren = useCallback(
    (record: ModifiedGlossaryTerm) => {
      if (record.childrenPagingAfter) {
        fetchChildTerms(
          record.fullyQualifiedName || '',
          record.childrenPagingAfter
        );
      }
    },
    [fetchChildTerms]
  );

  const columns = useMemo(() => {
    const data: ColumnsType<ModifiedGlossaryTerm> = [
      {
        title: t('label.term-plural'),
        dataIndex: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.NAME,
        key: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.NAME,
        className: 'glossary-name-column tw:min-w-75 tw:whitespace-nowrap',
        ellipsis: true,
        width: tableColumnsWidth.name,
        render: (_, record) =>
          record.isLoadMoreButton ? (
            <LoadMoreNameCell
              loadingChildren={loadingChildren}
              record={record}
              onLoadMore={handleLoadMoreChildren}
            />
          ) : (
            <GlossaryTermNameCell
              expandedRowKeys={expandedRowKeys}
              loadedNestedCountByFqn={loadedNestedCountByFqn}
              record={record}
            />
          ),
      },
      {
        title: t('label.description'),
        dataIndex: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.DESCRIPTION,
        render: (description: string, record) => {
          const isLoadMoreRow = record.isLoadMoreButton;

          if (isLoadMoreRow) {
            return null;
          }

          return (
            <div
              style={{
                maxWidth: tableColumnsWidth.descriptionMax,
                minWidth: tableColumnsWidth.descriptionMin,
              }}>
              {description?.trim() ? (
                <RichTextEditorPreviewerNew
                  clampByLines
                  enableSeeMoreVariant
                  markdown={description}
                />
              ) : (
                <Typography color="secondary">
                  {t('label.no-description')}
                </Typography>
              )}
            </div>
          );
        },
      },
      {
        title: t('label.status'),
        dataIndex: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.STATUS,
        key: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.STATUS,
        // this check is added to the width, since the last column is optional and to maintain
        // the re-sizing of the column should not be affected the others columns width sizes.
        ...(permissions.Create && {
          width: tableColumnsWidth.status,
        }),
        render: (_, record) => {
          const isLoadMoreRow = record.isLoadMoreButton;

          if (isLoadMoreRow) {
            return null;
          }

          const status = record.entityStatus ?? EntityStatus.Approved;
          const termFQN = record.fullyQualifiedName ?? '';
          const { permission, taskId } = permissionForApproveOrReject(
            record,
            currentUser as User,
            termTaskThreads
          );

          if (status === EntityStatus.InReview && permission) {
            return (
              <StatusAction
                dataTestId={record.name}
                onApprove={() => handleApproveGlossaryTerm(taskId, termFQN)}
                onReject={() => handleRejectGlossaryTerm(taskId, termFQN)}
              />
            );
          }
          const proposalSource = getProposalSource(record);
          if (!proposalSource) {
            return <GlossaryTermStatusCell record={record} status={status} />;
          }
          const approvalTask =
            termTaskThreads[
              getGlossaryEntityLink(record.fullyQualifiedName ?? '')
            ]?.[0];

          const proposalBadge = (
            <ProposalStatusBadge
              author={getRequestAuthor(approvalTask, record.updatedBy)}
              derivation={derivationByTermId.get(record.id)}
              source={proposalSource}
              updatedAt={record.updatedAt}
            />
          );

          return proposalSource === 'person' ? (
            <GlossaryTermStatusCell record={record} status={status}>
              {proposalBadge}
            </GlossaryTermStatusCell>
          ) : (
            proposalBadge
          );
        },
        onFilter: (value, record) => record.entityStatus === value,
      },
      {
        title: t('label.reviewer'),
        dataIndex: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.REVIEWERS,
        key: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.REVIEWERS,
        width: tableColumnsWidth.reviewers,
        render: (reviewers: EntityReference[], record) => {
          const isLoadMoreRow = record.isLoadMoreButton;

          if (isLoadMoreRow) {
            return null;
          }

          return (
            <Owner
              isCompactView={false}
              labelVariant="cell"
              owners={reviewers ?? []}
              placeHolder={t('label.no-entity', {
                entity: t('label.reviewer-plural'),
              })}
              showLabel={false}
            />
          );
        },
      },
      {
        title: t('label.synonym-plural'),
        dataIndex: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.SYNONYMS,
        key: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.SYNONYMS,
        width: tableColumnsWidth.synonyms,
        render: (synonyms: string[], record) => {
          const isLoadMoreRow = record.isLoadMoreButton;

          if (isLoadMoreRow) {
            return null;
          }

          return isEmpty(synonyms) ? (
            <div>{NO_DATA_PLACEHOLDER}</div>
          ) : (
            <div className="tw:flex tw:flex-wrap tw:gap-1">
              {synonyms.map((synonym: string) => (
                <SynonymBadge key={synonym} synonym={synonym} />
              ))}
            </div>
          );
        },
      },
      ...(termsUseProperties
        ? [
            {
              title: t('label.property-plural'),
              dataIndex: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.PROPERTIES,
              key: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.PROPERTIES,
              width: tableColumnsWidth.properties,
              render: (_: unknown, record: ModifiedGlossaryTerm) =>
                record.isLoadMoreButton ? null : (
                  <GlossaryTermPropertyCounts
                    effectiveProperties={record.effectiveProperties}
                  />
                ),
            },
          ]
        : []),
      ...ownerTableObject<ModifiedGlossaryTerm>().map((col) => ({
        ...col,
        render: (owners: EntityReference[], record: ModifiedGlossaryTerm) => {
          const isLoadMoreRow = record.isLoadMoreButton;

          if (isLoadMoreRow) {
            return null;
          }

          return col.render ? col.render(owners, record, 0) : null;
        },
      })),
    ];
    if (permissions.Create) {
      data.push({
        title: t('label.action-plural'),
        dataIndex: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.ACTIONS,
        key: GLOSSARY_TERM_TABLE_COLUMNS_KEYS.ACTIONS,
        width: 120,
        render: (_, record) => {
          const isLoadMoreRow = record.isLoadMoreButton;

          if (isLoadMoreRow) {
            return null;
          }

          const status = record.entityStatus ?? EntityStatus.Approved;
          const allowAddTerm = status === EntityStatus.Approved;

          return (
            <div className="tw:flex tw:items-center tw:gap-1">
              {allowAddTerm && (
                <ButtonUtility
                  data-testid="add-classification"
                  icon={Plus}
                  size="lg"
                  tooltip={t('label.add-entity', {
                    entity: t('label.glossary-term'),
                  })}
                  onClick={() => onAddGlossaryTerm(record as GlossaryTerm)}
                />
              )}

              <ButtonUtility
                data-testid="edit-button"
                icon={Edit01}
                size="lg"
                tooltip={t('label.edit-entity', {
                  entity: t('label.glossary-term'),
                })}
                onClick={() => onEditGlossaryTerm(record as GlossaryTerm)}
              />
            </div>
          );
        },
      });
    }

    return data;
  }, [
    permissions,
    tableColumnsWidth,
    termTaskThreads,
    handleApproveGlossaryTerm,
    handleRejectGlossaryTerm,
    handleLoadMoreChildren,
    loadingChildren,
    expandedRowKeys,
    loadedNestedCountByFqn,
    derivationByTermId,
    termsUseProperties,
  ]);

  const handleCheckboxChange = useCallback(
    (key: string, checked: boolean) => {
      const optionsToUse = GLOSSARY_TERM_STATUS_OPTIONS;

      if (key === 'all') {
        if (checked) {
          setStatusDropdownSelection([
            'all',
            ...optionsToUse.map((option) => option.value),
          ]);
        } else {
          setStatusDropdownSelection([]);
        }
      } else {
        setStatusDropdownSelection((prev: string[]) => {
          const newCheckedList = checked
            ? [...prev, key]
            : prev.filter((item) => item !== key);

          const allChecked = (optionsToUse as { value: string }[]).every(
            (opt) => newCheckedList.includes(opt.value ?? '')
          );

          if (allChecked) {
            return ['all', ...newCheckedList];
          }

          return newCheckedList.filter((item) => item !== 'all');
        });
      }
    },
    [setStatusDropdownSelection]
  );

  const handleStatusSelectionDropdownSave = () => {
    setSelectedStatus(statusDropdownSelection);
    setIsStatusDropdownVisible(false);
  };

  const handleStatusSelectionDropdownCancel = () => {
    setStatusDropdownSelection(selectedStatus);
    setIsStatusDropdownVisible(false);
  };

  const toggleExpandAll = useCallback(async () => {
    // Drive the action off the expand-all mode flag, not a row-count equality:
    // a partially loaded tree (only the first page of nested terms) never has
    // every expandable row expanded, so a row-count check would wrongly treat
    // a second click as another expand and reset the accumulated pages.
    if (toggleExpandBtn) {
      // Collapse all - reload the first page of top-level terms and clear the
      // accumulated expand-all tree state so a later expand starts clean.
      setToggleExpandBtn(false);
      setExpandedRowKeys([]);
      setCurrentPage(1);
      setExpandTree({ loaded: 0, total: 0 });
      expandedTreeFlatRef.current = [];
      handlePagingChange((prev) => ({
        ...prev,
        after: undefined,
        before: undefined,
      }));
      fetchAllTerms();
    } else {
      // Enter expand-all mode explicitly so the "load more" bar stays visible
      // through subsequent renders (e.g. after a manual row collapse).
      setToggleExpandBtn(true);
      fetchExpadedTree();
    }
  }, [toggleExpandBtn, fetchAllTerms, fetchExpadedTree, handlePagingChange]);

  // Deleting a term returns here as soon as the delete job is queued, so the
  // first fetch can still list the term and its children. Reload the current
  // view once the job finishes; both fetches share the request sequence, so a
  // slower earlier response cannot write the deleted rows back.
  const refreshAfterAsyncDelete = useCallback(() => {
    if (toggleExpandBtn) {
      fetchExpadedTree();
    } else {
      setCurrentPage(1);
      handlePagingChange((prev) => ({
        ...prev,
        after: undefined,
        before: undefined,
      }));
      fetchAllTerms();
    }
  }, [toggleExpandBtn, fetchAllTerms, fetchExpadedTree, handlePagingChange]);

  useOnAsyncDeleteCompleted(refreshAfterAsyncDelete);

  const handleEditGlossary = () => {
    navigate({
      pathname: getEntityBulkEditPath(
        isGlossary ? EntityType.GLOSSARY : EntityType.GLOSSARY_TERM,
        activeGlossary?.fullyQualifiedName ?? ''
      ),
    });
  };

  const handleSearchChange = useCallback(
    (value: string) => {
      setSearchInput(value);
      debouncedSetSearchTerm(value);
    },
    [debouncedSetSearchTerm]
  );

  const extraTableFilters = useMemo(() => {
    let expandCollapseLabel = '';

    if (isExpandingAll) {
      expandCollapseLabel = t('label.loading');
    } else if (toggleExpandBtn) {
      expandCollapseLabel = t('label.collapse-all');
    } else {
      expandCollapseLabel = t('label.expand-all');
    }

    return (
      <>
        <Input
          autoComplete="off"
          // A narrow persona widget wraps the actions below rather than squeezing the search box.
          className="tw:mr-auto tw:w-80 tw:min-w-48"
          inputDataTestId="search-glossary-terms-input"
          placeholder={t('label.search-entity', {
            entity: t('label.term-plural'),
          })}
          size="sm"
          value={searchInput}
          onChange={handleSearchChange}
        />

        <div className="tw:flex tw:shrink tw:flex-wrap tw:items-center tw:gap-5">
          <PopoverTrigger
            isOpen={isStatusDropdownVisible}
            onOpenChange={setIsStatusDropdownVisible}>
            <Button
              color="link-color"
              data-testid="glossary-status-dropdown"
              iconTrailing={ChevronDown}
              size="sm">
              {t('label.status')}
            </Button>
            <Popover containerClassName="tw:p-3" placement="bottom end">
              <div
                className="tw:flex tw:w-48 tw:flex-col tw:gap-3"
                data-testid="glossary-status-dropdown-menu">
                <div className="tw:flex tw:flex-col tw:gap-2">
                  {GLOSSARY_TERM_STATUS_OPTIONS.map((option) => (
                    <Checkbox
                      data-testid={`glossary-status-option-${option.value}`}
                      isSelected={statusDropdownSelection.includes(
                        option.value
                      )}
                      key={option.value}
                      label={option.text}
                      onChange={(checked) =>
                        handleCheckboxChange(option.value, checked)
                      }
                    />
                  ))}
                </div>
                <div className="tw:flex tw:justify-end tw:gap-2 tw:border-t tw:border-secondary tw:pt-3">
                  <Button
                    color="secondary"
                    data-testid="glossary-status-cancel-btn"
                    size="sm"
                    onPress={handleStatusSelectionDropdownCancel}>
                    {t('label.cancel')}
                  </Button>
                  <Button
                    color="primary"
                    data-testid="glossary-status-save-btn"
                    size="sm"
                    onPress={handleStatusSelectionDropdownSave}>
                    {t('label.save')}
                  </Button>
                </div>
              </div>
            </Popover>
          </PopoverTrigger>

          {getBulkEditButton(canEditAll, handleEditGlossary)}

          <Button
            showTextWhileLoading
            color="link-color"
            data-testid="expand-collapse-all-button"
            iconLeading={
              toggleExpandBtn
                ? ChevronCollapseVertical
                : ChevronSelectorVertical
            }
            isDisabled={isExpandingAll}
            isLoading={isExpandingAll}
            size="sm"
            onPress={toggleExpandAll}>
            {expandCollapseLabel}
          </Button>
        </div>
      </>
    );
  }, [
    toggleExpandBtn,
    isExpandingAll,
    isStatusDropdownVisible,
    statusDropdownSelection,
    handleCheckboxChange,
    searchInput,
    toggleExpandAll,
    canEditAll,
  ]);

  const handleAddGlossaryTermClick = () => {
    onAddGlossaryTerm(
      isGlossary ? undefined : (activeGlossary as GlossaryTerm)
    );
  };

  const getRowClassName = useCallback(
    (record: ModifiedGlossaryTerm) => {
      const isNested = (record.level ?? 0) > 0;
      const isExpanded = expandedRowKeys.includes(
        record.fullyQualifiedName || ''
      );
      const rowClasses: string[] = [];

      if (!record.isLoadMoreButton) {
        rowClasses.push('glossary-term-draggable-row');
      }
      if (isNested || isExpanded) {
        rowClasses.push('glossary-nested-row');
      }
      const proposalSource = getProposalSource(record);
      if (proposalSource) {
        rowClasses.push(
          proposalSource === 'ai'
            ? 'glossary-ai-draft-row'
            : 'glossary-person-proposal-row'
        );
      }
      if (proposalSource && record.id === selectedProposalId) {
        rowClasses.push('glossary-proposal-row-selected');
      }

      return rowClasses.join(' ');
    },
    [expandedRowKeys, selectedProposalId]
  );

  const expandableConfig: ExpandableConfig<ModifiedGlossaryTerm> = useMemo(
    () => ({
      expandIcon: (props) =>
        renderGlossaryExpandIcon(props, loadingChildren, t),
      expandedRowKeys: expandedRowKeys,
      onExpand: async (expanded, record) => {
        if (expanded) {
          // Add to expanded keys immediately for responsive UI
          setExpandedRowKeys((prev) => [
            ...prev,
            record.fullyQualifiedName || '',
          ]);

          // Load children if needed
          if (
            (!record.children || record.children.length === 0) &&
            record.childrenCount &&
            record.childrenCount > 0
          ) {
            await fetchChildTerms(record.fullyQualifiedName || '');
          }

          return;
        }
        // Remove from expanded keys immediately
        const newExpandedKeys = expandedRowKeys.filter(
          (key) => key !== record.fullyQualifiedName
        );
        setExpandedRowKeys(newExpandedKeys);
      },
      rowExpandable: (record) => {
        const rec = record;
        const isLoadMoreRow = rec.isLoadMoreButton;
        const hasChildren =
          (rec.childrenCount ?? 0) > 0 || (rec.children?.length ?? 0) > 0;

        return !isLoadMoreRow && hasChildren;
      },
    }),
    [
      glossaryTerms,
      setGlossaryChildTerms,
      expandedRowKeys,
      loadingChildren,
      fetchChildTerms,
      glossaryChildTerms,
      t,
    ]
  );

  const handleMoveRow = useCallback(
    async (dragRecord: GlossaryTerm, dropRecord?: GlossaryTerm) => {
      const dropRecordFqnPart =
        Fqn.split(dragRecord.fullyQualifiedName ?? '').length === 2;

      if (isUndefined(dropRecord) && dropRecordFqnPart) {
        return;
      }
      if (dragRecord.id === dropRecord?.id) {
        return;
      }

      setMovedGlossaryTerm({
        from: dragRecord,
        to: dropRecord,
      });
      setIsModalOpen(true);
    },
    []
  );

  const moveDraggedGlossaryTermToRoot = useCallback(() => {
    const dragRecord = draggedGlossaryTermRef.current;
    draggedGlossaryTermRef.current = undefined;

    if (dragRecord) {
      handleMoveRow(dragRecord);
    }
  }, [handleMoveRow]);

  const handleChangeGlossaryTerm = async () => {
    if (movedGlossaryTerm) {
      setIsTableLoading(true);
      const newTermData = {
        ...movedGlossaryTerm.from,
        parent: isUndefined(movedGlossaryTerm.to)
          ? null
          : {
              fullyQualifiedName: movedGlossaryTerm.to.fullyQualifiedName,
            },
      };
      const jsonPatch = compare(movedGlossaryTerm.from, newTermData);

      try {
        await patchGlossaryTerm(movedGlossaryTerm.from?.id || '', jsonPatch);
        refreshGlossaryTerms?.();
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsTableLoading(false);
        setIsModalOpen(false);
      }
    }
  };

  const onDragConfirmationModalClose = useCallback(() => {
    setIsModalOpen(false);
    setConfirmCheckboxChecked(false);
  }, []);

  const hasReviewers = useMemo(() => {
    return !isEmpty(activeGlossary.reviewers);
  }, [movedGlossaryTerm, activeGlossary]);

  const processTermsWithLoadMore = useCallback(
    (terms: ModifiedGlossaryTerm[], level = 0): ModifiedGlossaryTerm[] => {
      return terms.map((term) => {
        let processedTerm: ModifiedGlossaryTerm = { ...term, level };

        if (term.children && term.children.length > 0) {
          processedTerm = {
            ...processedTerm,
            children: processTermsWithLoadMore(term.children, level + 1),
          };
        }

        if (term.hasMoreChildren) {
          const loadMoreItem: ModifiedGlossaryTerm = {
            id: `${term.fullyQualifiedName}-load-more`,
            name: 'load-more-placeholder',
            fullyQualifiedName: `${term.fullyQualifiedName}-load-more`,
            description: '',
            displayName: '',
            entityStatus: term.entityStatus,
            isLoadMoreButton: true,
            parentRecord: term,
            level: level + 1,
          } as ModifiedGlossaryTerm;

          processedTerm = {
            ...processedTerm,
            children: [...(processedTerm.children ?? []), loadMoreItem],
          };
        }

        return processedTerm;
      });
    },
    []
  );

  const filteredGlossaryTerms = useMemo(() => {
    if (!Array.isArray(glossaryTerms)) {
      return [];
    }

    return processTermsWithLoadMore(glossaryTerms);
  }, [glossaryTerms, processTermsWithLoadMore]);

  const glossaryTermByFqn = useMemo(() => {
    const termByFqn = new Map<string, ModifiedGlossaryTerm>();
    const walk = (terms: ModifiedGlossaryTerm[]) => {
      terms.forEach((term) => {
        if (term.fullyQualifiedName) {
          termByFqn.set(term.fullyQualifiedName, term);
        }
        if (term.children?.length) {
          walk(term.children as ModifiedGlossaryTerm[]);
        }
      });
    };
    walk(filteredGlossaryTerms);

    return termByFqn;
  }, [filteredGlossaryTerms]);

  const { dragAndDropHooks } = useDragAndDrop({
    getItems: (keys) => {
      const key = Array.from(keys)[0];
      const record = key ? glossaryTermByFqn.get(String(key)) : undefined;

      if (!record || record.isLoadMoreButton) {
        return [];
      }

      return [{ [GLOSSARY_TERM_DRAG_TYPE]: record.fullyQualifiedName ?? '' }];
    },
    acceptedDragTypes: [GLOSSARY_TERM_DRAG_TYPE],
    onDragStart: (event) => {
      const key = Array.from(event.keys)[0];
      const record = key ? glossaryTermByFqn.get(String(key)) : undefined;

      if (!record || record.isLoadMoreButton) {
        draggedGlossaryTermRef.current = undefined;

        return;
      }

      draggedGlossaryTermRef.current = record as GlossaryTerm;
      setIsDraggingTerm(true);
    },
    onDragEnd: () => {
      draggedGlossaryTermRef.current = undefined;
      setIsDraggingTerm(false);
      setIsTopLevelDropActive(false);
    },
    getDropOperation: (target, types) => {
      let operation: DropOperation = 'move';

      if (!types.has(GLOSSARY_TERM_DRAG_TYPE)) {
        operation = 'cancel';
      } else if (target.type === 'item') {
        const record = glossaryTermByFqn.get(String(target.key));
        const isReparentTarget =
          target.dropPosition === 'on' && !!record && !record.isLoadMoreButton;
        operation = isReparentTarget ? 'move' : 'cancel';
      }

      return operation;
    },
    onItemDrop: (event) => {
      const dragRecord = draggedGlossaryTermRef.current;
      draggedGlossaryTermRef.current = undefined;
      const targetRecord = glossaryTermByFqn.get(String(event.target.key));

      if (dragRecord && targetRecord && !targetRecord.isLoadMoreButton) {
        handleMoveRow(dragRecord, targetRecord as GlossaryTerm);
      }
    },
    onRootDrop: () => {
      moveDraggedGlossaryTermToRoot();
    },
  });

  useEffect(() => {
    const scrollEl = scrollContainerRef.current;

    if (!isDraggingTerm || !scrollEl) {
      return;
    }

    const targets = [
      scrollEl.querySelector('thead'),
      scrollEl.querySelector('[data-testid="table-toolbar"]'),
    ].filter((el): el is HTMLElement => el instanceof HTMLElement);

    const isAlreadyTopLevel = () => {
      const term = draggedGlossaryTermRef.current;

      return !!term && Fqn.split(term.fullyQualifiedName ?? '').length === 2;
    };

    const isRowDropTargetActive = () =>
      !!scrollEl.querySelector('tr[data-drop-target]');

    const onDragOver = (event: DragEvent) => {
      if (isAlreadyTopLevel()) {
        return;
      }

      if (isRowDropTargetActive()) {
        setIsTopLevelDropActive(false);

        return;
      }

      event.preventDefault();
      event.stopPropagation();

      if (event.dataTransfer) {
        event.dataTransfer.dropEffect = 'move';
      }

      setIsTopLevelDropActive(true);
    };

    const onDragLeave = (event: DragEvent) => {
      const element = event.currentTarget as HTMLElement;

      if (!element.contains(event.relatedTarget as Node | null)) {
        setIsTopLevelDropActive(false);
      }
    };

    const onDrop = (event: DragEvent) => {
      if (isRowDropTargetActive()) {
        return;
      }

      event.preventDefault();
      event.stopPropagation();
      setIsTopLevelDropActive(false);
      moveDraggedGlossaryTermToRoot();
    };

    targets.forEach((element) => {
      element.addEventListener('dragover', onDragOver);
      element.addEventListener('dragleave', onDragLeave);
      element.addEventListener('drop', onDrop);
    });

    return () => {
      targets.forEach((element) => {
        element.removeEventListener('dragover', onDragOver);
        element.removeEventListener('dragleave', onDragLeave);
        element.removeEventListener('drop', onDrop);
      });
    };
  }, [isDraggingTerm, moveDraggedGlossaryTermToRoot]);

  // Trigger new fetch when the search term, status filter or page size
  // changes. Each resets pagination back to the first page.
  useEffect(() => {
    if (
      activeGlossary &&
      previousGlossaryFQN === activeGlossary?.fullyQualifiedName
    ) {
      setCurrentPage(1);
      handlePagingChange((prev) => ({
        ...prev,
        after: undefined,
        before: undefined,
      }));
      fetchAllTerms();
    }
  }, [searchTerm, selectedStatus, pageSize]);

  // Check if this is due to search or filter returning no results
  const isSearchActive = hasActiveSearchTerm(searchTerm);
  const hasNoTerms = isEmpty(glossaryTerms);

  const showPagination = glossaryTerms.length > 0;
  // In expand-all mode, offer a "load more" affordance instead of page
  // navigation: the tree is fetched a page of nested terms at a time.
  const showExpandTreeLoadMore = computeShowExpandTreeLoadMore(
    toggleExpandBtn,
    expandTree.after
  );

  const handleExpandTreeLoadMore = () => {
    if (expandTree.after) {
      fetchExpadedTree(true);
    }
  };

  const handleGlossaryTermPageChange = ({
    currentPage: nextPage,
    cursorType,
  }: PagingHandlerParams) => {
    setCurrentPage(nextPage);

    // Search results are offset-paged; the listing is cursor-paged.
    if (isSearchActive) {
      fetchAllTerms({ offset: (nextPage - 1) * pageSize });

      return;
    }

    const cursor =
      cursorType === CursorType.BEFORE ? paging.before : paging.after;
    fetchAllTerms(
      cursorType === CursorType.BEFORE ? { before: cursor } : { after: cursor }
    );
  };

  if (
    shouldShowEmptyPlaceholder(
      hasNoTerms,
      isSearchActive,
      totalTermsCount,
      isTableLoading
    )
  ) {
    return (
      <GlossaryTermEmptyPlaceholder
        canCreate={Boolean(permissions.Create)}
        containerRef={tableContainerRef}
        glossaryTermStatus={glossaryTermStatus}
        isGlossary={isGlossary}
        t={t}
        onAddGlossaryTermClick={handleAddGlossaryTermClick}
      />
    );
  }

  // Renders the table (or its empty state) plus the pagination / expand-all
  // load-more affordance below it — kept as its own closure so the branching
  // between the two table variants and the two footers stays out of the
  // component's own cyclomatic complexity.
  const renderTableSection = () =>
    glossaryTerms.length > 0 ? (
      <TableCard.Root
        className="tw:flex tw:min-h-0 tw:flex-1 tw:flex-col"
        size="sm">
        <Table
          cellClassName="tw:p-2 tw:align-middle"
          columns={columns}
          // Flex column so the scroll region below has a bounded box to fill.
          containerClassName="glossary-terms-table drop-over-background tw:border-0 tw:rounded-none tw:flex tw:flex-col tw:min-h-0 tw:flex-1"
          data-testid="glossary-terms-table"
          dataSource={filteredGlossaryTerms}
          defaultVisibleColumns={DEFAULT_VISIBLE_COLUMNS}
          dragAndDropHooks={dragAndDropHooks}
          expandable={expandableConfig}
          extraTableFilters={extraTableFilters}
          extraTableFiltersClassName="tw:flex-wrap tw:gap-y-2"
          loading={isTableLoading || isExpandingAll}
          pagination={false}
          rowClassName={getRowClassName}
          rowKey="fullyQualifiedName"
          scroll={GLOSSARY_TABLE_SCROLL}
          // Fill the panel rather than the rows' height, so the horizontal
          // scrollbar sits at the bottom instead of floating above empty space.
          scrollContainerClassName="tw:flex-1 tw:min-h-0 tw:max-h-none"
          size="small"
          staticVisibleColumns={STATIC_VISIBLE_COLUMNS}
        />
        {showExpandTreeLoadMore && (
          <div
            className="tw:flex tw:shrink-0 tw:items-center tw:gap-4 tw:border-t tw:border-secondary tw:bg-secondary tw:px-4 tw:py-3"
            data-testid="expand-tree-load-more">
            <Button
              color="secondary"
              data-testid="expand-tree-load-more-button"
              isDisabled={isLoadingMoreTree}
              isLoading={isLoadingMoreTree}
              size="sm"
              onPress={handleExpandTreeLoadMore}>
              {t('label.load-more')}
            </Button>
            <span className="tw:text-sm tw:text-tertiary">
              {t('label.showing-count-of-total-nested-terms', {
                current: expandTree.loaded,
                total: expandTree.total,
              })}
            </span>
          </div>
        )}
        {showPagination && (
          <div className="tw:shrink-0 tw:border-t tw:border-secondary tw:py-4">
            <NextPrevious
              currentPage={currentPage}
              isLoading={isTableLoading}
              isNumberBased={isSearchActive}
              pageSize={pageSize}
              paging={paging}
              pagingHandler={handleGlossaryTermPageChange}
              onShowSizeChange={handlePageSizeChange}
            />
          </div>
        )}
      </TableCard.Root>
    ) : (
      // Show empty state within the table container when search returns no results
      // This keeps the search bar and filters visible
      <TableCard.Root size="sm">
        <Table
          columns={columns}
          containerClassName="glossary-terms-table tw:border-0 tw:rounded-none"
          data-testid="glossary-terms-table"
          dataSource={[]}
          defaultVisibleColumns={DEFAULT_VISIBLE_COLUMNS}
          dragAndDropHooks={dragAndDropHooks}
          expandable={expandableConfig}
          extraTableFilters={extraTableFilters}
          extraTableFiltersClassName="tw:flex-wrap tw:gap-y-2"
          loading={isTableLoading}
          locale={{
            emptyText: (
              <div
                className="tw:relative tw:min-h-[220px]"
                data-testid={
                  isSearchActive
                    ? 'no-search-results-placeholder'
                    : 'no-filtered-results-placeholder'
                }>
                {isSearchActive ? (
                  <NoSearchResultsPlaceholder />
                ) : (
                  <NoFilteredResultsPlaceholder
                    description={t('message.filter-no-matching-terms')}
                  />
                )}
              </div>
            ),
          }}
          pagination={false}
          rowClassName={getRowClassName}
          rowKey="fullyQualifiedName"
          scroll={GLOSSARY_TABLE_SCROLL}
          size="small"
          staticVisibleColumns={STATIC_VISIBLE_COLUMNS}
        />
      </TableCard.Root>
    );

  return (
    <div
      className={classNames(
        'tw:flex tw:min-h-0 tw:flex-1 tw:flex-col',
        className
      )}>
      <div
        className="tw:flex tw:min-h-0 tw:w-full tw:flex-1 tw:flex-col"
        ref={tableContainerRef}>
        <div
          className={classNames(
            'glossary-terms-scroll-container tw:flex tw:flex-col',
            {
              'glossary-terms-scroll-container-drop-target':
                isTopLevelDropActive,
            }
          )}
          data-testid="glossary-terms-scroll-container"
          ref={scrollContainerRef}
          style={{ position: 'relative' }}>
          {renderTableSection()}
        </div>
        <ModalOverlay
          isDismissable={!isRejecting}
          isOpen={Boolean(pendingRejection)}
          onOpenChange={(isOpen) => !isOpen && handleRejectDialogClose()}>
          <Modal>
            <Dialog
              data-testid="glossary-term-reject-dialog"
              showCloseButton={!isRejecting}
              title={t('label.reject')}
              width={480}
              onClose={handleRejectDialogClose}>
              <Dialog.Content>
                <TextArea
                  isRequired
                  data-testid="glossary-term-reject-comment"
                  isDisabled={isRejecting}
                  label={t('label.comment')}
                  rows={4}
                  value={rejectionComment}
                  onChange={setRejectionComment}
                />
              </Dialog.Content>
              <Dialog.Footer>
                <Button
                  color="secondary"
                  isDisabled={isRejecting}
                  onPress={handleRejectDialogClose}>
                  {t('label.cancel')}
                </Button>
                <Button
                  color="primary-destructive"
                  data-testid="confirm-reject-glossary-term"
                  isDisabled={!rejectionComment.trim() || isRejecting}
                  isLoading={isRejecting}
                  onPress={handleRejectConfirm}>
                  {t('label.reject')}
                </Button>
              </Dialog.Footer>
            </Dialog>
          </Modal>
        </ModalOverlay>
        <GlossaryTermMoveConfirmationModal
          confirmCheckboxChecked={confirmCheckboxChecked}
          hasReviewers={hasReviewers}
          isModalOpen={isModalOpen}
          isTableLoading={isTableLoading}
          movedGlossaryTerm={movedGlossaryTerm}
          t={t}
          onChangeGlossaryTerm={handleChangeGlossaryTerm}
          onConfirmCheckboxChange={setConfirmCheckboxChecked}
          onDragConfirmationModalClose={onDragConfirmationModalClose}
        />
      </div>
    </div>
  );
};

export default GlossaryTermTab;
