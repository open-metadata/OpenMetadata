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

import React from 'react';
import { Navigate, Route, Routes, useParams } from 'react-router-dom';
import { ROUTES } from '../../../constants/constants';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { withPageSuspenseFallback } from '../withSuspenseFallback';

const ContextCenterDashboardPage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage'
      )
  )
);

const ContextCenterArticlesPage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/ContextCenterPage/ContextCenterArticlesPage/ContextCenterArticlesPage'
      )
  )
);

const ContextCenterDocumentsPage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/ContextCenterPage/ContextCenterDocumentsPage/ContextCenterDocumentsPage'
      )
  )
);

const ContextCenterMemoriesPage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/ContextCenterPage/ContextCenterMemoriesPage/ContextCenterMemoriesPage'
      )
  )
);

const KnowledgeCenterFilterPage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/KnowledgeCenterFilterPage/KnowledgeCenterFilterPage'
      )
  )
);

const ContextCenterAIContextPage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/ContextCenterPage/ContextCenterAIContextPage/ContextCenterAIContextPage'
      )
  )
);

const ContextCenterAIContextDetailPage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/ContextCenterPage/ContextCenterAIContextPage/ContextCenterAIContextDetailPage'
      )
  )
);

const ContextCenterArchivePage = withPageSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../../pages/ContextCenterPage/ContextCenterArchivePage/ContextCenterArchivePage'
      )
  )
);

/** Files have a page of their own only in AI mode; here a link to one opens it in the list. */
const DocumentInList = () => {
  const { id = '' } = useParams();

  return <Navigate replace to={contextCenterClassBase.getDocumentPath(id)} />;
};

const ContextCenterRouter = () => {
  return (
    <Routes>
      <Route
        element={<Navigate replace to={ROUTES.CONTEXT_CENTER_OVERVIEW} />}
        path="/"
      />
      <Route
        element={<ContextCenterDashboardPage />}
        path={ROUTES.CONTEXT_CENTER_OVERVIEW.replace(ROUTES.CONTEXT_CENTER, '')}
      />
      {[
        ROUTES.CONTEXT_CENTER_ARTICLES,
        ROUTES.CONTEXT_CENTER_ARTICLE_DETAIL,
        ROUTES.CONTEXT_CENTER_ARTICLE_DETAIL_WITH_TAB,
        ROUTES.CONTEXT_CENTER_ARTICLE_DETAIL_WITH_SUB_TAB,
        ROUTES.CONTEXT_CENTER_ARTICLE_VERSION,
      ].map((route) => (
        <Route
          element={<ContextCenterArticlesPage />}
          key={route}
          path={route.replace(ROUTES.CONTEXT_CENTER, '')}
        />
      ))}
      <Route
        element={<ContextCenterDocumentsPage />}
        path={ROUTES.CONTEXT_CENTER_DOCUMENTS.replace(
          ROUTES.CONTEXT_CENTER,
          ''
        )}
      />
      <Route
        element={<DocumentInList />}
        path={ROUTES.CONTEXT_CENTER_DOCUMENT_DETAIL.replace(
          ROUTES.CONTEXT_CENTER,
          ''
        )}
      />
      {/* Articles are started from the list here. */}
      <Route
        element={<Navigate replace to={ROUTES.CONTEXT_CENTER_ARTICLES} />}
        path={ROUTES.CONTEXT_CENTER_NEW_ARTICLE.replace(
          ROUTES.CONTEXT_CENTER,
          ''
        )}
      />
      <Route
        element={<ContextCenterMemoriesPage />}
        path={ROUTES.CONTEXT_CENTER_MEMORIES.replace(ROUTES.CONTEXT_CENTER, '')}
      />
      <Route
        element={<KnowledgeCenterFilterPage />}
        path={ROUTES.CONTEXT_CENTER_FILTER.replace(ROUTES.CONTEXT_CENTER, '')}
      />
      <Route
        element={<ContextCenterAIContextPage />}
        path={ROUTES.CONTEXT_CENTER_AI_CONTEXT.replace(
          ROUTES.CONTEXT_CENTER,
          ''
        )}
      />
      <Route
        element={<ContextCenterAIContextDetailPage />}
        path={ROUTES.CONTEXT_CENTER_AI_CONTEXT_DETAIL.replace(
          ROUTES.CONTEXT_CENTER,
          ''
        )}
      />
      <Route
        element={<ContextCenterArchivePage />}
        path={ROUTES.CONTEXT_CENTER_ARCHIVE.replace(ROUTES.CONTEXT_CENTER, '')}
      />
      <Route element={<Navigate replace to={ROUTES.NOT_FOUND} />} path="*" />
    </Routes>
  );
};

export default ContextCenterRouter;
