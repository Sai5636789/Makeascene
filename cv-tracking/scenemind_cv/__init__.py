"""SceneMind CV tracking: Kalman/EKF + Hungarian multi-object tracking.

Pure Python, zero required dependencies (OpenCV optional). Offline
tracking math over point detections — no ROS, no camera/hardware layer.
Evaluation helpers are simplified single-threshold HOTA/IDF1; see
``metrics`` for the caveat before quoting any number.
"""
from .assignment import hungarian, total_cost
from .filters import EkfRangeBearing, KalmanCV
from .metrics import simplified_hota, simplified_idf1
from .opencv_adapter import contour_centroids, mask_centroids, opencv_available
from .tracker import MultiObjectTracker, Track

__all__ = [
    "EkfRangeBearing",
    "KalmanCV",
    "MultiObjectTracker",
    "Track",
    "contour_centroids",
    "hungarian",
    "mask_centroids",
    "opencv_available",
    "simplified_hota",
    "simplified_idf1",
    "total_cost",
]
