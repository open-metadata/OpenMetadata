/*
 *  Copyright 2024 Collate.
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
  Box,
  Select,
  SelectItemType,
  Typography,
} from '@openmetadata/ui-core-components';
import { ChevronRight } from '@openmetadata/ui-core-components/icons';
import { debounce } from 'lodash';
import React, {
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { Collection, Key, ListBoxLoadMoreItem } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { Node } from 'reactflow';
import { useShallow } from 'zustand/react/shallow';
import {
  DEBOUNCE_TIMEOUT,
  INITIAL_NODE_ITEMS_LENGTH,
  NODE_ITEMS_PAGE_SIZE,
  ZOOM_TRANSITION_DURATION,
} from '../../../../constants/Lineage.constants';
import { EntityLineageNodeType } from '../../../../enums/entity.enum';
import { LineagePlatformView } from '../../../../hooks/lineage/types';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import { LineageSearchMatch } from '../../../../interface/lineage.interface';
import { searchLineageNodes } from '../../../../rest/lineageAPI';
import { EntityIconSize } from '../../../../utils/EntityIconUtils';
import { getEntityChildrenAndLabel } from '../../../../utils/EntityLineageNodeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  getLineageQueryFilter,
  LINEAGE_SEARCH_MIN_LENGTH,
} from '../../../../utils/Lineage/LineageQuery.utils';
import { getLineageDomainScope } from '../../../../utils/Lineage/LineageUtils';
import searchClassBase from '../../../../utils/SearchClassBase';
import serviceUtilClassBase from '../../../../utils/ServiceUtilClassBase';
import Loader from '../../../common/Loader/Loader';
import { useLineageHandlers } from '../../../Lineage/Lineage/LineageHandlersContext';
import {
  getNodeOptionSubtitle,
  getVisibleOptions,
} from './LineageSearchSelect.utils';

type LineageSearchOption = SelectItemType & {
  label: string;
  // Built only when the list renders the option: the subtitle parses the FQN,
  // and a large lineage rebuilds every option whenever a node is drawn.
  renderContent: () => ReactNode;
};

/**
 * The option for a node: one drawn on the graph, or a server match not drawn
 * yet, so the two always render alike.
 */
const getNodeOption = (match: LineageSearchMatch): LineageSearchOption => {
  const name = getEntityName(match);

  return {
    id: match.fullyQualifiedName,
    label: name,
    renderContent: () => {
      const subtitle = getNodeOptionSubtitle(match);

      return (
        <Box
          align="center"
          className="tw:w-full tw:min-w-0"
          data-testid={`option-${match.fullyQualifiedName}`}
          gap={2}>
          <img
            alt={match.serviceType}
            className="tw:shrink-0"
            height="16px"
            src={serviceUtilClassBase.getServiceTypeLogo(match)}
            width="16px"
          />
          <Box className="tw:min-w-0 tw:flex-1" direction="col">
            <Typography ellipsis size="text-sm">
              {name}
            </Typography>
            {subtitle && (
              <Typography ellipsis color="secondary" size="text-xs">
                {subtitle}
              </Typography>
            )}
          </Box>
        </Box>
      );
    },
  };
};

