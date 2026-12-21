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
#  pylint: disable=protected-access

"""
Postgres SQLAlchemy util methods
"""

import re
import traceback

from packaging import version
from sqlalchemy import sql, text, util
from sqlalchemy.dialects.postgresql.base import ENUM
from sqlalchemy.engine import reflection
from sqlalchemy.sql import sqltypes

from metadata.ingestion.source.database.postgres.queries import (
    POSTGRES_COL_IDENTITY,
    POSTGRES_FETCH_FK,
    POSTGRES_GET_SCHEMA_NAMES,
    POSTGRES_GET_SERVER_VERSION,
    POSTGRES_SQL_COLUMNS,
    POSTGRES_TABLE_COMMENTS,
    POSTGRES_TABLE_OWNERS,
    POSTGRES_VIEW_DEFINITIONS,
)
from metadata.utils.logger import utils_logger
from metadata.utils.sqlalchemy_utils import (
    get_table_comment_wrapper,
    get_table_owner_wrapper,
    get_view_definition_wrapper,
)

logger = utils_logger()

OLD_POSTGRES_VERSION = "130000"


# pylint: disable=unused-argument,too-many-arguments,invalid-name,too-many-locals
def get_etable_owner(self, connection, table_name=None, schema=None):
    """Return all owners.

    :param schema: Optional, retrieve names from a non-default schema.
        For special quoting, use :class:`.quoted_name`.

    """

    with self._operation_context() as conn:
        return self.dialect.get_table_owner(
            connection=conn,
            query=POSTGRES_TABLE_OWNERS,
            table_name=table_name,
            schema=schema,
        )


@reflection.cache
def get_foreign_keys(self, connection, table_name, schema=None, postgresql_ignore_search_path=False, **kw):
    """
    Args:
        connection (_type_): _description_
        table_name (_type_): _description_
        schema (_type_, optional): _description_. Defaults to None.
        postgresql_ignore_search_path (bool, optional): _description_. Defaults to False.

    Returns:
        _type_: _description_
    """
    preparer = self.identifier_preparer
    table_oid = self.get_table_oid(connection, table_name, schema, info_cache=kw.get("info_cache"))

    # https://www.postgresql.org/docs/9.0/static/sql-createtable.html
    # A quoted identifier may contain dots (e.g. a table named "public.orders"), so the
    # schema/table split must only happen on a dot outside of double quotes.
    FK_REGEX = re.compile(  # noqa: N806
        r'FOREIGN KEY \((.*?)\) REFERENCES (?:("(?:[^"]|"")*"|[^".(]+)\.)?("(?:[^"]|"")*"|[^".(]+)\((.*?)\)'
        r"[\s]?(MATCH (FULL|PARTIAL|SIMPLE)+)?"
        r"[\s]?(ON UPDATE "
        r"(CASCADE|RESTRICT|NO ACTION|SET NULL|SET DEFAULT)+)?"
        r"[\s]?(ON DELETE "
        r"(CASCADE|RESTRICT|NO ACTION|SET NULL|SET DEFAULT)+)?"
        r"[\s]?(DEFERRABLE|NOT DEFERRABLE)?"
        r"[\s]?(INITIALLY (DEFERRED|IMMEDIATE)+)?"
    )

    t = sql.text(POSTGRES_FETCH_FK).columns(
        conname=sqltypes.Unicode, condef=sqltypes.Unicode, con_db_name=sqltypes.Unicode
    )
    c = connection.execute(t, {"table": table_oid})
    fkeys = []
    for conname, condef, conschema, con_db_name in c.fetchall():
        m = re.search(FK_REGEX, condef).groups()

        (
            constrained_columns,
            referred_schema,
            referred_table,
            referred_columns,
            _,
            match,
            _,
            onupdate,
            _,
            ondelete,
            deferrable,
            _,
            initially,
        ) = m

        if deferrable is not None:
            deferrable = deferrable == "DEFERRABLE"
        constrained_columns = tuple(re.split(r"\s*,\s*", constrained_columns))
        constrained_columns = [preparer._unquote_identifier(x) for x in constrained_columns]

        if postgresql_ignore_search_path:
            # when ignoring search path, we use the actual schema
            # provided it isn't the "default" schema
            if conschema != self.default_schema_name:
                referred_schema = conschema
            else:
                referred_schema = schema
        elif referred_schema:
            # referred_schema is the schema that we regexp'ed from
            # pg_get_constraintdef().  If the schema is in the search
            # path, pg_get_constraintdef() will give us None.
            referred_schema = preparer._unquote_identifier(referred_schema)
        elif schema is not None and schema == conschema:
            # If the actual schema matches the schema of the table
            # we're reflecting, then we will use that.
            referred_schema = schema

        referred_table = preparer._unquote_identifier(referred_table)
        referred_columns = tuple(re.split(r"\s*,\s", referred_columns))
        referred_columns = [preparer._unquote_identifier(x) for x in referred_columns]
        options = {
            k: v
            for k, v in [
                ("onupdate", onupdate),
                ("ondelete", ondelete),
                ("initially", initially),
                ("deferrable", deferrable),
                ("match", match),
            ]
            if v is not None and v != "NO ACTION"
        }
        referred_database = con_db_name if con_db_name else ""
        fkey_d = {
            "name": conname,
            "constrained_columns": constrained_columns,
            "referred_schema": referred_schema,
            "referred_table": referred_table,
            "referred_columns": referred_columns,
            "options": options,
            "referred_database": referred_database,
        }
        fkeys.append(fkey_d)
    return fkeys


