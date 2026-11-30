import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { AuthService } from '../../core/services/auth.service';

@Component({
  selector: 'app-register',
  imports: [ReactiveFormsModule, RouterLink, MatButtonModule, MatCardModule, MatFormFieldModule, MatInputModule],
  template: `
    <div class="auth-page">
      <mat-card class="auth-card">
        <h1>SceneMind AI</h1>
        <p class="subtitle">Create your account</p>
        <form [formGroup]="form" (ngSubmit)="submit()">
          <mat-form-field appearance="outline">
            <mat-label>Name</mat-label>
            <input matInput formControlName="name" autocomplete="name" />
          </mat-form-field>
          <mat-form-field appearance="outline">
            <mat-label>Email</mat-label>
            <input matInput type="email" formControlName="email" autocomplete="email" />
          </mat-form-field>
          <mat-form-field appearance="outline">
            <mat-label>Password</mat-label>
            <input matInput type="password" formControlName="password" autocomplete="new-password" />
            <mat-hint>At least 8 characters</mat-hint>
          </mat-form-field>
          @if (error()) {
            <p class="error" role="alert">{{ error() }}</p>
          }
          <button mat-flat-button color="primary" type="submit" [disabled]="form.invalid || busy()">
            {{ busy() ? 'Creating account…' : 'Create account' }}
          </button>
        </form>
        <p class="switch">Already have an account? <a routerLink="/login">Sign in</a></p>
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
  `],
})
export class RegisterComponent {
  private readonly fb = inject(FormBuilder);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly error = signal<string | null>(null);
  readonly busy = signal(false);

  readonly form = this.fb.nonNullable.group({
    name: ['', [Validators.required, Validators.minLength(1)]],
    email: ['', [Validators.required, Validators.email]],
    password: ['', [Validators.required, Validators.minLength(8)]],
  });

  submit(): void {
    if (this.form.invalid) return;
    this.busy.set(true);
    this.error.set(null);
    const { name, email, password } = this.form.getRawValue();
    this.auth.register(name, email, password).subscribe({
      next: () => {
        this.busy.set(false);
        void this.router.navigate(['/']);
      },
      error: (err: { status?: number }) => {
        this.busy.set(false);
        this.error.set(
          err.status === 0
            ? 'Cannot reach the backend at localhost:8080. Is the server running?'
            : 'Registration failed — the email may already be in use.',
        );
      },
    });
  }
}