const LineageSearchSelect = () => {
  const { t } = useTranslation();
  const { onNodeClick, revealNode } = useLineageHandlers();
  // `nodes` itself is read when needed, not subscribed to: it changes every
  // drag frame. The id key changes only when nodes are added or removed.
  const nodeIdsKey = useLineageStore((s) =>
    s.nodes.map((node) => node.id).join('|')
  );
  const {
    reactFlowInstance,
    zoomValue,
    isPlatformLineage,
    platformView,
    setSelectedColumn,
    entityFqn,
    entityType,
    upstreamDepth,
    downstreamDepth,
    timeFilter,
    selectedQuickFilters,
    isColumnLevelLineage,
  } = useLineageStore(
    useShallow((s) => ({
      reactFlowInstance: s.reactFlowInstance,
      zoomValue: s.zoomValue,
      isPlatformLineage: s.isPlatformLineage,
      platformView: s.platformView,
      setSelectedColumn: s.setSelectedColumn,
      entityFqn: s.entityFqn,
      entityType: s.entityType,
      upstreamDepth: s.lineageConfig.upstreamDepth,
      downstreamDepth: s.lineageConfig.downstreamDepth,
      timeFilter: s.timeFilter,
      selectedQuickFilters: s.selectedQuickFilters,
      isColumnLevelLineage: s.isColumnLevelLineage,
    }))
  );
  const { activeDomain, isDomainRestricted } = useDomainStore();
  const graphQueryFilter = useMemo(
    () =>
      getLineageQueryFilter(
        selectedQuickFilters ?? [],
        getLineageDomainScope(isDomainRestricted, activeDomain)
      ),
    [selectedQuickFilters, isDomainRestricted, activeDomain]
  );
  // Nodes of the whole lineage that match the typed text, found on the server.
  // Those not drawn yet are offered below the drawn matches.
  const [remoteOptions, setRemoteOptions] = useState<LineageSearchOption[]>([]);
  const [isSearching, setIsSearching] = useState<boolean>(false);
  const [isRevealing, setIsRevealing] = useState<boolean>(false);
  const remoteRequestRef = useRef(0);
  const abortControllerRef = useRef<AbortController | null>(null);
  const pendingRevealRef = useRef<string>();
  const selectingLabelRef = useRef<string | null>(null);
  const [allOptions, setAllOptions] = useState<LineageSearchOption[]>([]);
  const [renderedOptions, setRenderedOptions] = useState<LineageSearchOption[]>(
    []
  );
  const [searchValue, setSearchValue] = useState<string>('');
  const searchValueRef = useRef(searchValue);
  searchValueRef.current = searchValue;
  const isOpenRef = useRef(false);
  const [inputValue, setInputValue] = useState<string>('');
  const [selectedOption, setSelectedOption] =
    useState<LineageSearchOption | null>(null);

  const generateNodeOptions = useCallback(() => {
    const optionsMap: Map<string, LineageSearchOption> = new Map();

    useLineageStore.getState().nodes.forEach((nodeObj) => {
      if (nodeObj.type === EntityLineageNodeType.LOAD_MORE) {
        return;
      }
      const { node } = nodeObj.data;
      if (!node?.fullyQualifiedName) {
        return;
      }

      const nodeOption = getNodeOption(node);
      optionsMap.set(nodeOption.id, nodeOption);

      // Columns are searchable only while column lineage is drawn; otherwise
      // a table's columns would fill the list whenever its name is typed.
      if (!isColumnLevelLineage) {
        return;
      }

      const { children: childrenFlatten } = getEntityChildrenAndLabel(node);

      childrenFlatten.forEach((column) => {
        // A metric is its own column-lineage endpoint, so its only child is the
        // node itself. Both options key on FQN, so without this the child would
        // overwrite the node option added above and render the node with the
        // column-style label.
        if (column.fullyQualifiedName === node.fullyQualifiedName) {
          return;
        }

        const columnOption: LineageSearchOption = {
          id: column.fullyQualifiedName ?? '',
          label: getEntityName(column),
          renderContent: () => (
            <Box
              align="center"
              data-testid={`option-${column.fullyQualifiedName}`}
              gap={1}>
              <Box align="center" gap={1}>
                <img
                  alt={node.serviceType}
                  height="16px"
                  src={serviceUtilClassBase.getServiceTypeLogo(node)}
                  width="16px"
                />
                <Typography className="tw:text-tertiary" size="text-xs">
                  {getEntityName(node)}
                </Typography>
                <ChevronRight
                  aria-hidden="true"
                  className="tw:size-3 tw:text-fg-quaternary"
                />
              </Box>
              <Box align="center" gap={1}>
                {searchClassBase.getEntityIconWithBg(
                  node.entityType ?? '',
                  EntityIconSize.Size14
                )}
                <Typography ellipsis size="text-sm">
                  {getEntityName(column)}
                </Typography>
              </Box>
            </Box>
          ),
        };
        optionsMap.set(columnOption.id, columnOption);
      });
    });

    return Array.from(optionsMap.values());
  }, [isColumnLevelLineage]);

  const searchRemoteOptions = useCallback(
    async (value: string) => {
      const requestId = ++remoteRequestRef.current;
      abortControllerRef.current?.abort();
      if (value.trim().length < LINEAGE_SEARCH_MIN_LENGTH || !entityFqn) {
        setRemoteOptions([]);
        setIsSearching(false);

        return;
      }
      const controller = new AbortController();
      abortControllerRef.current = controller;
      setIsSearching(true);
      try {
        const matches = await searchLineageNodes(
          {
            fqn: entityFqn,
            type: entityType,
            upstreamDepth,
            downstreamDepth,
            startTime: timeFilter?.startTime,
            endTime: timeFilter?.endTime,
          },
          value,
          graphQueryFilter || undefined,
          controller.signal
        );
        if (requestId === remoteRequestRef.current) {
          setRemoteOptions(matches.map(getNodeOption));
          setIsSearching(false);
        }
      } catch {
        // The drawn matches still show; a failed or aborted server search adds none.
        if (requestId === remoteRequestRef.current) {
          setRemoteOptions([]);
          setIsSearching(false);
        }
      }
    },
    [
      entityFqn,
      entityType,
      upstreamDepth,
      downstreamDepth,
      timeFilter?.startTime,
      timeFilter?.endTime,
      graphQueryFilter,
    ]
  );

  const debouncedSearchRemoteOptions = useMemo(
    () => debounce(searchRemoteOptions, DEBOUNCE_TIMEOUT),
    [searchRemoteOptions]
  );

  useEffect(() => {
    return () => {
      debouncedSearchRemoteOptions.cancel();
      abortControllerRef.current?.abort();
      setIsSearching(false);
    };
  }, [debouncedSearchRemoteOptions]);

  // Drawn matches first, then the server's matches that are not drawn.
  const displayedOptions = useMemo(() => {
    if (!searchValue) {
      return renderedOptions;
    }
    const seenIds = new Set(allOptions.map((option) => option.id));
    const uniqueRemote: LineageSearchOption[] = [];
    remoteOptions.forEach((option) => {
      if (!seenIds.has(option.id)) {
        seenIds.add(option.id);
        uniqueRemote.push(option);
      }
    });

    return [...renderedOptions, ...uniqueRemote];
  }, [allOptions, remoteOptions, renderedOptions, searchValue]);

  const loadMoreData = () => {
    if (searchValue || renderedOptions.length >= allOptions.length) {
      return;
    }
    setRenderedOptions(
      allOptions.slice(0, renderedOptions.length + NODE_ITEMS_PAGE_SIZE)
    );
  };

  // Rebuilding replaces `allOptions`, so the current typed text is applied
  // immediately instead of flashing unfiltered options.
  const refreshOptions = useCallback(() => {
    const options = generateNodeOptions();
    setAllOptions(options);
    setRenderedOptions(getVisibleOptions(options, searchValueRef.current));
  }, [generateNodeOptions]);

  // While open, follow nodes being added or removed, but not drag updates.
  useEffect(() => {
    if (isOpenRef.current) {
      refreshOptions();
    }
  }, [nodeIdsKey, refreshOptions]);

  const handleOpenChange = useCallback(
    (open: boolean) => {
      isOpenRef.current = open;
      if (open) {
        refreshOptions();

        return;
      }
      remoteRequestRef.current += 1;
      abortControllerRef.current?.abort();
      debouncedSearchRemoteOptions.cancel();
      setIsSearching(false);
      setRemoteOptions([]);
      setSearchValue('');
      setRenderedOptions(allOptions.slice(0, INITIAL_NODE_ITEMS_LENGTH));
    },
    [allOptions, debouncedSearchRemoteOptions, refreshOptions]
  );

  const onOptionSelect = useCallback(
    (value?: string, skipCenter = false) => {
      const selectedNode = useLineageStore
        .getState()
        .nodes.find(
          (node: Node) => node.data.node.fullyQualifiedName === value
        );
      if (selectedNode) {
        onNodeClick(selectedNode);

        if (!skipCenter) {
          // Centre on what is actually drawn. LineageMap keeps the laid-out nodes
          // in its own state and feeds them to React Flow; the array reached here
          // through the provider is a different one, whose nodes are seeded at the
          // origin and never carry the ELK coordinates. Centring on those puts the
          // viewport at (0,0), and since the canvas renders with
          // onlyRenderVisibleElements, the node just picked is never drawn -- the
          // drawer opens on it while the graph sits somewhere else entirely.
          // Matching on fullyQualifiedName, the same key the lookup above uses,
          // avoids depending on the two arrays sharing node ids.
          const renderedPosition = reactFlowInstance
            ?.getNodes()
            .find(
              (node) => node.data?.node?.fullyQualifiedName === value
            )?.position;
          const { x, y } = renderedPosition ?? selectedNode.position;

          reactFlowInstance?.setCenter(x, y, {
            duration: ZOOM_TRANSITION_DURATION,
            zoom: zoomValue,
          });
        }
      } else if (remoteOptions.some((option) => option.id === value)) {
        // Not drawn yet: draw it with its path; the effect below selects it
        // once it is in the store. If it is not drawn, nothing is pending, so
        // a later Load more that draws it does not open it unasked.
        pendingRevealRef.current = value;
        setIsRevealing(true);
        revealNode(value ?? '').then((drawn) => {
          if (pendingRevealRef.current === value) {
            setIsRevealing(false);
            if (!drawn) {
              pendingRevealRef.current = undefined;
            }
          }
        });
      } else {
        setSelectedColumn(value ?? '');
      }
    },
    [
      onNodeClick,
      reactFlowInstance,
      remoteOptions,
      revealNode,
      setSelectedColumn,
      zoomValue,
    ]
  );

  useEffect(() => {
    const pending = pendingRevealRef.current;
    const isDrawn = useLineageStore
      .getState()
      .nodes.some(
        (node: Node) => node.data.node.fullyQualifiedName === pending
      );
    if (pending && isDrawn) {
      pendingRevealRef.current = undefined;
      setIsRevealing(false);
      // redrawLineage already centered the viewport on the revealed node.
      onOptionSelect(pending, true);
    }
  }, [nodeIdsKey, onOptionSelect]);

  // Both inputValue and value are controlled, so react-aria never
  // rewrites the input itself: it re-emits the current key on blur/close to
  // ask for the text to be synced back, and leaves clearing to us.
  const handleSelectionChange = (key: Key | null) => {
    const id = key === null ? null : String(key);
    if (id === (selectedOption?.id ?? null)) {
      setInputValue(selectedOption?.label ?? '');

      return;
    }
    const option =
      [...allOptions, ...remoteOptions].find((opt) => opt.id === id) ?? null;
    selectingLabelRef.current = option?.label ?? null;
    setSelectedOption(option);
    setInputValue(option?.label ?? '');
    onOptionSelect(id ?? undefined);
  };

  const handleInputChange = (value: string) => {
    // React Aria emits onInputChange with the chosen option's text right after
    // committing a selection; do not clear pendingRevealRef or fire a redundant
    // search when syncing that label.
    if (selectingLabelRef.current !== null) {
      const committedLabel = selectingLabelRef.current;
      selectingLabelRef.current = null;
      if (value === committedLabel) {
        setInputValue(value);

        return;
      }
    }

    debouncedSearchRemoteOptions.cancel();
    abortControllerRef.current?.abort();
    remoteRequestRef.current += 1;

    setInputValue(value);
    setSearchValue(value);
    setRenderedOptions(getVisibleOptions(allOptions, value));
    setRemoteOptions([]);
    pendingRevealRef.current = undefined;
    setIsRevealing(false);

    const shouldSearchRemote =
      value.trim().length >= LINEAGE_SEARCH_MIN_LENGTH && Boolean(entityFqn);
    setIsSearching(shouldSearchRemote);
    if (shouldSearchRemote) {
      debouncedSearchRemoteOptions(value);
    }

    if (!value && selectedOption) {
      setSelectedOption(null);
      onOptionSelect();
    }
  };

  if (isPlatformLineage || platformView !== LineagePlatformView.None) {
    return null;
  }

  const searchingIndicator = (
    <Box className="tw:py-2" justify="center">
      <Loader dataTestId="lineage-search-loading" size="x-small" />
    </Box>
  );

  const noResultsState = isColumnLevelLineage ? (
    t('label.no-data-found')
  ) : (
    <Box align="center" data-testid="lineage-search-no-results" direction="col">
      <Typography color="secondary" size="text-sm">
        {t('label.no-data-found')}
      </Typography>
      <Typography color="secondary" size="text-xs">
        {t('message.lineage-search-enable-column-lineage')}
      </Typography>
    </Box>
  );

  return (
    <Box align="center" gap={2}>
      <Select.ComboBox
        allowClear
        allowsEmptyCollection
        aria-label={t('label.search-entity', {
          entity: t('label.lineage'),
        })}
        className="tw:w-80"
        data-testid="lineage-search"
        emptyState={isSearching ? searchingIndicator : noResultsState}
        fontSize="sm"
        inputValue={inputValue}
        items={displayedOptions}
        placeholder={t('label.search-entity', {
          entity: isColumnLevelLineage
            ? t('label.assets-and-columns')
            : t('label.asset-plural'),
        })}
        // Grow to fit long asset paths, up to half the screen, from the
        // input's leading edge rather than centred under it.
        popoverClassName="tw:w-max tw:min-w-(--trigger-width) tw:max-w-[50vw]"
        popoverPlacement="bottom start"
        shortcut={false}
        size="md"
        value={selectedOption?.id ?? null}
        onChange={handleSelectionChange}
        onInputChange={handleInputChange}
        onOpenChange={handleOpenChange}>
        <Collection items={displayedOptions}>
          {(option) => (
            <Select.Item id={option.id} textValue={option.label}>
              {option.renderContent()}
            </Select.Item>
          )}
        </Collection>
        <ListBoxLoadMoreItem
          isLoading={isSearching && displayedOptions.length > 0}
          onLoadMore={loadMoreData}>
          {searchingIndicator}
        </ListBoxLoadMoreItem>
      </Select.ComboBox>
      {isRevealing && (
        <Loader dataTestId="lineage-reveal-loading" size="x-small" />
      )}
    </Box>
  );
};

export default React.memo(LineageSearchSelect);
