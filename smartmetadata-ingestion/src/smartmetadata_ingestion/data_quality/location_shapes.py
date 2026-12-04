# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Reference shapes for the expected-location validator.

The official ``columnValuesToBeAtExpectedLocation`` validator reads its
reference shapes from the 51 MB GeoJSON of French communes that ships with
the official ingestion package (``metadata/data_quality/data/fr-cities.json``,
pin ``a3012259ca``). This package does not bundle that file: the ingestion
image downloads it once at build time (see Dockerfile.ingest and
Dockerfile.airflow) to ``/usr/local/share/smartmetadata/fr-cities.json``,
so a deployed run never downloads it at runtime. ``SM_LOCATION_SHAPES_PATH``
overrides the path (local runs, tests).

The file is loaded lazily, only when an expected-location case is built
without injected shapes, and parsed at most once per path version (the
workflow process is short-lived; a changed file is picked up by its
mtime/size). Without the file the validator fails closed, as before.
"""

from __future__ import annotations

import functools
import json
import logging
import os
from typing import Any

from smartmetadata_ingestion.errors import WorkflowError

logger = logging.getLogger(__name__)

# Path of the reference dataset inside the ingestion/airflow images
# (downloaded at image build time, sha256-verified; see the Dockerfiles).
DEFAULT_LOCATION_SHAPES_PATH = "/usr/local/share/smartmetadata/fr-cities.json"

# Environment override for the reference dataset path.
LOCATION_SHAPES_ENV_VAR = "SM_LOCATION_SHAPES_PATH"

# A reference shape for the expected-location validator: rings of
# (longitude, latitude) points; the first ring is the outer boundary and
# any later rings are holes. Keyed by reference type ("CITY" or
# "POSTAL_CODE") and then by the casefolded reference value.
LocationRing = tuple[tuple[float, float], ...]
LocationShape = tuple[LocationRing, ...]
LocationShapes = dict[str, dict[str, tuple[LocationShape, ...]]]


def resolve_location_shapes_path() -> str:
    """The reference dataset path: env override, else the image default."""
    override = os.environ.get(LOCATION_SHAPES_ENV_VAR, "").strip()
    return override or DEFAULT_LOCATION_SHAPES_PATH


def _ring(coordinates: Any) -> LocationRing | None:
    """A GeoJSON linear ring as (lon, lat) points, or None if unusable."""
    if not isinstance(coordinates, list) or len(coordinates) < 4:
        return None
    points: list[tuple[float, float]] = []
    for point in coordinates:
        if not isinstance(point, (list, tuple)) or len(point) < 2:
            return None
        try:
            points.append((float(point[0]), float(point[1])))
        except (TypeError, ValueError):
            return None
    return tuple(points)


def _parse_feature(
    feature: Any,
) -> tuple[str, str, tuple[LocationShape, ...]] | None:
    """(city key, postal-code key, shapes) for one feature, or None to skip."""
    if not isinstance(feature, dict):
        return None
    geometry = feature.get("geometry")
    if not isinstance(geometry, dict):
        return None
    geometry_type = geometry.get("type")
    coordinates = geometry.get("coordinates")
    if geometry_type == "Polygon":
        polygons = [coordinates]
    elif geometry_type == "MultiPolygon":
        polygons = coordinates
    else:
        return None
    if not isinstance(polygons, list):
        return None
    shapes: list[LocationShape] = []
    for polygon in polygons:
        if not isinstance(polygon, list) or not polygon:
            return None
        ring = _ring(polygon[0])
        if ring is None:
            return None
        shapes.append((ring,))
    properties = feature.get("properties")
    if not isinstance(properties, dict):
        return None
    city = properties.get("libgeo")
    postal = properties.get("codgeo")
    if city is None or postal is None:
        return None
    city_key = str(city).strip().casefold()
    postal_key = str(postal).strip().casefold()
    if not city_key or not postal_key:
        return None
    return city_key, postal_key, tuple(shapes)


def load_location_shapes(path: str | os.PathLike[str]) -> LocationShapes:
    """Parse a GeoJSON FeatureCollection of reference shapes.

    Mirrors the official ``_get_shapes`` geometry handling: a Polygon
    contributes its outer ring only, a MultiPolygon one shape per polygon
    (outer ring only) — holes are dropped, exactly as the official code
    does (it reads ``coordinates[0]`` only). Features with a null or
    unknown geometry, or without the reference property, are skipped
    (counted in the log). A missing file or unparsable document fails
    closed with a WorkflowError naming the path.
    """
    try:
        with open(path, encoding="utf-8") as handle:
            document = json.load(handle)
    except OSError as exc:
        raise WorkflowError(
            f"cannot read location reference dataset {str(path)!r}: {exc}"
        ) from exc
    except json.JSONDecodeError as exc:
        raise WorkflowError(
            f"location reference dataset {str(path)!r} is not valid JSON: {exc}"
        ) from exc
    if not isinstance(document, dict) or not isinstance(
        document.get("features"), list
    ):
        raise WorkflowError(
            f"location reference dataset {str(path)!r} is not a GeoJSON "
            "FeatureCollection (no 'features' list)"
        )
    collected: dict[str, dict[str, list[LocationShape]]] = {
        "CITY": {},
        "POSTAL_CODE": {},
    }
    skipped = 0
    for feature in document["features"]:
        parsed = _parse_feature(feature)
        if parsed is None:
            skipped += 1
            continue
        city_key, postal_key, feature_shapes = parsed
        collected["CITY"].setdefault(city_key, []).extend(feature_shapes)
        collected["POSTAL_CODE"].setdefault(postal_key, []).extend(feature_shapes)
    if skipped:
        logger.warning(
            "location reference dataset %r: skipped %d unusable features",
            str(path),
            skipped,
        )
    shapes: LocationShapes = {
        ref_type: {key: tuple(value) for key, value in mapping.items()}
        for ref_type, mapping in collected.items()
    }
    logger.info(
        "loaded location reference dataset %r: %d features, %d cities, "
        "%d postal codes",
        str(path),
        len(document["features"]),
        len(shapes["CITY"]),
        len(shapes["POSTAL_CODE"]),
    )
    return shapes


@functools.lru_cache(maxsize=1)
def _load_cached(path: str, mtime_ns: int, size: int) -> LocationShapes:
    return load_location_shapes(path)


def default_location_shapes() -> LocationShapes | None:
    """The packaged reference dataset, or None when it is not present.

    Returns None (instead of raising) when the file is absent, so the
    validator can fail closed with its own message. A present but
    unreadable file raises through ``load_location_shapes``.
    """
    path = resolve_location_shapes_path()
    try:
        stat = os.stat(path)
    except FileNotFoundError:
        logger.debug("location reference dataset not found at %r", path)
        return None
    except OSError as exc:
        raise WorkflowError(
            f"cannot stat location reference dataset {path!r}: {exc}"
        ) from exc
    return _load_cached(path, stat.st_mtime_ns, stat.st_size)
