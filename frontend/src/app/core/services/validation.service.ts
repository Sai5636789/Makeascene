import { Scene, SceneObject } from '../models/scene';

export interface ValidationIssue {
  kind: 'empty' | 'zero-scale' | 'duplicate-name' | 'below-ground';
  message: string;
  objectId?: string;
}

/** Half-extent below the pivot, for the below-ground check. */
export function halfHeightBelow(obj: SceneObject): number {
  switch (obj.type) {
    case 'box':
      return (obj.dimensions.height ?? 1) / 2;
    case 'sphere':
      return obj.dimensions.radius ?? 0.5;
    case 'cylinder':
      return (obj.dimensions.height ?? 1) / 2;
    case 'cone':
      return (obj.dimensions.height ?? 1) / 2;
    case 'plane':
      return 0;
    default:
      return 0;
  }
}

/**
 * Real client-side checks computed from the current scene.
 * Pure function — no backend, no Three.js.
 */
export function validateScene(scene: Scene | null): ValidationIssue[] {
  const issues: ValidationIssue[] = [];
  if (!scene) return issues;
  if (scene.objects.length === 0) {
    issues.push({ kind: 'empty', message: 'Scene is empty — add an object from the asset library.' });
    return issues;
  }
  const nameCounts = new Map<string, number>();
  for (const obj of scene.objects) {
    nameCounts.set(obj.name, (nameCounts.get(obj.name) ?? 0) + 1);
  }
  for (const obj of scene.objects) {
    if (obj.scale.some((s) => s === 0)) {
      issues.push({
        kind: 'zero-scale',
        message: `"${obj.name}" has a zero scale component and will not render.`,
        objectId: obj.id,
      });
    }
    if ((nameCounts.get(obj.name) ?? 0) > 1) {
      issues.push({
        kind: 'duplicate-name',
        message: `Duplicate object name "${obj.name}".`,
        objectId: obj.id,
      });
    }
    const bottom = obj.position[1] - halfHeightBelow(obj);
    if (bottom < -0.001) {
      issues.push({
        kind: 'below-ground',
        message: `"${obj.name}" extends below y=0 (bottom at ${bottom.toFixed(2)} m).`,
        objectId: obj.id,
      });
    }
  }
  return issues;
}