@reflection.cache
def get_table_owner(self, connection, table_name, schema=None, **kw):
    return get_table_owner_wrapper(
        self,
        connection=connection,
        query=POSTGRES_TABLE_OWNERS,
        table_name=table_name,
        schema=schema,
    )


@reflection.cache
def get_table_comment(self, connection, table_name, schema=None, **kw):
    return get_table_comment_wrapper(
        self,
        connection,
        table_name=table_name,
        schema=schema,
        query=POSTGRES_TABLE_COMMENTS,
    )


@reflection.cache
def get_columns(self, connection, table_name, schema=None, **kw):
    """
    Overriding the dialect method to add raw_data_type in response
    """

    table_oid = self.get_table_oid(connection, table_name, schema, info_cache=kw.get("info_cache"))

    generated = "a.attgenerated as generated" if self.server_version_info >= (12,) else "NULL as generated"
    if self.server_version_info >= (10,):
        # a.attidentity != '' is required or it will reflect also
        # serial columns as identity.
        identity = POSTGRES_COL_IDENTITY
    else:
        identity = "NULL as identity_options"

    sql_col_query = POSTGRES_SQL_COLUMNS.format(
        generated=generated,
        identity=identity,
    )
    sql_col_query = (
        sql.text(sql_col_query)
        .bindparams(sql.bindparam("table_oid", type_=sqltypes.Integer))
        .columns(attname=sqltypes.Unicode, default=sqltypes.Unicode)
    )
    conn = connection.execute(sql_col_query, {"table_oid": table_oid})
    rows = conn.fetchall()

    # dictionary with (name, ) if default search path or (schema, name)
    # as keys
    domains = self._load_domains(connection)

    # dictionary with (name, ) if default search path or (schema, name)
    # as keys
    enums = dict(
        ((rec["name"],), rec) if rec["visible"] else ((rec["schema"], rec["name"]), rec)
        for rec in self._load_enums(connection, schema="*")
    )

    # format columns
    columns = []

    for (
        name,
        format_type,
        default_,
        notnull,
        table_oid,  # noqa: B007
        comment,
        generated,
        identity,
    ) in rows:
        column_info = self._get_column_info(
            name,
            format_type,
            default_,
            notnull,
            domains,
            enums,
            schema,
            comment,
            generated,
            identity,
        )
        column_info["system_data_type"] = format_type
        columns.append(column_info)
    return columns


def _get_numeric_args(charlen):
    if charlen:
        prec, scale = charlen.split(",")
        return (int(prec), int(scale))
    return ()


def _get_interval_args(charlen, attype, kwargs: dict):
    field_match = re.match(r"interval (.+)", attype, re.I)
    if charlen:
        kwargs["precision"] = int(charlen)
    if field_match:
        kwargs["fields"] = field_match.group(1)
    attype = "interval"
    return (), attype, kwargs


def _get_bit_var_args(charlen, kwargs):
    kwargs["varying"] = True
    if charlen:
        return (int(charlen),), kwargs

    return (), kwargs


