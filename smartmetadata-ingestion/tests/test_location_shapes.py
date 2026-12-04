# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Tests for the expected-location reference dataset loader."""

from __future__ import annotations

import json
from pathlib import Path

import pytest

from smartmetadata_ingestion.data_quality.location_shapes import (
    LOCATION_SHAPES_ENV_VAR,
    default_location_shapes,
    load_location_shapes,
    resolve_location_shapes_path,
)
from smartmetadata_ingestion.errors import WorkflowError

# Square (1,47)-(3,49) for Paris / 75056; two squares for Lyon / 69123;
# a holed square for Nice / 06088 (the hole is dropped, like the official
# reader); a null geometry and a missing property (both skipped).
_FIXTURE = {
    "type": "FeatureCollection",
    "features": [
        {
            "type": "Feature",
            "properties": {"libgeo": "Paris", "codgeo": "75056"},
            "geometry": {
                "type": "Polygon",
                "coordinates": [
                    [[1, 47], [3, 47], [3, 49], [1, 49], [1, 47]],
                ],
            },
        },
        {
            "type": "Feature",
            "properties": {"libgeo": "Lyon", "codgeo": "69123"},
            "geometry": {
                "type": "MultiPolygon",
                "coordinates": [
                    [[[10, 47], [12, 47], [12, 49], [10, 49], [10, 47]]],
                    [[[20, 47], [22, 47], [22, 49], [20, 49], [20, 47]]],
                ],
            },
        },
        {
            "type": "Feature",
            "properties": {"libgeo": "Nice", "codgeo": "06088"},
            "geometry": {
                "type": "Polygon",
                "coordinates": [
                    [[1, 47], [3, 47], [3, 49], [1, 49], [1, 47]],
                    [[1.5, 47.5], [2.5, 47.5], [2.5, 48.5], [1.5, 48.5], [1.5, 47.5]],
                ],
            },
        },
        {
            "type": "Feature",
            "properties": {"libgeo": "Nowhere", "codgeo": "00000"},
            "geometry": None,
        },
        {
            "type": "Feature",
            "properties": {"codgeo": "00001"},
            "geometry": {
                "type": "Polygon",
                "coordinates": [
                    [[1, 47], [3, 47], [3, 49], [1, 49], [1, 47]],
                ],
            },
        },
    ],
}


def _write_fixture(tmp_path: Path) -> Path:
    path = tmp_path / "cities.json"
    path.write_text(json.dumps(_FIXTURE), encoding="utf-8")
    return path


def test_load_location_shapes_maps_both_reference_types(tmp_path: Path) -> None:
    shapes = load_location_shapes(_write_fixture(tmp_path))
    paris = shapes["CITY"]["paris"]
    assert len(paris) == 1
    assert paris[0] == (((1.0, 47.0), (3.0, 47.0), (3.0, 49.0), (1.0, 49.0), (1.0, 47.0)),)
    assert shapes["POSTAL_CODE"]["75056"] == paris
    # MultiPolygon: one shape per polygon, same reference keys.
    assert len(shapes["CITY"]["lyon"]) == 2
    assert shapes["POSTAL_CODE"]["69123"] == shapes["CITY"]["lyon"]
    # The hole ring is dropped, exactly as the official reader does.
    assert len(shapes["CITY"]["nice"]) == 1
    assert len(shapes["CITY"]["nice"][0]) == 1
    # Skipped features never land in either map.
    assert "nowhere" not in shapes["CITY"]
    assert "00000" not in shapes["POSTAL_CODE"]
    assert "00001" not in shapes["POSTAL_CODE"]


def test_load_location_shapes_missing_file_raises(tmp_path: Path) -> None:
    with pytest.raises(WorkflowError, match="cannot read"):
        load_location_shapes(tmp_path / "missing.json")


def test_load_location_shapes_bad_json_raises(tmp_path: Path) -> None:
    path = tmp_path / "bad.json"
    path.write_text("not json", encoding="utf-8")
    with pytest.raises(WorkflowError, match="not valid JSON"):
        load_location_shapes(path)


def test_load_location_shapes_wrong_structure_raises(tmp_path: Path) -> None:
    path = tmp_path / "empty.json"
    path.write_text('{"type": "FeatureCollection"}', encoding="utf-8")
    with pytest.raises(WorkflowError, match="FeatureCollection"):
        load_location_shapes(path)


def test_default_location_shapes_missing_returns_none(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setenv(LOCATION_SHAPES_ENV_VAR, str(tmp_path / "missing.json"))
    assert default_location_shapes() is None


def test_default_location_shapes_env_override_loads(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    path = _write_fixture(tmp_path)
    monkeypatch.setenv(LOCATION_SHAPES_ENV_VAR, str(path))
    assert resolve_location_shapes_path() == str(path)
    shapes = default_location_shapes()
    assert shapes is not None
    assert "paris" in shapes["CITY"]


def test_default_location_shapes_uses_default_when_env_unset(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    import smartmetadata_ingestion.data_quality.location_shapes as module

    monkeypatch.delenv(LOCATION_SHAPES_ENV_VAR, raising=False)
    monkeypatch.setattr(
        module, "DEFAULT_LOCATION_SHAPES_PATH", str(_write_fixture(tmp_path))
    )
    assert resolve_location_shapes_path() == str(tmp_path / "cities.json")
    shapes = default_location_shapes()
    assert shapes is not None
    assert "paris" in shapes["CITY"]
