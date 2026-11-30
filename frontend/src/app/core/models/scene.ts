/**
 * Scene model — re-exported from the shared contract, never redefined here.
 * The wire format must match shared-contracts/scene-schema.json exactly.
 * Relative import path from src/app/core/models: up 4 levels to the worktree
 * root, then shared-contracts/scene-schema.
 */
export {
  defaultDimensions,
  EMPTY_SCENE_ENVIRONMENT,
  EMPTY_SCENE_LIGHTING,
  GEOMETRY_LABELS,
  newEmptyScene,
} from '../../../../../shared-contracts/scene-schema';
export type {
  GeometryType,
  Scene,
  SceneDimensions,
  SceneEnvironment,
  SceneLighting,
  SceneMaterial,
  SceneObject,
  Vec3,
} from '../../../../../shared-contracts/scene-schema';

/** A project as returned by the backend projects API. */
export interface Project {
  id: string;
  name: string;
  description?: string | null;
  ownerId?: string;
  createdAt?: string;
  updatedAt?: string;
}

/** Minimal scene summary as returned by the scenes list API. */
export interface SceneSummary {
  id: string;
  sceneId?: string;
  name: string;
  revision?: number;
  updatedAt?: string;
}
