import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { AuthService } from '../../core/services/auth.service';
import { DemoService } from '../../core/services/demo.service';

@Component({
  selector: 'app-login',
  imports: [ReactiveFormsModule, RouterLink, MatButtonModule, MatCardModule, MatFormFieldModule, MatInputModule],
  template: `
    <div class="auth-page">
      <mat-card class="auth-card">
        <h1>SceneMind AI</h1>
        <p class="subtitle">Sign in to your workspace</p>
        <form [formGroup]="form" (ngSubmit)="submit()">
          <mat-form-field appearance="outline">
            <mat-label>Email</mat-label>
            <input matInput type="email" formControlName="email" autocomplete="email" />
          </mat-form-field>
          <mat-form-field appearance="outline">
            <mat-label>Password</mat-label>
            <input matInput type="password" formControlName="password" autocomplete="current-password" />
          </mat-form-field>
          @if (error()) {
            <p class="error" role="alert">{{ error() }}</p>
          }
          <button mat-flat-button color="primary" type="submit" [disabled]="form.invalid || busy()">
            {{ busy() ? 'Signing in…' : 'Sign in' }}
          </button>
        </form>
        <p class="switch">No account? <a routerLink="/register">Create one</a></p>
        <div class="demo-divider"><span>or</span></div>
        <button mat-stroked-button class="demo-btn" type="button" (click)="openDemo()" [disabled]="demoBusy()">
          {{ demoBusy() ? 'Opening demo…' : 'Open demo scene' }}
        </button>
        @if (demoError()) {
          <p class="error" role="alert">{{ demoError() }}</p>
        }
        <p class="demo-note">Opens the seeded “Studio Scene” — no account needed.</p>
      </mat-card>
    </div>
  `,
  styles: [`
    .auth-page { min-height: 100%; display: flex; align-items: center; justify-content: center; background: var(--sm-bg); padding: 24px; }
    .auth-card { width: 360px; padding: 28px; background: var(--sm-surface); border: 1px solid var(--sm-border); }
    h1 { font-size: 20px; margin-bottom: 4px; }
    .subtitle { color: var(--sm-text-muted); margin: 0 0 20px; }
    form { display: flex; flex-direction: column; gap: 12px; }
    mat-form-field { width: 100%; }
    .error { color: var(--sm-danger); font-size: 12px; margin: 0; }
    .switch { color: var(--sm-text-muted); margin: 16px 0 0; text-align: center; }
    .demo-divider { display: flex; align-items: center; gap: 8px; color: var(--sm-text-faint); font-size: 12px; margin: 18px 0 10px; }
    .demo-divider::before, .demo-divider::after { content: ''; flex: 1; border-top: 1px solid var(--sm-border); }
    .demo-divider span { padding: 0 4px; }
    .demo-btn { width: 100%; }
    .demo-note { color: var(--sm-text-faint); font-size: 12px; text-align: center; margin: 10px 0 0; }
  `],
})
export class LoginComponent {
  private readonly fb = inject(FormBuilder);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly demo = inject(DemoService);

  readonly error = signal<string | null>(null);
  readonly busy = signal(false);
  readonly demoError = signal<string | null>(null);
  readonly demoBusy = signal(false);

  readonly form = this.fb.nonNullable.group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', [Validators.required, Validators.minLength(8)]],
  });

  submit(): void {
    if (this.form.invalid) return;
    this.busy.set(true);
    this.error.set(null);
    const { email, password } = this.form.getRawValue();
    this.auth.login(email, password).subscribe({
      next: () => {
        this.busy.set(false);
        void this.router.navigate(['/']);
      },
      error: (err: { status?: number }) => {
        this.busy.set(false);
        this.error.set(
          err.status === 0
            ? 'Cannot reach the backend at localhost:8080. Is the server running?'
            : 'Sign-in failed — check your email and password.',
        );
      },
    });
  }

  openDemo(): void {
    this.demoBusy.set(true);
    this.demoError.set(null);
    this.demo.openDemoScene().subscribe((err) => {
      this.demoBusy.set(false);
      if (err) this.demoError.set(err);
    });
  }
}
