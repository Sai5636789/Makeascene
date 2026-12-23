"""Optional OpenCV bridge: detections from a binary mask / contours.

OpenCV is NOT a dependency of this module. If ``cv2`` is installed,
``contour_centroids`` uses it; otherwise it raises a clear error and the
pure-Python ``mask_centroids`` (connected components over a 0/1 grid)
covers the same job for tests and small masks. No camera capture, no
video files, no hardware — input is an in-memory mask either way.
"""
from __future__ import annotations

from typing import List, Sequence, Tuple

try:  # optional, never required
    import cv2  # type: ignore
except ImportError:  # pragma: no cover - depends on environment
    cv2 = None


def opencv_available() -> bool:
    return cv2 is not None


def contour_centroids(mask) -> List[Tuple[float, float]]:
    """Centroids of external contours in a uint8 binary mask (needs cv2)."""
    if cv2 is None:
        raise RuntimeError(
            "OpenCV is not installed; use mask_centroids() or "
            "`pip install opencv-python-headless`")
    contours, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    centroids = []
    for contour in contours:
        moments = cv2.moments(contour)
        if moments["m00"]:
            centroids.append((moments["m10"] / moments["m00"],
                              moments["m01"] / moments["m00"]))
    return sorted(centroids)


def mask_centroids(mask: Sequence[Sequence[int]]) -> List[Tuple[float, float]]:
    """Pure-Python connected-component centroids of a 0/1 mask.

    4-connectivity flood fill. Returns ``(x, y)`` centroids (column, row),
    sorted by x then y. Fine for small masks; use OpenCV for large ones.
    """
    rows = len(mask)
    cols = len(mask[0]) if rows else 0
    seen = [[False] * cols for _ in range(rows)]
    centroids: List[Tuple[float, float]] = []
    for r in range(rows):
        for c in range(cols):
            if not mask[r][c] or seen[r][c]:
                continue
            stack = [(r, c)]
            seen[r][c] = True
            sum_x = sum_y = count = 0
            while stack:
                y, x = stack.pop()
                sum_x += x
                sum_y += y
                count += 1
                for ny, nx in ((y - 1, x), (y + 1, x), (y, x - 1), (y, x + 1)):
                    if 0 <= ny < rows and 0 <= nx < cols and mask[ny][nx] and not seen[ny][nx]:
                        seen[ny][nx] = True
                        stack.append((ny, nx))
            centroids.append((sum_x / count, sum_y / count))
    return sorted(centroids)