def get_column_args(charlen: str, args: tuple, kwargs: dict, attype: str) -> tuple[tuple, dict]:
    """
    Method to determine the args and kwargs
    """
    if attype == "numeric":
        args = _get_numeric_args(charlen)
    elif attype == "double precision":
        args = (53,)
    elif attype == "integer":
        args = ()
    elif attype in ("timestamp with time zone", "time with time zone"):
        kwargs["timezone"] = True
        if charlen:
            kwargs["precision"] = int(charlen)
        args = ()
    elif attype in (
        "timestamp without time zone",
        "time without time zone",
        "time",
    ):
        kwargs["timezone"] = False
        if charlen:
            kwargs["precision"] = int(charlen)
        args = ()
    elif attype == "bit varying":
        args, kwargs = _get_bit_var_args(charlen, kwargs)
    elif attype == "geometry":
        args = ()
    elif attype.startswith("interval"):
        args, attype, kwargs = _get_interval_args(charlen, attype, kwargs)
    elif charlen:
        args = (int(charlen),)

    return args, kwargs, attype


def get_column_default(coltype, schema, default, generated):
    """
    Method to determine the default of column
    """
    autoincrement = False
    # If a zero byte or blank string depending on driver (is also absent
    # for older PG versions), then not a generated column. Otherwise, s =
    # stored. (Other values might be added in the future.)
    if generated not in (None, "", b"\x00"):
        computed = {"sqltext": default, "persisted": generated in ("s", b"s")}
        default = None
    else:
        computed = None
    if default is not None:
        match = re.search(r"""(nextval\(')([^']+)('.*$)""", default)
        if match is not None:
            if issubclass(coltype._type_affinity, sqltypes.Integer):
                autoincrement = True
            # the default is related to a Sequence
            sch = schema
            if "." not in match.group(2) and sch is not None:
                # unconditionally quote the schema name.  this could
                # later be enhanced to obey quoting rules /
                # "quote schema"
                default = match.group(1) + (f'"{sch}"') + "." + match.group(2) + match.group(3)
    return default, autoincrement, computed


def _handle_array_type(attype):
    return (
        # strip '[]' from integer[], etc.
        re.sub(r"\[\]$", "", attype),
        attype.endswith("[]"),
    )


# pylint: disable=too-many-statements,too-many-branches
def get_column_info(
    self,
    name,
    format_type,
    default,
    notnull,
    domains,
    enums,
    schema,
    comment,
    generated,
    identity,
):
    """
    Method to return column info
    """

    if format_type is None:
        no_format_type = True
        attype = format_type = "no format_type()"
        is_array = False
    else:
        no_format_type = False

        # strip (*) from character varying(5), timestamp(5)
        # with time zone, geometry(POLYGON), etc.
        attype = re.sub(r"\(.*\)", "", format_type)

        # strip '[]' from integer[], etc. and check if an array
        attype, is_array = _handle_array_type(attype)

    # strip quotes from case sensitive enum or domain names
    enum_or_domain_key = tuple(util.quoted_token_parser(attype))

    nullable = not notnull

    charlen = re.search(r"\(([\d,]+)\)", format_type)
    if charlen:
        charlen = charlen.group(1)
    args = re.search(r"\((.*)\)", format_type)
    if args and args.group(1):
        args = tuple(re.split(r"\s*,\s*", args.group(1)))
    else:
        args = ()
    kwargs = {}

    args, kwargs, attype = get_column_args(charlen, args, kwargs, attype)

    while True:
        # looping here to suit nested domains
        if attype in self.ischema_names:
            coltype = self.ischema_names[attype]
            break
        if enum_or_domain_key in enums:
            enum = enums[enum_or_domain_key]
            coltype = ENUM
            kwargs["name"] = enum["name"]
            if not enum["visible"]:
                kwargs["schema"] = enum["schema"]
            args = tuple(enum["labels"])
            break
        if enum_or_domain_key in domains:
            domain = domains[enum_or_domain_key]
            attype = domain["attype"]
            attype, is_array = _handle_array_type(attype)
            # strip quotes from case sensitive enum or domain names
            enum_or_domain_key = tuple(util.quoted_token_parser(attype))
            # A table can't override a not null on the domain,
            # but can override nullable
            nullable = nullable and domain["nullable"]
            if domain["default"] and not default:
                # It can, however, override the default
                # value, but can't set it to null.
                default = domain["default"]
            continue
        coltype = None
        break

    if coltype:
        coltype = coltype(*args, **kwargs)
        if is_array:
            coltype = self.ischema_names["_array"](coltype)
    elif no_format_type:
        util.warn(f"PostgreSQL format_type() returned NULL for column '{name}'")
        coltype = sqltypes.NULLTYPE
    else:
        util.warn(f"Did not recognize type '{attype}' of column '{name}'")
        coltype = sqltypes.NULLTYPE

    default, autoincrement, computed = get_column_default(
        coltype=coltype, schema=schema, default=default, generated=generated
    )
    column_info = {
        "name": name,
        "type": coltype,
        "nullable": nullable,
        "default": default,
        "autoincrement": autoincrement or identity is not None,
        "comment": comment,
    }
    if computed is not None:
        column_info["computed"] = computed
    if identity is not None:
        column_info["identity"] = identity
    return column_info


