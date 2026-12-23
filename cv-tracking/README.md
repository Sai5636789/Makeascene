# SceneMind CV tracking (Python)

Offline multi-object tracking math for point detections, in pure Python
(3.10+, zero required dependencies). It complements the scene platform:
recorded or simulated 2-D detections go in, stable track ids come out.

**Scope, honestly:** there is no ROS node, no camera capture, and no
hardware integration in this module. OpenCV is an optional bridge for
mask/contour centroids when installed; everything else runs without it.

## Pieces

| Module | What |
| --- | --- |
| `scenemind_cv/filters.py` | `KalmanCV` constant-velocity Kalman filter; `EkfRangeBearing` extended Kalman filter for range/bearing sensors |
| `scenemind_cv/assignment.py` | Hungarian (Kuhn–Munkres) assignment, rectangular matrices |
| `scenemind_cv/tracker.py` | `MultiObjectTracker`: Kalman prediction + Hungarian association + distance gating, track birth/death (`max_age` coasting) |
| `scenemind_cv/metrics.py` | **Simplified** single-threshold HOTA (`sqrt(DetA·AssA)`) and IDF1 — see caveat below |
| `scenemind_cv/opencv_adapter.py` | Optional `cv2` contour centroids; pure-Python `mask_centroids` fallback |

## Use

```python
from scenemind_cv import MultiObjectTracker

tracker = MultiObjectTracker(max_distance=2.0, max_age=5)
for detections in frames:            # [(x, y), ...] per frame
    for track in tracker.update(detections, dt=1.0):
        print(track.track_id, track.position)
```

## Evaluation caveat

`simplified_hota` / `simplified_idf1` use one distance threshold and
point matching. Official HOTA sweeps IoU thresholds and IDF1 is defined
over box overlap; use TrackEval for benchmark numbers. These helpers
exist to sanity-check this tracker (identity switches, missed
detections) and are labeled `simplified_*` so the numbers are never
quoted as official scores.

## Tests

```bash
python3 -m unittest discover -s cv-tracking/tests -v
```

Covers Kalman/EKF convergence (including bearing wraparound), Hungarian
optima on square/rectangular matrices, tracker identity/gap/gating
behaviour, metric behaviour on perfect / ID-switch / missing-detection
cases, and the OpenCV-optional path.
