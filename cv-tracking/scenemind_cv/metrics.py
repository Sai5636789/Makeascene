"""Tracking evaluation: SIMPLIFIED HOTA and IDF1. Read the caveat.

These are deliberately simplified, single-threshold versions for sanity
checking this module's own tracker on synthetic/recorded point tracks:

- One distance threshold decides a per-frame match (official HOTA sweeps
  IoU thresholds 0.05..0.95 and averages; IDF1 here uses the same point
  matching instead of box overlap).
- Association quality (AssA) uses the standard HOTA idea — for each true
  positive, how consistently its ground-truth id and predicted id co-occur
  — computed over the whole sequence.
- IDF1 uses the standard global identity assignment (Hungarian, maximize
  identity true positives) and the standard formula.

Do NOT report these numbers as official HOTA/IDF1 benchmark scores; use
TrackEval for that. They are labeled ``simplified_*`` everywhere for
exactly that reason.

Input shape for both: ``{track_id: [(x, y) or None, ...]}`` — one entry
per frame, ``None`` when the object is absent that frame. All sequences
must cover the same number of frames.
"""
from __future__ import annotations

import math
from collections import Counter
from typing import Dict, List, Optional, Sequence, Tuple

from .assignment import hungarian

Point = Optional[Tuple[float, float]]
Tracks = Dict[int, Sequence[Point]]


def _frame_count(gt: Tracks, pred: Tracks) -> int:
    lengths = {len(seq) for seq in list(gt.values()) + list(pred.values())}
    if len(lengths) > 1:
        raise ValueError("all track sequences must span the same number of frames")
    return lengths.pop() if lengths else 0


def _match_frames(gt: Tracks, pred: Tracks, threshold: float):
    """Per-frame Hungarian matching. Returns (matches, tp, fp, fn).

    matches: list of (frame, gt_id, pred_id) true positives.
    """
    frames = _frame_count(gt, pred)
    matches: List[Tuple[int, int, int]] = []
    tp = fp = fn = 0
    for frame in range(frames):
        gt_ids = [tid for tid, seq in gt.items() if seq[frame] is not None]
        pred_ids = [tid for tid, seq in pred.items() if seq[frame] is not None]
        matched_gt, matched_pred = set(), set()
        if gt_ids and pred_ids:
            cost = [[math.dist(gt[g][frame], pred[p][frame]) for p in pred_ids]
                    for g in gt_ids]
            for row, col in hungarian(cost):
                if cost[row][col] <= threshold:
                    matches.append((frame, gt_ids[row], pred_ids[col]))
                    matched_gt.add(gt_ids[row])
                    matched_pred.add(pred_ids[col])
        tp += len(matched_gt)
        fn += len(gt_ids) - len(matched_gt)
        fp += len(pred_ids) - len(matched_pred)
    return matches, tp, fp, fn


def simplified_hota(gt: Tracks, pred: Tracks, threshold: float = 1.0) -> Dict[str, float]:
    """Single-threshold HOTA: sqrt(DetA * AssA). See module caveat."""
    matches, tp, fp, fn = _match_frames(gt, pred, threshold)
    det_a = tp / (tp + fp + fn) if (tp + fp + fn) else 1.0
    if tp == 0:
        return {"hota": 0.0 if (fp or fn) else 1.0, "det_a": det_a, "ass_a": 0.0,
                "tp": tp, "fp": fp, "fn": fn}
    # Association: for each TP (g, p), TPA = frames where g and p matched,
    # FNA = frames g was present but not matched to p, FPA = frames p was
    # present but not matched to g. AssA averages TPA/(TPA+FNA+FPA).
    pair_counts = Counter((g, p) for _, g, p in matches)
    gt_present = Counter(g for g, seq in gt.items() for pt in seq if pt is not None)
    pred_present = Counter(p for p, seq in pred.items() for pt in seq if pt is not None)
    ass_sum = 0.0
    for _, g, p in matches:
        tpa = pair_counts[(g, p)]
        fna = gt_present[g] - tpa
        fpa = pred_present[p] - tpa
        ass_sum += tpa / (tpa + fna + fpa)
    ass_a = ass_sum / tp
    return {"hota": math.sqrt(det_a * ass_a), "det_a": det_a, "ass_a": ass_a,
            "tp": tp, "fp": fp, "fn": fn}


def simplified_idf1(gt: Tracks, pred: Tracks, threshold: float = 1.0) -> Dict[str, float]:
    """IDF1 with point-distance matching. See module caveat."""
    matches, tp, fp, fn = _match_frames(gt, pred, threshold)
    gt_ids = sorted(gt)
    pred_ids = sorted(pred)
    if not gt_ids or not pred_ids:
        idf1 = 1.0 if not gt_ids and not pred_ids else 0.0
        return {"idf1": idf1, "idtp": 0, "idfp": fp, "idfn": fn}
    pair_counts = Counter((g, p) for _, g, p in matches)
    # Maximize identity TPs == minimize negative overlap.
    cost = [[-pair_counts.get((g, p), 0) for p in pred_ids] for g in gt_ids]
    idtp = sum(pair_counts.get((gt_ids[r], pred_ids[c]), 0) for r, c in hungarian(cost))
    gt_total = sum(1 for seq in gt.values() for pt in seq if pt is not None)
    pred_total = sum(1 for seq in pred.values() for pt in seq if pt is not None)
    idfn = gt_total - idtp
    idfp = pred_total - idtp
    idf1 = 2 * idtp / (2 * idtp + idfp + idfn) if (2 * idtp + idfp + idfn) else 1.0
    return {"idf1": idf1, "idtp": idtp, "idfp": idfp, "idfn": idfn}
