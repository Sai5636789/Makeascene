"""Multi-object tracker: Kalman prediction + Hungarian data association.

Feed one frame of 2-D detections at a time; get back stable track ids.
Tracks coast on prediction through missed detections for ``max_age``
frames, then die. Unmatched detections start new tracks. Association
cost is Euclidean distance to the predicted position, gated at
``max_distance`` — pairs beyond the gate never match, even if the
Hungarian solver paired them (it must pair something).
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Dict, List, Sequence, Tuple

from .assignment import hungarian
from .filters import KalmanCV


@dataclass
class Track:
    track_id: int
    filter: KalmanCV
    age: int = 0            # frames since last matched detection
    hits: int = 1           # total matched detections
    history: List[Tuple[float, float]] = field(default_factory=list)

    @property
    def position(self) -> Tuple[float, float]:
        return self.filter.position


class MultiObjectTracker:
    def __init__(self, max_distance: float = 2.0, max_age: int = 5,
                 process_noise: float = 0.1, measurement_noise: float = 0.5):
        self.max_distance = max_distance
        self.max_age = max_age
        self.process_noise = process_noise
        self.measurement_noise = measurement_noise
        self._tracks: Dict[int, Track] = {}
        self._next_id = 1

    @property
    def tracks(self) -> List[Track]:
        return [self._tracks[k] for k in sorted(self._tracks)]

    def update(self, detections: Sequence[Sequence[float]], dt: float = 1.0) -> List[Track]:
        """Advance one frame. Returns live tracks after association."""
        for track in self._tracks.values():
            track.filter.predict(dt)
            track.age += 1

        track_ids = sorted(self._tracks)
        matched_tracks = set()
        matched_detections = set()
        if track_ids and detections:
            cost = [[math.dist(self._tracks[tid].position, det) for det in detections]
                    for tid in track_ids]
            for row, col in hungarian(cost):
                if cost[row][col] <= self.max_distance:
                    track = self._tracks[track_ids[row]]
                    track.filter.update(detections[col])
                    track.age = 0
                    track.hits += 1
                    matched_tracks.add(track_ids[row])
                    matched_detections.add(col)

        for col, det in enumerate(detections):
            if col not in matched_detections:
                track = Track(
                    track_id=self._next_id,
                    filter=KalmanCV(det, process_noise=self.process_noise,
                                    measurement_noise=self.measurement_noise),
                )
                self._tracks[self._next_id] = track
                self._next_id += 1

        dead = [tid for tid, t in self._tracks.items() if t.age > self.max_age]
        for tid in dead:
            del self._tracks[tid]

        for track in self._tracks.values():
            track.history.append(track.position)
        return self.tracks
