import { Component, inject, OnInit, signal } from '@angular/core';
import { Router } from '@angular/router';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatDialog, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';
import { DemoService } from '../../core/services/demo.service';
import { Project, SceneSummary } from '../../core/models/scene';

@Component({
  selector: 'app-create-project-dialog',
  imports: [ReactiveFormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule],
  template: `
    <h2 mat-dialog-title>New project</h2>
    <mat-dialog-content>
      <form [formGroup]="form" class="dialog-form">
        <mat-form-field appearance="outline">
          <mat-label>Name</mat-label>
          <input matInput formControlName="name" />
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Description</mat-label>
          <textarea matInput rows="3" formControlName="description"></textarea>
        </mat-form-field>
      </form>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button mat-dialog-close>Cancel</button>
      <button mat-flat-button color="primary" [disabled]="form.invalid" (click)="create()">Create</button>
    </mat-dialog-actions>
  `,
  styles: [`.dialog-form { display: flex; flex-direction: column; gap: 12px; padding-top: 8px; min-width: 320px; }`],
})
export class CreateProjectDialogComponent {
  private readonly fb = inject(FormBuilder);
  private readonly dialogRef = inject(MatDialogRef<CreateProjectDialogComponent>);

  readonly form = this.fb.nonNullable.group({
    name: ['', [Validators.required, Validators.maxLength(200)]],
    description: [''],
  });

  create(): void {
    if (this.form.invalid) return;
    this.dialogRef.close(this.form.getRawValue());
  }
}

@Component({
  selector: 'app-dashboard',
  imports: [MatButtonModule, MatCardModule, MatDialogModule, MatProgressSpinnerModule],
  template: `
    <div class="dashboard">
      <header class="dash-header">
        <div>
          <h1>SceneMind AI</h1>
          <p class="muted">Projects · signed in as {{ auth.user()?.email ?? '—' }}</p>
        </div>
        <div class="header-actions">
          <button mat-stroked-button (click)="logout()">Sign out</button>
          <button mat-flat-button color="primary" (click)="openCreateDialog()">New project</button>
        </div>
      </header>

      <div class="status-row" role="status">
        <span class="status-dot" [class.ok]="api.backendStatus() === 'connected'" [class.bad]="api.backendStatus() === 'unreachable'"></span>
        Backend:
        @if (api.backendStatus() === 'connected') { <strong>connected</strong> }
        @else if (api.backendStatus() === 'unreachable') { <strong class="bad-text">unreachable — is the server running on localhost:8080?</strong> }
        @else { <strong>checking…</strong> }
      </div>

      @if (demoError()) {
        <p class="error-banner" role="alert">{{ demoError() }}</p>
      }
      @if (loadError()) {
        <p class="error-banner" role="alert">{{ loadError() }}</p>
      }

      <mat-card class="demo-card">
        <div class="demo-card-body">
          <div>
            <h2>Demo Studio — Studio Scene</h2>
            <p class="muted">A seeded scene with a floor, table, chairs, column, sphere and cone. Opens in the 3D editor.</p>
          </div>
          <button mat-flat-button color="primary" (click)="openDemo()" [disabled]="demoBusy()">
            {{ demoBusy() ? 'Opening…' : 'Open demo scene' }}
          </button>
        </div>
      </mat-card>

      @if (loading()) {
        <div class="loading"><mat-spinner diameter="28"></mat-spinner><span>Loading projects…</span></div>
      } @else if (projects().length === 0) {
        <mat-card class="empty-card">
          <p>No projects yet. Create your first project to start building a scene.</p>
        </mat-card>
      } @else {
        <div class="project-grid">
          @for (project of projects(); track project.id) {
            <mat-card class="project-card">
              <h2>{{ project.name }}</h2>
              @if (project.description) { <p class="muted">{{ project.description }}</p> }
              <div class="scenes">
                @if (scenesLoading()[project.id]) {
                  <span class="muted">Loading scenes…</span>
                } @else if ((scenes()[project.id] ?? []).length === 0) {
                  <span class="muted">No scenes yet.</span>
                  <button mat-button color="primary" (click)="createScene(project)">Create scene</button>
                } @else {
                  @for (scene of scenes()[project.id]; track scene.id) {
                    <button mat-stroked-button class="scene-btn" (click)="openScene(project.id, scene)">
                      {{ scene.name }} <span class="muted">· rev {{ scene.revision ?? 0 }}</span>
                    </button>
                  }
                  <button mat-button color="primary" (click)="createScene(project)">+ New scene</button>
                }
              </div>
            </mat-card>
          }
        </div>
      }
    </div>
  `,
  styles: [`
    .dashboard { max-width: 960px; margin: 0 auto; padding: 28px 20px 48px; }
    .dash-header { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; margin-bottom: 16px; }
    h1 { font-size: 22px; }
    .muted { color: var(--sm-text-muted); margin: 4px 0 0; font-size: 12px; }
    .header-actions { display: flex; gap: 8px; }
    .status-row { display: flex; align-items: center; gap: 8px; font-size: 12px; color: var(--sm-text-muted); margin-bottom: 16px; }
    .status-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--sm-warn); }
    .status-dot.ok { background: var(--sm-ok); }
    .status-dot.bad { background: var(--sm-danger); }
    .bad-text { color: var(--sm-danger); }
    .error-banner { background: rgba(217, 106, 95, 0.12); border: 1px solid rgba(217, 106, 95, 0.4); color: #f0a49c; padding: 10px 12px; border-radius: 6px; font-size: 13px; }
    .demo-card { background: var(--sm-surface-2); border: 1px solid var(--sm-border); margin-bottom: 20px; }
    .demo-card-body { display: flex; justify-content: space-between; align-items: center; gap: 16px; padding: 4px; }
    .demo-card h2 { font-size: 15px; }
    .empty-card { padding: 20px; text-align: center; color: var(--sm-text-muted); }
    .loading { display: flex; align-items: center; gap: 12px; color: var(--sm-text-muted); padding: 24px 0; }
    .project-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(280px, 1fr)); gap: 16px; }
    .project-card { background: var(--sm-surface); border: 1px solid var(--sm-border); padding: 16px; }
    .project-card h2 { font-size: 15px; }
    .scenes { display: flex; flex-direction: column; align-items: flex-start; gap: 8px; margin-top: 14px; }
    .scene-btn { justify-content: flex-start; }
  `],
})
export class DashboardComponent implements OnInit {
  readonly api = inject(ApiService);
  readonly auth = inject(AuthService);
  private readonly dialog = inject(MatDialog);
  private readonly demo = inject(DemoService);
  private readonly router = inject(Router);