@reflection.cache
def get_view_definition(self, connection, table_name, schema=None, **kw):
    return get_view_definition_wrapper(
        self,
        connection,
        table_name=table_name,
        schema=schema,
        query=POSTGRES_VIEW_DEFINITIONS,
    )


def get_postgres_version(engine) -> str | None:
    """
    return the postgres version in major.minor.patch format
    """
    try:
        with engine.connect() as conn:
            results = conn.execute(text(POSTGRES_GET_SERVER_VERSION)).all()
        for res in results:
            version_string = str(res[0])
            return version_string  # noqa: RET504
    except Exception as err:
        logger.warning(f"Unable to fetch the Postgres Version - {err}")
        logger.debug(traceback.format_exc())
    return None


def get_postgres_time_column_name(engine) -> str:
    """
    Return the correct column name for the time column based on postgres version
    """
    # Try to check the column in pg_stat_statements, fallback to version check if fails
    try:
        with engine.connect() as conn:
            result = conn.execute(
                text("SELECT column_name FROM information_schema.columns WHERE table_name = 'pg_stat_statements'")
            )
            columns = {row[0] for row in result}
            if "total_exec_time" in columns:
                return "total_exec_time"
            elif "total_time" in columns:  # noqa: RET505
                return "total_time"
            else:
                logger.warning(
                    "Neither 'total_exec_time' nor 'total_time' found in pg_stat_statements. Defaulting to 'total_exec_time'."
                )
                return "total_exec_time"
    except Exception as ex:
        logger.debug(f"Failed to check columns in pg_stat_statements: {ex}")
        # Fallback to version check
        time_column_name = "total_exec_time"
        postgres_version = get_postgres_version(engine)
        if postgres_version and version.parse(postgres_version) < version.parse(OLD_POSTGRES_VERSION):
            time_column_name = "total_time"
        return time_column_name


@reflection.cache
def get_schema_names(self, connection, **kw):
    result = connection.execute(sql.text(POSTGRES_GET_SCHEMA_NAMES).columns(nspname=sqltypes.Unicode))
    return [name for (name,) in result]


DEFAULT_QUERY_STATEMENT_SOURCE = "pg_stat_statements"
# An optionally schema-qualified identifier. Deliberately narrower than Postgres
# allows - no quoted identifiers - because every documented value fits this shape.
# A bare identifier, or a double-quoted one - Postgres needs quoting for names that are
# case-sensitive or contain spaces, and queryStatementSource is documented as a fully
# qualified relation name, so those have to keep working. A quoted name cannot break out:
# the closing quote must be followed by end-of-string or ".<part>", and "" is an escaped
# quote, so the whole value stays a relation reference.
_RELATION_PART = r'(?:[A-Za-z_][A-Za-z0-9_$]*|"(?:[^"]|"")+")'
# Matched with fullmatch, not match: "$" would also accept a trailing newline.
QUERY_STATEMENT_SOURCE_PATTERN = re.compile(rf"{_RELATION_PART}(?:\.{_RELATION_PART})?")


def validate_query_statement_source(query_statement_source: str | None) -> str:
    """Return a relation name that is safe to interpolate into the query-history SQL.

    queryStatementSource names a relation, so it is interpolated into the FROM
    clause rather than bound as a parameter, and it was previously used verbatim -
    which left the rest of the statement open to being rewritten. Constraining it
    to an identifier keeps the documented custom-view support,
    'my_schema.custom_pg_stat_statements', while leaving no room for that.
    """
    if not query_statement_source:
        return DEFAULT_QUERY_STATEMENT_SOURCE
    if not QUERY_STATEMENT_SOURCE_PATTERN.fullmatch(query_statement_source):
        raise ValueError(
            f"Invalid queryStatementSource [{query_statement_source}]: expected an optionally "
            "schema-qualified identifier, such as 'pg_stat_statements' or "
            "'my_schema.custom_pg_stat_statements'"
        )
    return query_statement_source
