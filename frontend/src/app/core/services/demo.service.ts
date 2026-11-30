import { inject, Injectable } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, map, Observable, of, switchMap } from 'rxjs';
import { ApiService } from './api.service';
import { AuthService, DEMO_EMAIL, DEMO_PASSWORD } from './auth.service';

/**
 * One-click demo scene flow: silently sign in with the seeded demo account
 * if needed, find the seeded "Demo Studio" project and its "Studio Scene",
 * and open it in the editor. Never opens an empty scene and never fakes
 * demo contents — a missing project/scene is a plain error.
 */
@Injectable({ providedIn: 'root' })
export class DemoService {
  private readonly api = inject(ApiService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** Returns an error message on failure, null on success (navigated). */
  openDemoScene(): Observable<string | null> {
    const authed$ = this.auth.isAuthenticated()
      ? of(true)
      : this.auth.login(DEMO_EMAIL, DEMO_PASSWORD).pipe(
          map(() => true),
          catchError(() => of(false)),
        );
    return authed$.pipe(
      switchMap((ok) => {
        if (!ok) return of('Demo sign-in failed — the backend demo account is unavailable.');
        return this.api.listProjects().pipe(
          switchMap((projects) => {
            const demo = projects.find((p) => p.name.toLowerCase() === 'demo studio');
            if (!demo) {
              return of('Demo scene is unavailable — the "Demo Studio" project was not found on the backend (the demo seeder may not have run).');
            }
            return this.api.listScenes(demo.id).pipe(
              map((scenes) => {
                const scene = scenes.find((s) => s.name.toLowerCase() === 'studio scene');
                if (!scene) {
                  return 'Demo scene is unavailable — "Studio Scene" was not found in the "Demo Studio" project (the demo seeder may not have run).';
                }
                const sceneId = scene.sceneId ?? scene.id;
                void this.router.navigate(['/editor', demo.id, sceneId]);
                return null;
              }),
            );
          }),
          catchError(() => of('Demo scene is unavailable — could not reach the backend. Is it running on localhost:8080?')),
        );
      }),
    );
  }
}
