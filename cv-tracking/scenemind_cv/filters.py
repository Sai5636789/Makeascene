"""Kalman filter (constant-velocity) and EKF (range/bearing), pure Python.

State is ``[x, y, vx, vy]``. No numpy dependency: matrices are small
(4x4 state, 2x2 measurement), so plain lists keep the module runnable
anywhere Python 3.10+ runs. This is offline tracking math for recorded
detections — there is no camera, ROS, or hardware integration here.
"""
from __future__ import annotations

import math
from typing import List, Sequence, Tuple

Vector = List[float]
Matrix = List[List[float]]


def _mat_mul(a: Matrix, b: Matrix) -> Matrix:
    return [[sum(a[i][k] * b[k][j] for k in range(len(b))) for j in range(len(b[0]))]
            for i in range(len(a))]


def _mat_vec(a: Matrix, v: Vector) -> Vector:
    return [sum(row[k] * v[k] for k in range(len(v))) for row in a]


def _transpose(a: Matrix) -> Matrix:
    return [list(col) for col in zip(*a)]


def _add(a: Matrix, b: Matrix) -> Matrix:
    return [[a[i][j] + b[i][j] for j in range(len(a[0]))] for i in range(len(a))]


def _identity(n: int, scale: float = 1.0) -> Matrix:
    return [[scale if i == j else 0.0 for j in range(n)] for i in range(n)]


def _inv2(m: Matrix) -> Matrix:
    det = m[0][0] * m[1][1] - m[0][1] * m[1][0]
    if abs(det) < 1e-12:
        raise ValueError("singular 2x2 matrix")
    return [[m[1][1] / det, -m[0][1] / det], [-m[1][0] / det, m[0][0] / det]]


class KalmanCV:
    """Constant-velocity Kalman filter over 2-D position measurements."""

    def __init__(self, position: Sequence[float], velocity: Sequence[float] = (0.0, 0.0),
                 process_noise: float = 0.1, measurement_noise: float = 0.5,
                 initial_variance: float = 10.0):
        self.state: Vector = [float(position[0]), float(position[1]),
                              float(velocity[0]), float(velocity[1])]
        self.covariance: Matrix = _identity(4, initial_variance)
        self.process_noise = process_noise
        self.measurement_noise = measurement_noise

    @property
    def position(self) -> Tuple[float, float]:
        return (self.state[0], self.state[1])

    @property
    def velocity(self) -> Tuple[float, float]:
        return (self.state[2], self.state[3])

    def predict(self, dt: float) -> Tuple[float, float]:
        if dt <= 0:
            raise ValueError("dt must be positive")
        f = _identity(4)
        f[0][2] = dt
        f[1][3] = dt
        self.state = _mat_vec(f, self.state)
        q = _identity(4, self.process_noise * dt)
        self.covariance = _add(_mat_mul(_mat_mul(f, self.covariance), _transpose(f)), q)
        return self.position

    def update(self, measurement: Sequence[float]) -> Tuple[float, float]:
        # H selects position; S = H P H^T + R is the top-left 2x2 block + R.
        p = self.covariance
        s = [[p[0][0] + self.measurement_noise, p[0][1]],
             [p[1][0], p[1][1] + self.measurement_noise]]
        s_inv = _inv2(s)
        # K = P H^T S^-1 : columns 0..1 of P times S^-1.
        k = [[p[i][0] * s_inv[0][j] + p[i][1] * s_inv[1][j] for j in range(2)]
             for i in range(4)]
        innovation = [float(measurement[0]) - self.state[0],
                      float(measurement[1]) - self.state[1]]
        for i in range(4):
            self.state[i] += k[i][0] * innovation[0] + k[i][1] * innovation[1]
        # P = (I - K H) P ; K H keeps only columns 0..1 of K.
        kh = [[k[i][0], k[i][1], 0.0, 0.0] for i in range(4)]
        i_kh = [[(1.0 if i == j else 0.0) - kh[i][j] for j in range(4)] for i in range(4)]
        self.covariance = _mat_mul(i_kh, p)
        return self.position


class EkfRangeBearing:
    """Extended Kalman filter: CV motion, range/bearing measurements.

    The sensor sits at ``sensor_position``; a measurement is
    ``(range, bearing_radians)``. The measurement Jacobian is evaluated at
    the predicted state each update (that linearization is the EKF part).
    """

    def __init__(self, position: Sequence[float], velocity: Sequence[float] = (0.0, 0.0),
                 sensor_position: Sequence[float] = (0.0, 0.0),
                 process_noise: float = 0.1, range_noise: float = 0.1,
                 bearing_noise: float = 0.01, initial_variance: float = 10.0):
        self._kf = KalmanCV(position, velocity, process_noise, 1.0, initial_variance)
        self.sensor = (float(sensor_position[0]), float(sensor_position[1]))
        self.range_noise = range_noise
        self.bearing_noise = bearing_noise

    @property
    def state(self) -> Vector:
        return self._kf.state

    @property
    def position(self) -> Tuple[float, float]:
        return self._kf.position

    @property
    def velocity(self) -> Tuple[float, float]:
        return self._kf.velocity

    def predict(self, dt: float) -> Tuple[float, float]:
        return self._kf.predict(dt)

    def predicted_measurement(self) -> Tuple[float, float]:
        dx = self.state[0] - self.sensor[0]
        dy = self.state[1] - self.sensor[1]
        return (math.hypot(dx, dy), math.atan2(dy, dx))

    def update(self, measurement: Sequence[float]) -> Tuple[float, float]:
        dx = self.state[0] - self.sensor[0]
        dy = self.state[1] - self.sensor[1]
        r2 = dx * dx + dy * dy
        if r2 < 1e-9:
            raise ValueError("target at sensor position: bearing undefined")
        r = math.sqrt(r2)
        # Jacobian of (range, bearing) wrt [x, y, vx, vy].
        h = [[dx / r, dy / r, 0.0, 0.0],
             [-dy / r2, dx / r2, 0.0, 0.0]]
        p = self._kf.covariance
        hp = _mat_mul(h, p)
        s = _add(_mat_mul(hp, _transpose(h)),
                 [[self.range_noise, 0.0], [0.0, self.bearing_noise]])
        k = _mat_mul(_mat_mul(p, _transpose(h)), _inv2(s))  # 4x2
        pred_range, pred_bearing = self.predicted_measurement()
        bearing_error = _wrap_angle(float(measurement[1]) - pred_bearing)
        innovation = [float(measurement[0]) - pred_range, bearing_error]
        for i in range(4):
            self._kf.state[i] += k[i][0] * innovation[0] + k[i][1] * innovation[1]
        kh = _mat_mul(k, h)
        i_kh = [[(1.0 if i == j else 0.0) - kh[i][j] for j in range(4)] for i in range(4)]
        self._kf.covariance = _mat_mul(i_kh, p)
        return self.position


def _wrap_angle(angle: float) -> float:
    while angle > math.pi:
        angle -= 2 * math.pi
    while angle <= -math.pi:
        angle += 2 * math.pi
    return angle
