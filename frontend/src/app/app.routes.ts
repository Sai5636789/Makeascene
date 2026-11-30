import { Routes } from '@angular/router';
import { authGuard } from './core/guards/auth.guard';

export const routes: Routes = [
  { path: '', loadComponent: () => import('./features/dashboard/dashboard.component').then((m) => m.DashboardComponent), canActivate: [authGuard] },
  { path: 'login', loadComponent: () => import('./features/auth/login.component').then((m) => m.LoginComponent) },
  { path: 'register', loadComponent: () => import('./features/auth/register.component').then((m) => m.RegisterComponent) },
  {
    path: 'editor/:projectId/:sceneId',
    loadComponent: () => import('./features/editor/editor.component').then((m) => m.EditorComponent),
    canActivate: [authGuard],
  },
  { path: '**', redirectTo: '' },
];
