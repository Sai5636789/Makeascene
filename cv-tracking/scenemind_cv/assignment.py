"""Hungarian (Kuhn-Munkres) assignment, O(n^3), pure Python.

``hungarian(cost)`` returns a list of ``(row, col)`` pairs minimizing total
cost. Rectangular matrices are supported; every row is matched when
``rows <= cols`` and every column when ``cols < rows``. Callers gate
implausible pairs by filtering the returned pairs against their threshold.
"""
from __future__ import annotations

from typing import List, Sequence, Tuple


def hungarian(cost: Sequence[Sequence[float]]) -> List[Tuple[int, int]]:
    rows = len(cost)
    if rows == 0:
        return []
    cols = len(cost[0])
    if cols == 0:
        return []
    if any(len(row) != cols for row in cost):
        raise ValueError("cost matrix must be rectangular")

    transposed = rows > cols
    matrix = [list(col) for col in zip(*cost)] if transposed else [list(r) for r in cost]
    n, m = len(matrix), len(matrix[0])  # n <= m

    # Potentials algorithm (1-indexed), standard O(n^2 m) formulation.
    u = [0.0] * (n + 1)
    v = [0.0] * (m + 1)
    p = [0] * (m + 1)      # p[j] = row matched to column j (0 = none)
    way = [0] * (m + 1)
    for i in range(1, n + 1):
        p[0] = i
        j0 = 0
        minv = [float("inf")] * (m + 1)
        used = [False] * (m + 1)
        while True:
            used[j0] = True
            i0 = p[j0]
            delta = float("inf")
            j1 = 0
            for j in range(1, m + 1):
                if used[j]:
                    continue
                cur = matrix[i0 - 1][j - 1] - u[i0] - v[j]
                if cur < minv[j]:
                    minv[j] = cur
                    way[j] = j0
                if minv[j] < delta:
                    delta = minv[j]
                    j1 = j
            for j in range(m + 1):
                if used[j]:
                    u[p[j]] += delta
                    v[j] -= delta
                else:
                    minv[j] -= delta
            j0 = j1
            if p[j0] == 0:
                break
        while j0:
            j1 = way[j0]
            p[j0] = p[j1]
            j0 = j1

    pairs = [(p[j] - 1, j - 1) for j in range(1, m + 1) if p[j] != 0]
    if transposed:
        pairs = [(col, row) for row, col in pairs]
    return sorted(pairs)


def total_cost(cost: Sequence[Sequence[float]], pairs: Sequence[Tuple[int, int]]) -> float:
    return sum(cost[r][c] for r, c in pairs)
