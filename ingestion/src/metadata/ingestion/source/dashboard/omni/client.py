#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
REST client for Omni (https://docs.omni.co/api).

Auth is a static Bearer API token. List endpoints use cursor pagination
(``pageInfo.nextCursor``). The Omni API is rate limited (60 req/min by
default), so topics are resolved from a single model-YAML call per model
rather than one call per topic.
"""

import re
import traceback
from collections.abc import Iterable
from typing import cast

import yaml
from cachetools import LRUCache

from metadata.generated.schema.entity.services.connections.dashboard.omniConnection import (
    OmniConnection,
)
from metadata.ingestion.connections.source_api_client import TrackedREST
from metadata.ingestion.ometa.client import ClientConfig
from metadata.ingestion.source.dashboard.omni.models import (
    DocumentsResponse,
    ModelsResponse,
    OmniDashboardDocument,
    OmniDocument,
    OmniField,
    OmniModel,
    OmniQuery,
    OmniTopic,
    OmniUser,
    QueryPresentation,
    UsersResponse,
)
from metadata.utils import fqn
from metadata.utils.constants import AUTHORIZATION_HEADER
from metadata.utils.helpers import clean_uri
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

PAGE_SIZE = 100
# The user directory is only exposed over SCIM, which is mounted next to the
# versioned REST API rather than under it.
SCIM_API_VERSION = "scim/v2"
SCIM_PAGE_SIZE = 100
# A workbook model id seen on a tile is resolved through ``baseModelId`` to its
# base semantic model. The Omni API is rate-limited (60 req/min), so each
# resolution is cached; the cache is bounded (AGENTS.md: all caches must be
# bounded) so a large ingestion cannot grow it without limit.
BASE_MODEL_ID_CACHE_SIZE = 1000
# Only the shared semantic-layer model(s) carry the real views/topics. SHARED is
# the global model and SHARED_EXTENSION adds to or overrides it (and can be the
# base model for workbooks); both can carry their own queryable topics/views. The
# other model kinds (QUERY, WORKBOOK, BRANCH, SCHEMA) are per-document and would
# explode the number of API calls against the 60 req/min rate limit.
SEMANTIC_MODEL_KINDS = {"SHARED", "SHARED_EXTENSION"}
# Omni model YAML uses LookML-like keys. A model bundle has a top-level ``model``
# file, ``<schema>/<name>.view`` files (physical tables + fields), and
# ``<name>.topic`` files (curated datasets that reference a base view).
_BASE_VIEW_KEYS = ("base_view", "base_view_name", "base_table", "view")
_TABLE_KEYS = ("sql_table_name", "table_name", "table", "sql_table")
_SCHEMA_KEYS = ("schema", "schema_name")


def canonical_ref(ref: str) -> str:
    """
    Canonicalize an Omni object reference so every spelling compares equal.

    Omni qualifies a reference with ``.``, ``/`` or ``__`` and always spells the
    schema part in lower case (``revenues__all_revenues``), while the model YAML
    paths carry the warehouse's own casing (``REVENUES/all_revenues.view``). A
    single underscore is a valid identifier character, so only the double
    underscore is treated as a separator.
    """
    return ref.replace("__", ".").replace("/", ".").casefold()


class OmniApiClient:
    """REST client wrapper for the Omni API."""

    client: TrackedREST
    scim_client: TrackedREST

    def __init__(self, config: OmniConnection, verify_ssl: bool | str | None = None):
        self.config = config
        # The Omni REST API lives under `<org-url>/api`. Be forgiving about what the
        # user enters: strip any trailing `/api` or `/api/v<n>` they may have copied
        # from the docs, then append the API root. The version ("v1") is added
        # separately by the REST client, so we must not leave it in the base URL.
        base_url = clean_uri(str(config.hostPort)).rstrip("/")
        base_url = re.sub(r"/api(/v\d+)?$", "", base_url)
        base_url = f"{base_url}/api"
        self.client = TrackedREST(self._client_config(base_url, "v1", verify_ssl), source_name="omni")
        self.scim_client = TrackedREST(self._client_config(base_url, SCIM_API_VERSION, verify_ssl), source_name="omni")
        # True after ``get_models``/``get_model_topics`` if any fetch behind the
        # model listing failed (a per-kind ``modelKind`` request, or a model's
        # YAML read). The source reads this to mark ``datamodel_listing`` failed,
        # which skips stale data-model deletion: a partial seen-set would
        # otherwise soft-delete extension models that still exist on the server.
        self.models_listing_failed: bool = False
        # Cache of model_id -> resolved base semantic-model id, so a workbook
        # model id seen on a tile is resolved through ``baseModelId`` at most
        # once (the Omni API is rate-limited at 60 req/min). Bounded with an
        # explicit ``maxsize`` (AGENTS.md: never use a bare dict as a cache).
        self._base_model_id_cache: LRUCache = LRUCache(maxsize=BASE_MODEL_ID_CACHE_SIZE)

    def _client_config(self, base_url: str, api_version: str, verify_ssl: bool | str | None) -> ClientConfig:
        return ClientConfig(
            base_url=base_url,
            api_version=api_version,
            auth_token=lambda: (self.config.token.get_secret_value(), 0),
            auth_header=AUTHORIZATION_HEADER,
            auth_token_mode="Bearer",
            extra_headers={"Content-Type": "application/json"},
            verify=verify_ssl,
            # Omni is rate limited (60 req/min by default), so a 429 should be
            # retried with back-off rather than dropped. Retry transient 5xx too;
            # nothing is treated as a hard "skip" limit.
            retry_codes=[429, 500, 502, 503],
            limit_codes=[],
        )

    def close(self) -> None:
        """Close the underlying HTTP sessions, if the REST clients expose one."""
        for client in (self.client, self.scim_client):
            close_fn = getattr(client, "close", None)
            if callable(close_fn):
                close_fn()

    # -- pagination ---------------------------------------------------------

    def _paginate(self, path: str, response_cls, params: dict | None = None) -> Iterable:
        """Yield records across all pages using cursor pagination."""
        data = {"pageSize": PAGE_SIZE, **(params or {})}
        while True:
            payload = self.client.get(path, data=data)
            if payload is None:
                break
            result = response_cls.model_validate(payload)
            yield from result.records or []
            page_info = result.pageInfo
            if not (page_info and page_info.hasNextPage and page_info.nextCursor):
                break
            data = {**data, "cursor": page_info.nextCursor}

    # -- test connection ----------------------------------------------------

    def test_access(self) -> None:
        """Lightweight call used by the CheckAccess test-connection step.

        Validates the response so a wrong host/token fails the step instead of
        silently returning nothing.
        """
        ModelsResponse.model_validate(self.client.get("/models", data={"pageSize": 1}))

    def test_get_documents(self) -> None:
        """Used by the GetDashboards test-connection step."""
        DocumentsResponse.model_validate(self.client.get("/documents", data={"pageSize": 1}))

    # -- models & topics ----------------------------------------------------

    def get_models(self) -> list[OmniModel]:
        """List the shared semantic-layer models in the instance.

        The Omni API's ``modelKind`` query param is single-valued, so we issue one
        paginated request per semantic model kind rather than joining the set into
        an invalid CSV value (which the API does not accept for this param). A
        failure for one kind (timeout, invalid extension response) does not
        discard models already fetched for another kind -- the failed kind is
        reported and skipped. A duplicate model returned when a server ignores
        the ``modelKind`` filter is de-duped by id so topics are not indexed
        twice and dashboard lineage is not dropped as ambiguous.

        A per-kind failure is surfaced via ``self.models_listing_failed`` so the
        source can mark ``datamodel_listing`` failed and skip stale data-model
        deletion (a partial seen-set would otherwise soft-delete previously
        ingested extension models that still exist on the server).
        """
        # Keep the server-side param and the client-side guard in sync by deriving
        # both from SEMANTIC_MODEL_KINDS.
        requested_kinds = sorted(SEMANTIC_MODEL_KINDS)
        models: list[OmniModel] = []
        # Reset on every call so a retry that succeeds does not stay "failed".
        self.models_listing_failed = False
        for kind in requested_kinds:
            try:
                models.extend(self._paginate("/models", ModelsResponse, params={"modelKind": kind}))
            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.error("Error fetching Omni models of kind %s: %s", kind, exc)
                self.models_listing_failed = True
        # If a server ignores the ``modelKind`` filter, the same model can come
        # back for more than one request. Indexing the same model twice in
        # ``prepare()`` would fetch its YAML twice and trip
        # ``_exact_name_match()`` to flag every tile as ambiguous, dropping all
        # dashboard lineage -- so de-dupe by id, keeping the first occurrence.
        seen_ids: set[str] = set()
        deduped: list[OmniModel] = []
        for model in models:
            if model.id in seen_ids:
                continue
            seen_ids.add(model.id)
            deduped.append(model)
        if len(deduped) != len(models):
            logger.debug(
                "Dropped %d duplicate model(s) returned for multiple modelKind requests",
                len(models) - len(deduped),
            )
        semantic_models = [model for model in deduped if model.modelKind in SEMANTIC_MODEL_KINDS]
        if len(semantic_models) != len(deduped):
            logger.debug(
                "Filtered %d non-semantic models client-side (server did not honor modelKind of %s)",
                len(deduped) - len(semantic_models),
                ", ".join(requested_kinds),
            )
        return semantic_models

    def get_model(self, model_id: str) -> OmniModel | None:
        """Fetch a single model by id (any kind, including WORKBOOK).

        Uses the documented list-models route (``GET /models?modelId=<id>``)
        rather than ``GET /models/{id}``, which is absent from Omni's published
        OpenAPI spec (only ``PATCH``/``DELETE`` are exposed there). ``baseModelId``
        is read from the returned record.
        """
        try:
            records = list(self._paginate("/models", ModelsResponse, params={"modelId": model_id}))
            return records[0] if records else None
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning("Error fetching model %s: %s", model_id, exc)
            return None

    def resolve_base_model_id(self, model_id: str) -> str | None:
        """Resolve a (possibly workbook) model id to its base semantic-model id.

        A tile's ``query.modelId`` can be a WORKBOOK id, while the ingested
        topics carry their SHARED/SHARED_EXTENSION model id. A workbook model's
        ``baseModelId`` names the semantic model it extends, so we resolve
        through it before the topic filter. Returns the resolved id, or ``None``
        when the model can't be fetched (a failed lookup never returns the input
        workbook id -- that would match no indexed topic and drop lineage; the
        source's ``_tile_topics`` leaves the edge unresolved instead of falling
        back to a global match that could attach lineage to the wrong model).
        Failed lookups are cached as ``None`` so a repeated workbook id is not
        refetched against the rate limit.
        """
        if model_id in self._base_model_id_cache:
            return self._base_model_id_cache[model_id]
        resolved: str | None = None
        model = self.get_model(model_id)
        if model:
            if model.modelKind in SEMANTIC_MODEL_KINDS:
                resolved = model.id
            elif model.baseModelId:
                resolved = model.baseModelId
        self._base_model_id_cache[model_id] = resolved
        return resolved

    def get_model_topics(self, model: OmniModel) -> list[OmniTopic]:
        """
        Resolve a model's topics from its YAML definition.

        One ``/models/{id}/yaml`` call returns every view + topic for the model,
        which keeps us well within the API rate limit.

        A failed YAML read is surfaced via ``self.models_listing_failed`` so the
        source marks ``datamodel_listing`` failed/incomplete -- otherwise the
        empty seen-set this produces would be sent as authoritative and the
        server would soft-delete every previously ingested data model.
        """
        try:
            payload = cast(
                "dict | None",
                self.client.get(f"/models/{model.id}/yaml", data={"fullyResolved": "true"}),
            )
            files = (payload or {}).get("files") or {}
            skipped: list[str] = []
            topics = self._parse_model_yaml(model, files, skipped=skipped)
            if skipped:
                # An unreadable ``.view``/``.topic`` file leaves the seen-set
                # partial: a missing view/topic is not the same as a model with
                # no topics. Surface it so the source skips stale data-model
                # deletion and does not confirm an empty seen-set as
                # authoritative (mirroring a per-kind listing or YAML-read
                # failure).
                logger.warning(
                    "Skipped %d unreadable YAML file(s) in model %s; marking listing incomplete",
                    len(skipped),
                    model.id,
                )
                self.models_listing_failed = True
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning("Error fetching topics for model %s: %s", model.id, exc)
            # The model was listed but its topics could not be read, so the
            # seen-set is partial. Mirrors a per-kind listing failure: the source
            # reads this to skip stale data-model deletion and to leave the
            # listing unconfirmed (an empty run must not soft-delete saved models).
            self.models_listing_failed = True
            return []
        else:
            return topics

    @staticmethod
    def _first(mapping: dict, keys) -> str | None:
        for key in keys:
            if mapping.get(key):
                return str(mapping[key])
        return None

    @classmethod
    def extract_schema(cls, content: dict) -> str | None:
        """Resolve the warehouse schema for a view (``schema`` key or ``schema.table``)."""
        schema = cls._first(content, _SCHEMA_KEYS)
        table = cls._first(content, _TABLE_KEYS)
        if not schema and table and "." in table:
            schema = table.rpartition(".")[0]
        return schema

    @classmethod
    def extract_table(cls, content: dict) -> str | None:
        """Resolve the warehouse table for a view, stripping any ``schema.`` prefix."""
        table = cls._first(content, _TABLE_KEYS)
        if table and "." in table and not cls._first(content, _SCHEMA_KEYS):
            table = table.rpartition(".")[-1]
        return table

    @classmethod
    def _extract_fields(cls, content: dict) -> list[OmniField]:
        fields: list[OmniField] = []
        for kind, field_type in (("dimensions", "dimension"), ("measures", "measure")):
            for field_name, raw_field in (content.get(kind) or {}).items():
                field_def = raw_field or {}
                fields.append(
                    OmniField(
                        name=field_name,
                        label=field_def.get("label"),
                        data_type=field_def.get("type") or field_def.get("data_type"),
                        field_type=field_type,
                        description=field_def.get("description"),
                    )
                )
        return fields

    @classmethod
    def _parse_view(cls, content: dict) -> dict:
        """Extract label, schema, table and fields from a view definition."""
        return {
            "label": content.get("label"),
            "schema": cls.extract_schema(content),
            "table": cls.extract_table(content),
            "fields": cls._extract_fields(content),
        }

    @staticmethod
    def _semantic_view_parts(topic_def: dict) -> list[str | None]:
        """Split a topic's ``semantic_view`` (``DB.SCHEMA.NAME``) into database, schema and name."""
        parts = [part or None for part in fqn.split_raw_name(str(topic_def.get("semantic_view") or ""))[-3:]]
        return [None] * (3 - len(parts)) + parts

    @classmethod
    def _inline_views(cls, topic_name: str, topic_def: dict) -> list[tuple[str, dict]]:
        """Parse the view definitions a topic carries in its ``views`` map."""
        views = topic_def.get("views") or {}
        if not isinstance(views, dict):
            logger.warning("Ignoring views of topic %s: expected a mapping", topic_name)
            return []
        parsed = []
        for view_name, view_def in views.items():
            try:
                view = cls._parse_view(view_def)
            except Exception as exc:  # pylint: disable=broad-except
                logger.warning("Ignoring malformed view %s of topic %s: %s", view_name, topic_name, exc)
                continue
            if all(isinstance(view[key], (str, type(None))) for key in ("label", "schema", "table")):
                parsed.append((str(view_name), view))
            else:
                logger.warning(
                    "Ignoring view %s of topic %s: label, schema or table is not text", view_name, topic_name
                )
        return parsed

    @staticmethod
    def _new_views(inline_views: list[tuple[str, dict]], view_lookup: dict, leaf_seen: set) -> list[tuple[str, dict]]:
        """The inline views that define a table no ``.view`` file already defines."""
        new_views = []
        for name, inline in inline_views:
            # An inline entry without a table only overrides fields of an existing view.
            if not inline["table"]:
                continue
            standalone = view_lookup.get(canonical_ref(name))
            if standalone is not None:
                references = standalone.setdefault("references", [])
                if name not in references:
                    references.append(name)
            elif canonical_ref(name) not in leaf_seen:
                new_views.append((name, inline))
        return new_views

    @classmethod
    def _parse_model_yaml(cls, model: OmniModel, files: dict, skipped: list | None = None) -> list[OmniTopic]:
        """
        Build normalized data models from the model's YAML files.

        Each ``.view`` file, and each inline view with a table of its own, -> a data
        model backed by a physical warehouse table. Each ``.topic`` file -> a curated
        data model over its base view, or over its ``semantic_view`` when it has one.

        ``skipped`` (when given) collects the filenames that could not be parsed so
        the caller can flag the listing partial -- a dropped ``.view``/``.topic``
        means the seen-set is not authoritative and stale data-model deletion must
        be skipped.
        """
        # ``view_lookup`` maps every reference form (full path, dotted-qualified and
        # the bare leaf when unambiguous) to a parsed view, so a schema-qualified
        # ``base_view`` resolves to the right physical view. ``view_records`` keeps
        # one entry per view file for the "one data model per view" pass.
        view_lookup: dict = {}
        view_records: list = []
        leaf_seen: set = set()
        topic_defs: dict = {}
        for filename, raw in files.items():
            try:
                content = yaml.safe_load(raw) if isinstance(raw, str) else (raw or {})
            except Exception as exc:  # pylint: disable=broad-except
                logger.warning("Skipping unparsable YAML file %s: %s", filename, exc)
                if skipped is not None:
                    skipped.append(filename)
                continue
            if not isinstance(content, dict):
                continue
            base = filename.split("/")[-1]
            if filename.endswith(".view"):
                full = filename[: -len(".view")]
                leaf = base[: -len(".view")]
                parsed = cls._parse_view(content)
                view_records.append((leaf, parsed))
                # Keys are canonicalized so a reference resolves regardless of the
                # separator or the casing the model YAML path happens to use. The
                # qualified key is unique; the bare leaf is only keyed while
                # unambiguous. If two view files share a leaf, drop the bare key so
                # a bare reference misses (skipping lineage) instead of resolving to
                # the wrong physical view.
                leaf_key = canonical_ref(leaf)
                view_lookup[canonical_ref(full)] = parsed
                if leaf_key in leaf_seen:
                    view_lookup.pop(leaf_key, None)
                    logger.debug(
                        "View leaf %r is ambiguous in model %s; a qualified reference is required",
                        leaf,
                        model.id,
                    )
                else:
                    leaf_seen.add(leaf_key)
                    view_lookup.setdefault(leaf_key, parsed)
            elif filename.endswith(".topic"):
                topic_defs[base[: -len(".topic")]] = content

        topics: list[OmniTopic] = []
        # Names must be unique within a model: a curated topic frequently shares its
        # name with its base view, and they would otherwise collide on the same data
        # model FQN. Topics take precedence (they carry the curated label/joins).
        seen_names: set = set()
        # Each curated topic with the view it reads, by topic name.
        curated: dict[str, tuple[OmniTopic, dict]] = {}

        # Curated topics: resolve their base view to a physical table.
        for topic_name, topic_def in topic_defs.items():
            if topic_name in seen_names:
                continue
            seen_names.add(topic_name)
            base_view = cls._first(topic_def, _BASE_VIEW_KEYS) or topic_name
            # We never strip a qualifier down to a bare leaf, so a qualified
            # reference cannot bind to an unrelated view -- it is left unresolved
            # instead.
            view = view_lookup.get(canonical_ref(base_view)) or {}
            inline_views = cls._inline_views(topic_name, topic_def)
            view_records.extend(cls._new_views(inline_views, view_lookup, leaf_seen))
            database, schema, table = cls._semantic_view_parts(topic_def)
            if table:
                fields = [
                    field.model_copy(update={"name": f"{name}.{field.name}"})
                    for name, inline in inline_views
                    for field in inline["fields"]
                ]
                view = {"schema": schema, "table": table, "fields": fields}
            topic = OmniTopic(
                model_id=model.id,
                model_name=model.name,
                name=topic_name,
                label=topic_def.get("label"),
                description=topic_def.get("description"),
                base_view=base_view,
                base_database=database,
                base_schema=view.get("schema"),
                base_table=view.get("table"),
                fields=view.get("fields") or [],
            )
            topics.append(topic)
            curated[topic_name] = (topic, view)
        # Views: one data model per physical table, with its columns. Skip any whose
        # name was already taken by a topic (or another view).
        for view_name, view in view_records:
            if view_name in seen_names:
                topic, topic_view = curated.get(view_name, (None, None))
                # A curated topic that reads this view answers to the inline names the view replaced.
                if topic is not None and topic_view is view:
                    topic.aliases.extend(view.get("references") or [])
                logger.debug(
                    "Skipping view %r: name already used by a topic/view in model %s",
                    view_name,
                    model.id,
                )
                continue
            seen_names.add(view_name)
            topics.append(
                OmniTopic(
                    model_id=model.id,
                    model_name=model.name,
                    name=view_name,
                    label=view.get("label"),
                    aliases=view.get("references") or [],
                    base_view=view_name,
                    base_schema=view.get("schema"),
                    base_table=view.get("table"),
                    fields=view.get("fields") or [],
                )
            )
        return topics

    # -- users --------------------------------------------------------------

    def get_users(self) -> list[OmniUser]:
        """List the instance's users over SCIM, following its index pagination."""
        users: list[OmniUser] = []
        start_index = 1
        try:
            while True:
                payload = self.scim_client.get("/Users", data={"startIndex": start_index, "count": SCIM_PAGE_SIZE})
                if payload is None:
                    break
                result = UsersResponse.model_validate(payload)
                page = result.Resources or []
                users.extend(page)
                if not page:
                    break
                # ``startIndex`` is the 1-based index of the first result, so advance
                # by what this page actually returned. ``totalResults`` is optional:
                # without it, keep paging while the server hands back full pages.
                start_index += len(page)
                if result.totalResults is not None:
                    if start_index > result.totalResults:
                        break
                elif len(page) < SCIM_PAGE_SIZE:
                    break
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning("Error fetching Omni users: %s", exc)
        return users

    # -- documents / dashboards --------------------------------------------

    def get_documents(self) -> list[OmniDocument]:
        """List all documents (workbooks/dashboards) in the instance."""
        try:
            return list(self._paginate("/documents", DocumentsResponse, params={"include": "labels"}))
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.error("Error fetching Omni documents: %s", exc)
            return []

    def get_dashboard_document(self, document_id: str) -> OmniDashboardDocument:
        """
        Fetch a document's tiles via the document queries endpoint.

        Tiles are built from ``/documents/{id}/queries``: each query is one tile/chart,
        and its ``query`` object carries the table/fields used for lineage.

        Always returns an ``OmniDashboardDocument`` so the dashboard is ingested even
        when its tiles cannot be fetched (e.g. legacy Omni workbooks that return
        ``400 "Workbook needs to be migrated"``) -- the dashboard is created without
        charts rather than being dropped entirely.
        """
        tiles = []
        try:
            payload = cast("dict | None", self.client.get(f"/documents/{document_id}/queries"))
            for query in (payload or {}).get("queries") or []:
                query_obj = query.get("query") or {}
                tiles.append(
                    QueryPresentation(
                        name=query.get("name"),
                        chartType=query.get("chartType"),
                        # ``modelId`` is reported per query; fall back to the
                        # nested query object for servers that nest it. A tile
                        # with no model id is left unresolved-ambiguous rather
                        # than misrouted (see ``_resolve_topic``).
                        modelId=query.get("modelId") or query_obj.get("modelId"),
                        query=OmniQuery(
                            table=query_obj.get("table"),
                            fields=query_obj.get("fields"),
                        ),
                    )
                )
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(
                "Could not fetch tiles for document %s (ingesting dashboard without charts): %s",
                document_id,
                exc,
            )
        return OmniDashboardDocument(identifier=document_id, queryPresentations=tiles)