  readonly projects = signal<Project[]>([]);
  readonly scenes = signal<Record<string, SceneSummary[]>>({});
  readonly scenesLoading = signal<Record<string, boolean>>({});
  readonly loading = signal(true);
  readonly loadError = signal<string | null>(null);
  readonly demoError = signal<string | null>(null);
  readonly demoBusy = signal(false);

  ngOnInit(): void {
    this.api.checkBackend().subscribe();
    this.refresh();
  }

  refresh(): void {
    this.loading.set(true);
    this.loadError.set(null);
    this.api.listProjects().subscribe({
      next: (projects) => {
        this.loading.set(false);
        this.projects.set(projects);
        for (const p of projects) this.loadScenes(p.id);
      },
      error: (err: { status?: number }) => {
        this.loading.set(false);
        this.loadError.set(
          err.status === 0
            ? 'Cannot reach the backend at localhost:8080 — no projects could be loaded. Start the backend and refresh.'
            : 'Failed to load projects.',
        );
      },
    });
  }

  loadScenes(projectId: string): void {
    this.scenesLoading.update((m) => ({ ...m, [projectId]: true }));
    this.api.listScenes(projectId).subscribe({
      next: (list) => {
        this.scenes.update((m) => ({ ...m, [projectId]: list }));
        this.scenesLoading.update((m) => ({ ...m, [projectId]: false }));
      },
      error: () => this.scenesLoading.update((m) => ({ ...m, [projectId]: false })),
    });
  }

  openCreateDialog(): void {
    const ref = this.dialog.open(CreateProjectDialogComponent);
    ref.afterClosed().subscribe((value?: { name: string; description: string }) => {
      if (!value) return;
      this.api.createProject(value.name, value.description).subscribe({
        next: (project) => {
          this.projects.update((ps) => [...ps, project]);
          this.loadScenes(project.id);
        },
        error: () => this.loadError.set('Failed to create project.'),
      });
    });
  }

  createScene(project: Project): void {
    const name = `Scene ${(this.scenes()[project.id] ?? []).length + 1}`;
    this.api.createScene(project.id, name).subscribe({
      next: (scene) => {
        this.loadScenes(project.id);
        void this.router.navigate(['/editor', project.id, scene.sceneId]);
      },
      error: () => this.loadError.set('Failed to create scene.'),
    });
  }

  openScene(projectId: string, scene: SceneSummary): void {
    void this.router.navigate(['/editor', projectId, scene.sceneId ?? scene.id]);
  }

  openDemo(): void {
    this.demoBusy.set(true);
    this.demoError.set(null);
    this.demo.openDemoScene().subscribe((err) => {
      this.demoBusy.set(false);
      if (err) this.demoError.set(err);
    });
  }

  logout(): void {
    this.auth.logout();
    void this.router.navigate(['/login']);
  }
}
