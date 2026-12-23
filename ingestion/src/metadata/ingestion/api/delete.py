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
Delete methods
"""

import traceback
from collections.abc import Iterable
from dataclasses import dataclass

from metadata.config.settings import ingestion_settings
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.ometa.ometa_api import OpenMetadata, T
from metadata.utils.fqn import quote_name
from metadata.utils.logger import utils_logger

logger = utils_logger()

SERVICE_SCOPE_KEY = "service"


@dataclass
class SourceListing:
    """
    What a connector listed for one entity type in this run.

    An empty seen-set is ambiguous: the source may hold nothing, or its listing may have failed and
    come back empty, so the server deletes nothing for it. A connector that can tell the two apart
    marks the listing complete once every fetch behind it succeeded, and failed when any did not.
    A failed listing deletes nothing, empty or not: the fetch that failed left live entities out of
    the seen-set, and the server deletes whatever a non-empty seen-set leaves out.
    See ADR:2026-10-30-an-empty-seen-set-deletes-the-scope-only-when-the-connector-confirms-its-listing.
    """

    listed: int = 0
    filtered: int = 0
    is_complete: bool = False
    has_failed: bool = False

    def count_listed(self) -> None:
        self.listed += 1

    def count_filtered(self) -> None:
        self.filtered += 1

    def mark_complete(self) -> None:
        self.is_complete = True

    def mark_failed(self) -> None:
        self.has_failed = True

    @property
    def confirms_nothing_to_ingest(self) -> bool:
        return self.is_complete and not self.has_failed and self.filtered == self.listed


def _default_dispatch_async() -> bool:
    return ingestion_settings.delete_async


def _scope_params_as_fqn(params: dict[str, str] | None) -> dict[str, str] | None:
    """
    Return ``params`` with the service scope expressed as an FQN instead of a raw name.

    ``deleteStale`` resolves the scope against the stored FQN, which for a service is its quoted
    name - so a service whose name needs quoting (in practice, one containing a dot) never
    resolves and nothing is ever deleted. The legacy fallback still needs the raw name, since
    ``?service=`` matches a service by name, so the original dict is left untouched.

    Only the service scope is converted: every other scope key already arrives as a full FQN, and
    quoting a multi-part FQN would break it. Quoting is idempotent, so a caller that already
    passes an FQN is unaffected. Key order is preserved because the scope is read from the first
    entry.
    """
    if not params or SERVICE_SCOPE_KEY not in params:
        return params
    service = params[SERVICE_SCOPE_KEY]
    try:
        return {**params, SERVICE_SCOPE_KEY: quote_name(service)}
    except ValueError:
        logger.warning("Cannot build the FQN of service '%s'; sending the delete scope unchanged", service)
        return params


def delete_entity_from_source(
    metadata: OpenMetadata,
    entity_type: type[T],
    entity_source_state: set[str],
    recursive: bool = True,
    params: dict[str, str] | None = None,
    dispatch_async: bool | None = None,
    source_listing: SourceListing | None = None,
) -> Iterable[Either[DeleteEntity]]:
    """
    Soft-delete the entities of ``entity_type`` within ``params`` scope that were not seen in
    this run. The server owns the detection: the connector sends the set of FQNs it produced
    (``entity_source_state``) and the server soft-deletes the in-scope entities not in that set.
    An empty ``entity_source_state`` deletes nothing unless ``source_listing`` confirms there was
    nothing to ingest, and a ``source_listing`` marked failed deletes nothing at all.

    Whether stale deletion runs at all is decided by the caller (the ``markDeleted*`` source
    config gate); this function only performs it.

    Falls back to the legacy client-side paginate-and-diff against older servers that do not
    expose the ``deleteStale`` endpoint.

    :param metadata: OMeta client
    :param entity_type: Pydantic Entity model
    :param entity_source_state: FQNs of the entities produced by the connector this run
    :param recursive: When True, the soft-delete cascades to child entities
    :param params: single-key scope dict, e.g. {"database": fqn} / {"databaseSchema": fqn}. A
        {"service": name} scope may be passed as the raw service name; it is converted to the
        service FQN for the server call — see :func:`_scope_params_as_fqn`.
    :param dispatch_async: For the legacy fallback path, route the sink delete through the
        server-side async endpoint (returns 202 + jobId, runs cascade on the server's
        executor) so ingestion does not block on large hierarchies — see issue #4003. The
        server-side deleteStale path ignores this flag; it deletes within the request.
    :param source_listing: What the connector listed for ``entity_type`` this run, see
        :class:`SourceListing`.
    """
    if source_listing is not None and source_listing.has_failed:
        # Reported as a failure, not a log line: a fetch that keeps failing would otherwise stop
        # stale deletion for the whole service on every run while each run reports success
        yield Either(  # pyright: ignore[reportCallIssue]
            left=StackTraceError(
                name="Delete Entity",
                error=(
                    f"Not marking any {entity_type.__name__} in {_describe_scope(params)} as deleted:"
                    " the source could not list all of them in this run"
                ),
            )
        )
        return
    use_async = dispatch_async if dispatch_async is not None else _default_dispatch_async()
    allow_empty_seen = source_listing is not None and source_listing.confirms_nothing_to_ingest
    if allow_empty_seen and not entity_source_state:
        logger.info(
            "The source confirmed there is no %s to ingest; marking every one in scope as deleted",
            entity_type.__name__,
        )
    # Flush the sink buffer so the scope entity and the entities seen this run are committed
    # before the server resolves the scope and computes what is stale.
    barrier = Barrier(reason=f"flush_before_delete_stale:{entity_type.__name__}")
    yield Either(right=barrier)  # pyright: ignore[reportCallIssue]
    try:
        result = metadata.delete_stale_entities(
            entity=entity_type,
            scope_params=_scope_params_as_fqn(params),
            live_fqns=entity_source_state,
            recursive=recursive,
            allow_empty_seen=allow_empty_seen,
        )
        if result is not None:
            # The server soft-deleted the stale entities; nothing to push through the sink.
            return
        # Older server without the deleteStale endpoint: fall back to client-side detection.
        yield from _delete_stale_entities_legacy(
            metadata,
            entity_type,
            entity_source_state,
            recursive,
            params,
            use_async,
        )
    except Exception as exc:
        yield Either(  # pyright: ignore[reportCallIssue]
            left=StackTraceError(
                name="Delete Entity",
                error=f"Error deleting stale {entity_type.__name__} in {_describe_scope(params)}: {exc}",
                stackTrace=traceback.format_exc(),
            )
        )


def _describe_scope(params: dict[str, str] | None) -> str:
    """``databaseSchema [svc.db.sch]``: the scope of a stale deletion, for its error message."""
    return ", ".join(f"{scope_type} [{scope_fqn}]" for scope_type, scope_fqn in (params or {}).items()) or "no scope"


def _delete_stale_entities_legacy(
    metadata: OpenMetadata,
    entity_type: type[T],
    entity_source_state: set[str],
    recursive: bool,
    params: dict[str, str] | None,
    dispatch_async: bool,
) -> Iterable[Either[DeleteEntity]]:
    """Legacy client-side stale detection: paginate the scope and diff FQNs locally."""
    entity_state = metadata.list_all_entities(entity=entity_type, params=params)
    for entity in entity_state:
        if str(entity.fullyQualifiedName.root) not in entity_source_state:
            yield Either(
                left=None,
                right=DeleteEntity(
                    entity=entity,
                    recursive=recursive,
                    dispatch_async=dispatch_async,
                ),
            )


def delete_entity_by_name(
    metadata: OpenMetadata,
    entity_type: type[T],
    entity_names: list[str],
    recursive: bool = True,
    dispatch_async: bool | None = None,
) -> Iterable[Either[DeleteEntity]]:
    """
    Method to delete the entities contained on a given list
    :param metadata: OMeta client
    :param entity_type: Pydantic Entity model
    :param entity_names: List of FullyQualifiedNames of the entities to be deleted
    :param recursive: When True, the delete cascades to child entities
    :param dispatch_async: see :func:`delete_entity_from_source`
    """
    use_async = dispatch_async if dispatch_async is not None else _default_dispatch_async()
    try:
        for entity_name in entity_names:
            entity = metadata.get_by_name(entity=entity_type, fqn=entity_name)
            if entity:
                yield Either(
                    left=None,
                    right=DeleteEntity(
                        entity=entity,
                        recursive=recursive,
                        dispatch_async=use_async,
                    ),
                )
    except Exception as exc:
        yield Either(  # pyright: ignore[reportCallIssue]
            left=StackTraceError(
                name="Delete Entity",
                error=f"Error deleting {entity_type.__name__}: {exc}",
                stackTrace=traceback.format_exc(),
            )
        )
