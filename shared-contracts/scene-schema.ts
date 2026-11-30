/**
 * SceneMind AI scene model.
 *
 * Mirrors shared-contracts/scene-schema.json exactly. Do not change the wire
 * format here without changing the JSON schema and the backend DTOs together.
 *
 * Units: meters. Coordinate system: right-handed, Y-up. Rotations: radians
 * (Euler XYZ). Pivot convention: the pivot is the geometric center of the
 * object (center of its bounding box); position is the pivot in world space;
 * rotation and scale are applied about the pivot.
 */

export type GeometryType = 'box' | 'sphere' | 'cylinder' | 'plane' | 'cone' | 'asset';

export type Vec3 = [number, number, number];

export interface SceneDimensions {
  width?: number;
  height?: number;
  depth?: number;
  radius?: number;
  radiusTop?: number;
  radiusBottom?: number;
}

export interface SceneMaterial {
  color: string; // #rrggbb
  metalness?: number; // 0..1
  roughness?: number; // 0..1
  opacity?: number; // 0..1
}

export interface SceneObject {
  id: string; // stable UUID
  name: string;
  type: GeometryType;
  assetId?: string; // required when type === 'asset'
  position: Vec3; // meters, pivot in world space
  rotation: Vec3; // radians, Euler XYZ about the pivot
  scale: Vec3; // factors, about the pivot
  dimensions: SceneDimensions; // meters
  material: SceneMaterial;
  visible: boolean;
}

export interface SceneLighting {
  ambient: { intensity: number; color: string };
  directional: { intensity: number; color: string; position: Vec3; castShadow: boolean };
}

export interface SceneEnvironment {
  backgroundColor: string;
  gridVisible: boolean;
  gridSize: number;
}

export interface Scene {
  sceneId: string;
  schemaVersion: 1;
  revision: number; // monotonically increasing, +1 on every persisted mutation
  name: string;
  units: 'meters';
  objects: SceneObject[];
  lighting: SceneLighting;
  environment: SceneEnvironment;
}

export const EMPTY_SCENE_LIGHTING: SceneLighting = {
  ambient: { intensity: 0.6, color: '#ffffff' },
  directional: { intensity: 1.2, color: '#ffffff', position: [5, 8, 5], castShadow: true },
};

export const EMPTY_SCENE_ENVIRONMENT: SceneEnvironment = {
  backgroundColor: '#1a1d21',
  gridVisible: true,
  gridSize: 20,
};

export function newEmptyScene(sceneId: string, name: string): Scene {
  return {
    sceneId,
    schemaVersion: 1,
    revision: 0,
    name,
    units: 'meters',
    objects: [],
    lighting: EMPTY_SCENE_LIGHTING,
    environment: EMPTY_SCENE_ENVIRONMENT,
  };
}

export function defaultDimensions(type: GeometryType): SceneDimensions {
  switch (type) {
    case 'box':
      return { width: 1, height: 1, depth: 1 };
    case 'sphere':
      return { radius: 0.5 };
    case 'cylinder':
      return { radiusTop: 0.5, radiusBottom: 0.5, height: 1 };
    case 'plane':
      return { width: 2, height: 2 };
    case 'cone':
      return { radius: 0.5, height: 1 };
    default:
      return {};
  }
}

export const GEOMETRY_LABELS: Record<Exclude<GeometryType, 'asset'>, string> = {
  box: 'Box',
  sphere: 'Sphere',
  cylinder: 'Cylinder',
  plane: 'Plane',
  cone: 'Cone',
};
