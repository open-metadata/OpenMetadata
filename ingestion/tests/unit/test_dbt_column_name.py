"""
Tests for the dbt test column name normalization.
The module is loaded by path because it has no dependency on the generated models.
"""

import importlib.util
from pathlib import Path
from types import SimpleNamespace

_MODULE = Path(__file__).parents[2] / "src/metadata/ingestion/source/database/dbt/column_name.py"
_spec = importlib.util.spec_from_file_location("dbt_column_name", _MODULE)
column_name = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(column_name)
get_manifest_column_name = column_name.get_manifest_column_name


def _node(col, kwarg):
    if kwarg:
        return SimpleNamespace(column_name=None, test_metadata=SimpleNamespace(kwargs={"column_name": col}))
    return SimpleNamespace(column_name=col)


def test_sql_expression_is_table_level():
    for kwarg in (False, True):
        assert get_manifest_column_name(_node("CONCAT(order_id, CAST(ordered_at AS STRING))", kwarg)) is None
        assert get_manifest_column_name(_node("(order_id, line_number)", kwarg)) is None
        assert get_manifest_column_name(_node("date || '-' || order_id", kwarg)) is None


def test_backticks_are_removed():
    for kwarg in (False, True):
        assert get_manifest_column_name(_node("`limit`", kwarg)) == "limit"


def test_plain_names_are_unchanged():
    for kwarg in (False, True):
        assert get_manifest_column_name(_node("address.city", kwarg)) == "address.city"
        assert get_manifest_column_name(_node('"Order Id"', kwarg)) == '"Order Id"'
    assert get_manifest_column_name(SimpleNamespace(column_name=None)) is None
    assert get_manifest_column_name(_node("top", False)) == "top"


def test_double_quoted_names_with_expression_chars_are_kept():
    for kwarg in (False, True):
        for name in ('"Revenue (USD)"', '"lat,long"', '"customer\'s id"'):
            assert get_manifest_column_name(_node(name, kwarg)) == name


def test_backtick_quoted_dotted_path_is_stripped_per_segment():
    for kwarg in (False, True):
        assert get_manifest_column_name(_node("`address`.`city`", kwarg)) == "address.city"
