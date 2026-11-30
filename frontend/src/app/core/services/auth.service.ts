import { inject, Injectable, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { catchError, map, Observable, tap, throwError } from 'rxjs';

export interface AuthUser {
  id?: string;
  email: string;
  name?: string;
}

export interface AuthResponse {
  token?: string;
  accessToken?: string;
  userId?: string;
  email?: string;
  displayName?: string;
  user?: AuthUser;
  data?: { token?: string; accessToken?: string; user?: AuthUser };
}

const TOKEN_KEY = 'scenemind_token';
const USER_KEY = 'scenemind_user';

/** Demo account seeded by the backend (see dashboard "Open demo scene"). */
export const DEMO_EMAIL = 'demo@scenemind.local';
export const DEMO_PASSWORD = 'DemoPass123!';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly tokenSignal = signal<string | null>(localStorage.getItem(TOKEN_KEY));
  private readonly userSignal = signal<AuthUser | null>(this.readStoredUser());

  readonly token = this.tokenSignal.asReadonly();
  readonly user = this.userSignal.asReadonly();
  readonly isAuthenticated = () => this.tokenSignal() !== null;

  login(email: string, password: string): Observable<AuthUser> {
    return this.http.post<AuthResponse>('/api/v1/auth/login', { email, password }).pipe(
      tap((res) => this.storeAuth(res)),
      map(() => this.userSignal() as AuthUser),
      catchError((err) => throwError(() => err)),
    );
  }

  register(name: string, email: string, password: string): Observable<AuthUser> {
    // Backend RegisterRequest: { email, password, displayName }.
    return this.http.post<AuthResponse>('/api/v1/auth/register', { email, password, displayName: name }).pipe(
      tap((res) => this.storeAuth(res)),
      map(() => this.userSignal() as AuthUser),
    );
  }

  logout(): void {
    this.tokenSignal.set(null);
    this.userSignal.set(null);
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
  }

  private storeAuth(res: AuthResponse): void {
    const token = res.token ?? res.accessToken ?? res.data?.token ?? res.data?.accessToken;
    // Backend returns a flat AuthResponse {token, userId, email, displayName}.
    const user: AuthUser | null =
      res.user ??
      res.data?.user ??
      (res.email ? { id: res.userId, email: res.email, name: res.displayName } : null);
    if (!token) {
      throw new Error('Auth response did not include a token.');
    }
    this.tokenSignal.set(token);
    localStorage.setItem(TOKEN_KEY, token);
    if (user) {
      this.userSignal.set(user);
      localStorage.setItem(USER_KEY, JSON.stringify(user));
    }
  }

  private readStoredUser(): AuthUser | null {
    try {
      const raw = localStorage.getItem(USER_KEY);
      return raw ? (JSON.parse(raw) as AuthUser) : null;
    } catch {
      return null;
    }
  }
}
