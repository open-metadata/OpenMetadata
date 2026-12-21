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
Handle Entity Link building and splitting logic.
Filter information has been taken from the
ES indexes definitions
"""

from typing import Any, TypeVar

from antlr4.CommonTokenStream import CommonTokenStream
from antlr4.error.ErrorStrategy import BailErrorStrategy
from antlr4.InputStream import InputStream
from antlr4.tree.Tree import ParseTreeWalker

from metadata.antlr.split_listener import EntityLinkSplitListener
from metadata.generated.antlr.EntityLinkLexer import EntityLinkLexer
from metadata.generated.antlr.EntityLinkParser import EntityLinkParser
from metadata.generated.schema.entity.data.table import Column, Table
from metadata.ingestion.models.custom_basemodel_validation import revert_separators
from metadata.ingestion.models.custom_pydantic import BaseModel
from metadata.utils.constants import ENTITY_REFERENCE_TYPE_MAP
from metadata.utils.dispatch import class_register
from metadata.utils.fqn import split_raw_name, unquote_name

T = TypeVar("T", bound=BaseModel)


class CustomColumnName(BaseModel):
    root: str


class EntityLinkBuildingException(Exception):  # noqa: N818
    """
    Raise for inconsistencies when building the EntityLink
    """


def split(str_: str) -> list[str]:
    """
    Method to handle the splitting logic
    """

    lexer = EntityLinkLexer(InputStream(str_))
    stream = CommonTokenStream(lexer)
    parser = EntityLinkParser(stream)
    parser._errHandler = BailErrorStrategy()  # pylint: disable=protected-access
    tree = parser.entitylink()
    walker = ParseTreeWalker()
    splitter = EntityLinkSplitListener()
    walker.walk(splitter, tree)
    return splitter.split()


def _find_column(columns: list[Column], name: str) -> Column | None:
    """Exact-case name match first, then case-insensitive, mirroring the server's resolution."""
    fallback = None
    folded_name = name.casefold()
    for column in columns or []:
        column_name = column.name.root
        if column_name == name:
            return column
        if fallback is None and column_name.casefold() == folded_name:
            fallback = column
    return fallback


def resolve_column_path(table: Table, column_path: str | None) -> tuple[Column | None, int]:
    """Resolve the column path of a test case entityLink against the table's columns.

    Returns the column and how many child hops the resolution used (0 for a top-level column).
    Mirrors the server's ColumnUtil.resolveColumnByPath: a quoted-aware segment walk over the
    nested children, exact-case matches winning, with a whole-name fallback for legacy links
    that carry a dotted column name unquoted.
    """
    if not column_path:
        return None, 0
    segments = [revert_separators(unquote_name(segment)) for segment in split_raw_name(column_path)]
    columns = table.columns or []
    walked = _find_column(columns, segments[0])
    for segment in segments[1:]:
        next_column = _find_column(walked.children or [], segment) if walked else None
        if next_column is None:
            walked = None
            break
        walked = next_column
    if walked is not None:
        return walked, len(segments) - 1
    return _find_column(columns, revert_separators(unquote_name(column_path))), 0


def get_decoded_column(entity_link: str) -> str:
    """Extract and decode the column name from an entity link or bare column name.

    Reverts reserved entity-link separator tokens without URL-decoding, because
    entity link producers store column names verbatim
    (ADR:2026-11-29-a-test-case-entity-link-carries-its-column-path-verbatim).

    Examples:
        >>> get_decoded_column("<#E::table::rds.dev.dbt_jaffle.orders::columns::total+sales>")
        'total+sales'
        >>> get_decoded_column("<#E::table::rds.dev.dbt_jaffle.orders::columns::first name>")
        'first name'
        >>> get_decoded_column("<#E::table::rds.dev.dbt_jaffle.orders::columns::随机的>")
        '随机的'

    Args:
        entity_link: entity link or bare column name
    """
    raw_column = (
        entity_link.split("::")[-1].removesuffix(">")  # noqa: PLC0207
        if entity_link.startswith("<#E::")
        else entity_link
    )
    return CustomColumnName(root=raw_column).root


def get_table_fqn(entity_link: str) -> str:
    """From an entity link get the table fqn

    Args:
        entity_link: entity link
    """

    return split(entity_link)[1]


def get_table_or_column_fqn(entity_link: str) -> str:
    """From an entity link get the column fqn

    Args:
        entity_link: entity link
    """
    split_entity_link = split(entity_link)
    if len(split_entity_link) == 2:
        return split_entity_link[1]
    if len(split_entity_link) == 4 and split_entity_link[2] == "columns":
        return f"{split_entity_link[1]}.{split_entity_link[3]}"

    raise ValueError(f"Invalid entity link. {split_entity_link} does not look like a table or a column entity link")


def get_column_name_or_none(entity_link: str) -> str | None:
    """It attempts to get a column from an entity link

    Args:
        entity_link: entity link

    Returns:
        The column name or None
    """
    split_entity_link = split(entity_link)
    if len(split_entity_link) == 4 and split_entity_link[2] == "columns":
        return split_entity_link[3]
    return None


get_entity_link_registry = class_register()


def get_entity_link(entity_type: Any, fqn: str, **kwargs) -> str:
    """From table fqn and column name get the entity_link

    Args:
        entity_type: Entity being built
        fqn: Entity fqn
    """

    func = get_entity_link_registry.registry.get(entity_type.__name__)
    if not func:
        return f"<#E::{ENTITY_REFERENCE_TYPE_MAP[entity_type.__name__]}::{fqn}>"

    return func(fqn, **kwargs)


@get_entity_link_registry.add(Table)
def _(fqn: str, column_name: str | None = None) -> str:
    """From table fqn and column name get the entity_link"""

    if column_name:
        entity_link = f"<#E::{ENTITY_REFERENCE_TYPE_MAP[Table.__name__]}::{fqn}::columns::{column_name}>"
    else:
        entity_link = f"<#E::{ENTITY_REFERENCE_TYPE_MAP[Table.__name__]}::{fqn}>"
    return entity_link
