"""Unit tests: python3 -m unittest discover -s cv-tracking/tests -v
(run from the repo root; the path insert below makes the package importable
without installing anything)."""
import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from scenemind_cv import (  # noqa: E402
    EkfRangeBearing,
    KalmanCV,
    MultiObjectTracker,
    hungarian,
    mask_centroids,
    opencv_available,
    simplified_hota,
    simplified_idf1,
    total_cost,
)
from scenemind_cv.opencv_adapter import contour_centroids  # noqa: E402


class KalmanTest(unittest.TestCase):
    def test_tracks_constant_velocity_target(self):
        kf = KalmanCV((0.0, 0.0), measurement_noise=0.01)
        for t in range(1, 21):
            kf.predict(1.0)
            kf.update((float(t), 2.0 * t))  # velocity (1, 2)
        self.assertAlmostEqual(kf.position[0], 20.0, delta=0.5)
        self.assertAlmostEqual(kf.position[1], 40.0, delta=0.5)
        self.assertAlmostEqual(kf.velocity[0], 1.0, delta=0.2)
        self.assertAlmostEqual(kf.velocity[1], 2.0, delta=0.2)

    def test_prediction_coasts_through_missing_frames(self):
        kf = KalmanCV((0.0, 0.0), velocity=(1.0, 0.0))
        kf.predict(3.0)
        self.assertAlmostEqual(kf.position[0], 3.0)


class EkfTest(unittest.TestCase):
    def test_range_bearing_updates_converge(self):
        ekf = EkfRangeBearing((5.0, 5.0), velocity=(0.5, 0.0),
                              range_noise=0.001, bearing_noise=0.0001)
        for t in range(1, 31):
            ekf.predict(1.0)
            true = (5.0 + 0.5 * t, 5.0)
            ekf.update((math.hypot(*true), math.atan2(true[1], true[0])))
        self.assertAlmostEqual(ekf.position[0], 20.0, delta=0.5)
        self.assertAlmostEqual(ekf.position[1], 5.0, delta=0.5)

    def test_bearing_wraparound_does_not_diverge(self):
        # Target crosses the negative x-axis: bearing jumps +pi -> -pi.
        ekf = EkfRangeBearing((-5.0, 0.5), velocity=(0.0, -0.2),
                              range_noise=0.001, bearing_noise=0.0001)
        for t in range(1, 11):
            ekf.predict(1.0)
            true = (-5.0, 0.5 - 0.2 * t)
            ekf.update((math.hypot(*true), math.atan2(true[1], true[0])))
        self.assertAlmostEqual(ekf.position[1], -1.5, delta=0.5)


class HungarianTest(unittest.TestCase):
    def test_known_optimum(self):
        cost = [[4, 1, 3], [2, 0, 5], [3, 2, 2]]
        pairs = hungarian(cost)
        self.assertEqual(total_cost(cost, pairs), 5)  # (0,1)+(1,0)+(2,2)
        self.assertEqual(sorted(c for _, c in pairs), [0, 1, 2])

    def test_rectangular_more_columns(self):
        pairs = hungarian([[10, 1, 10], [10, 10, 1]])
        self.assertEqual(pairs, [(0, 1), (1, 2)])

    def test_rectangular_more_rows(self):
        pairs = hungarian([[1, 10], [10, 1], [5, 5]])
        self.assertEqual(pairs, [(0, 0), (1, 1)])

    def test_empty(self):
        self.assertEqual(hungarian([]), [])


class TrackerTest(unittest.TestCase):
    def test_two_objects_keep_identities(self):
        tracker = MultiObjectTracker(max_distance=2.0)
        ids = None
        for t in range(10):
            tracks = tracker.update([(float(t), 0.0), (float(t), 10.0)])
            ids = {round(tr.position[1]): tr.track_id for tr in tracks}
        self.assertEqual(len(ids), 2)
        self.assertNotEqual(ids[0], ids[10])

    def test_track_survives_gap_then_dies(self):
        tracker = MultiObjectTracker(max_distance=2.0, max_age=2)
        tracker.update([(0.0, 0.0)])
        first_id = tracker.tracks[0].track_id
        tracker.update([])               # missed frame 1
        tracks = tracker.update([(0.2, 0.0)])
        self.assertEqual(tracks[0].track_id, first_id)
        for _ in range(4):               # exceed max_age
            tracker.update([])
        self.assertEqual(tracker.tracks, [])

    def test_far_detection_starts_new_track_not_teleport(self):
        tracker = MultiObjectTracker(max_distance=1.0, max_age=5)
        tracker.update([(0.0, 0.0)])
        tracks = tracker.update([(50.0, 50.0)])
        self.assertEqual(len(tracks), 2)


class MetricsTest(unittest.TestCase):
    def setUp(self):
        self.gt = {1: [(float(t), 0.0) for t in range(10)],
                   2: [(float(t), 10.0) for t in range(10)]}

    def test_perfect_prediction_scores_one(self):
        pred = {7: list(self.gt[1]), 9: list(self.gt[2])}
        self.assertAlmostEqual(simplified_hota(self.gt, pred)["hota"], 1.0)
        self.assertAlmostEqual(simplified_idf1(self.gt, pred)["idf1"], 1.0)

    def test_id_switch_hurts_association_and_idf1(self):
        # One predicted id covers gt 1 for 5 frames, then gt 2.
        pred = {7: [(float(t), 0.0) if t < 5 else (float(t), 10.0) for t in range(10)]}
        hota = simplified_hota(self.gt, pred)
        idf1 = simplified_idf1(self.gt, pred)
        self.assertLess(hota["ass_a"], 1.0)
        self.assertLess(idf1["idf1"], 0.6)

    def test_missing_detections_hurt_detection(self):
        pred = {7: list(self.gt[1])}  # gt 2 never predicted
        hota = simplified_hota(self.gt, pred)
        self.assertAlmostEqual(hota["det_a"], 10 / 20)
        self.assertEqual(hota["fn"], 10)


class OpenCvAdapterTest(unittest.TestCase):
    def test_mask_centroids_pure_python(self):
        mask = [[0, 1, 1, 0, 0],
                [0, 1, 1, 0, 1],
                [0, 0, 0, 0, 1]]
        centroids = mask_centroids(mask)
        self.assertEqual(len(centroids), 2)
        self.assertAlmostEqual(centroids[0][0], 1.5)
        self.assertAlmostEqual(centroids[1][0], 4.0)

    def test_opencv_is_optional(self):
        if opencv_available():
            self.skipTest("cv2 installed here; absence path not exercised")
        with self.assertRaises(RuntimeError):
            contour_centroids([[0, 1], [1, 0]])


if __name__ == "__main__":
    unittest.main()
