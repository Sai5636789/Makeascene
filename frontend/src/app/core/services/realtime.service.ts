import { computed, inject, Injectable, InjectionToken, OnDestroy, signal } from '@angular/core';
import { Client, ReconnectionTimeMode } from '@stomp/stompjs';
import { Observable, Subject } from 'rxjs';
import { AuthService } from './auth.service';
import { SceneStateService } from './scene-state.service';
import { SceneSyncService } from './scene-sync.service';
import { SceneObject } from '../models/scene';
import { AgentRun, AgentRunStatus, isAgentRunTerminal } from './agent.service';

/**
 * Realtime (STOMP) event contract — mirrors the backend's
 * WebSocketConfig + the Day 4 event endpoints (Worker A):
 *
 *   Topics (one set per project):
 *     /topic/projects/{projectId}/scene-events
 *     /topic/projects/{projectId}/agent-events
 *     /topic/projects/{projectId}/validation-events
 *   Envelope:
 *     {eventId, eventType, projectId, sceneId, runId, objectId,
 *      revision, timestamp, payload}
 *   Event types: AGENT_STARTED/COMPLETED/FAILED/CANCELLED,
 *   TOOL_STARTED/COMPLETED/FAILED, OBJECT_ADDED/UPDATED/REMOVED,
 *   SCENE_UPDATED, VALIDATION_COMPLETED, SCENE_SAVED, VERSION_RESTORED.
 *
 * Transport: the backend's native WebSocket /ws (no SockJS — the
 * browser speaks STOMP over a plain WebSocket). CONNECT carries the
 * same JWT the REST API uses (`Authorization: Bearer <token>`,
 * whitespace-trimmed, exactly as WebSocketConfig expects).
 */

export type RealtimeEventType =
  | 'AGENT_STARTED'
  | 'AGENT_COMPLETED'
  | 'AGENT_FAILED'
  | 'AGENT_CANCELLED'
  | 'TOOL_STARTED'
  | 'TOOL_COMPLETED'
  | 'TOOL_FAILED'
  | 'OBJECT_ADDED'
  | 'OBJECT_UPDATED'
  | 'OBJECT_REMOVED'
  | 'SCENE_UPDATED'
  | 'VALIDATION_COMPLETED'
  | 'SCENE_SAVED'
  | 'VERSION_RESTORED';

export interface RealtimeEvent {
  eventId?: string;
  eventType: RealtimeEventType;
  projectId?: string;
  sceneId?: string;
  runId?: string | null;
  objectId?: string | null;
  revision?: number | null;
  timestamp?: string;
  payload?: Record<string, unknown> | null;
}

/** Agent-event view the AI agent panel consumes. */
export interface AgentRealtimeEvent {
  eventType: RealtimeEventType;
  runId: string;
  sceneId?: string;
  /** Run status implied by the event type (AGENT_* only). */
  status?: AgentRunStatus;
  toolCallCount?: number;
  durationMs?: number | null;
  summary?: string | null;
  error?: string | null;
  toolName?: string;
  toolCallId?: string;
  toolStatus?: 'OK' | 'ERROR';
  arguments?: Record<string, unknown>;
  result?: unknown;
}

export type RealtimeConnectionState = 'offline' | 'connecting' | 'connected' | 'reconnecting';

/** Reconnect: 1 s initial delay, doubling each attempt, capped at 30 s. */
export const REALTIME_RECONNECT_DELAY_MS = 1000;
export const REALTIME_MAX_RECONNECT_DELAY_MS = 30000;
export const REALTIME_HEARTBEAT_MS = 10000;
/** How many eventIds to remember for dedupe before evicting the oldest. */
const MAX_SEEN_EVENT_IDS = 1000;

const SCENE_EVENT_TYPES: ReadonlySet<RealtimeEventType> = new Set([
  'OBJECT_ADDED',
  'OBJECT_UPDATED',
  'OBJECT_REMOVED',
  'SCENE_UPDATED',
  'SCENE_SAVED',
  'VERSION_RESTORED',
]);

const AGENT_EVENT_TYPES: ReadonlySet<RealtimeEventType> = new Set([
  'AGENT_STARTED',
  'AGENT_COMPLETED',
  'AGENT_FAILED',
  'AGENT_CANCELLED',
  'TOOL_STARTED',
  'TOOL_COMPLETED',
  'TOOL_FAILED',
]);

function agentStatusFor(eventType: RealtimeEventType): AgentRunStatus | undefined {
  switch (eventType) {
    case 'AGENT_STARTED':
      return 'RUNNING';
    case 'AGENT_COMPLETED':
      return 'COMPLETED';
    case 'AGENT_FAILED':
      return 'FAILED';
    case 'AGENT_CANCELLED':
      return 'CANCELLED';
    default:
      return undefined;
  }
}

/** ws(s)://<same host>:8080/ws — the backend's native STOMP endpoint. */
export function realtimeWsUrl(): string {
  const loc = window.location;
  const protocol = loc.protocol === 'https:' ? 'wss' : 'ws';
  return `${protocol}://${loc.hostname}:8080/ws`;
}

/** Minimal surface of @stomp/stompjs Client this service uses (stubbed in tests). */
export interface StompClientLike {
  connected: boolean;
  connectHeaders: Record<string, string>;
  activate(): void;
  deactivate(): Promise<void>;
  subscribe(
    destination: string,
    callback: (message: { body: string }) => void,
  ): { unsubscribe(): void };
}

export interface StompClientOptions {
  webSocketFactory: () => unknown;
  connectHeaders: Record<string, string>;
  heartbeatIncoming: number;
  heartbeatOutgoing: number;
  reconnectDelay: number;
  reconnectTimeMode: ReconnectionTimeMode;
  maxReconnectDelay: number;
  onConnect: () => void;
  onStompError: (frame: unknown) => void;
  onWebSocketClose: () => void;
  onDisconnect: () => void;
  debug: (message: string) => void;
}

export const REALTIME_CLIENT_FACTORY = new InjectionToken<
  (options: StompClientOptions) => StompClientLike
>('RealtimeStompClientFactory', {
  providedIn: 'root',
  factory: () => (options: StompClientOptions) => {
    const client = new Client();
    Object.assign(client, options);
    return client as unknown as StompClientLike;
  },
});

export const REALTIME_WEBSOCKET_FACTORY = new InjectionToken<(url: string) => unknown>(
  'RealtimeWebSocketFactory',
  {
    providedIn: 'root',
    factory: () => (url: string) => new WebSocket(url),
  },
);

function isRecord(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value);
}

function asSceneObject(value: unknown): SceneObject | null {
  if (!isRecord(value) || typeof value['id'] !== 'string') return null;
  return value as unknown as SceneObject;
}

function asString(value: unknown): string | undefined {
  return typeof value === 'string' ? value : undefined;
}

function asNumber(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined;
}

/**
 * Authenticated STOMP client over the backend's native WebSocket /ws.
 *
 * - One client per editor session: `connect(projectId, sceneId)` subscribes
 *   to the project's three topics; `disconnect()` unsubscribes and stops
 *   the client. Subscriptions are re-established on every (re)connect.
 * - Reconnect uses the library's exponential backoff (1 s initial, doubling,
 *   capped at 30 s); heartbeats are 10 s both ways. A STOMP ERROR naming
 *   authorization (bad/expired JWT) stops the client instead of retrying
 *   forever — the user has to sign in again.
 * - Incoming events are deduped by eventId. Scene events are applied
 *   incrementally only when their revision is exactly local + 1; a missing,
 *   stale, or out-of-order revision (or a VERSION_RESTORED) triggers one
 *   authoritative reload from REST instead of guessing. An event whose
 *   revision equals the local revision is our own mutation echoed back and
 *   is ignored.
 * - Agent events feed the AI agent panel live and drive the shared
 *   active-run lock (`agentRunActive`) the editor uses to disable manual
 *   mutations while a run is active.
 */
@Injectable({ providedIn: 'root' })
export class RealtimeService implements OnDestroy {
  private readonly auth = inject(AuthService);
  private readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);
  private readonly clientFactory = inject(REALTIME_CLIENT_FACTORY);
  private readonly webSocketFactory = inject(REALTIME_WEBSOCKET_FACTORY);

  /** 'offline' | 'connecting' | 'connected' | 'reconnecting'. */
  readonly connectionState = signal<RealtimeConnectionState>('offline');
  /** The currently active agent run on the open scene, if any. */
  readonly activeRun = signal<{ runId: string; status: AgentRunStatus } | null>(null);
  /** True while an agent run is QUEUED / RUNNING / VALIDATING. */
  readonly agentRunActive = computed(() => {
    const run = this.activeRun();
    return !!run && !isAgentRunTerminal(run.status);
  });

  private readonly sceneEventsSubject = new Subject<RealtimeEvent>();
  readonly sceneEvents$: Observable<RealtimeEvent> = this.sceneEventsSubject.asObservable();
  private readonly agentEventsSubject = new Subject<AgentRealtimeEvent>();
  readonly agentEvents$: Observable<AgentRealtimeEvent> = this.agentEventsSubject.asObservable();
  private readonly validationEventsSubject = new Subject<RealtimeEvent>();
  readonly validationEvents$: Observable<RealtimeEvent> =
    this.validationEventsSubject.asObservable();

  private client: StompClientLike | null = null;
  private subscriptions: { unsubscribe(): void }[] = [];
  private projectId = '';
  private sceneId = '';
  private manualDisconnect = false;
  private readonly seenEventIds = new Set<string>();
  private readonly seenEventOrder: string[] = [];
  /** Highest revision seen while no scene was loaded yet (reload check on load). */
  private maxMissedRevision: number | null = null;
  private missedRestore = false;
  private readonly lastAgentEventAt = new Map<string, number>();

  isConnected(): boolean {
    return this.connectionState() === 'connected';
  }

  /** Milliseconds since the last agent event for a run (Infinity if none). */
  lastAgentEventAgeMs(runId: string): number {
    const at = this.lastAgentEventAt.get(runId);
    return at === undefined ? Number.POSITIVE_INFINITY : Date.now() - at;
  }

  /**
   * Connect (or reconnect with the same project/scene — a no-op when
   * already connected to the same context). Without a JWT there is
   * nothing to authenticate with, so the client is not started.
   */
  connect(projectId: string, sceneId: string): void {
    if (this.client && this.projectId === projectId && this.sceneId === sceneId) return;
    if (this.client) this.disconnect();
    this.projectId = projectId;
    this.sceneId = sceneId;
    this.manualDisconnect = false;
    if (!this.auth.token()) {
      this.connectionState.set('offline');
      return;
    }
    this.connectionState.set('connecting');
    const client = this.clientFactory({
      webSocketFactory: () => this.webSocketFactory(realtimeWsUrl()),
      connectHeaders: this.connectHeaders(),
      heartbeatIncoming: REALTIME_HEARTBEAT_MS,
      heartbeatOutgoing: REALTIME_HEARTBEAT_MS,
      reconnectDelay: REALTIME_RECONNECT_DELAY_MS,
      reconnectTimeMode: ReconnectionTimeMode.EXPONENTIAL,
      maxReconnectDelay: REALTIME_MAX_RECONNECT_DELAY_MS,
      onConnect: () => this.onConnected(),
      onStompError: (frame) => this.onStompError(frame),
      onWebSocketClose: () => this.onSocketClosed(),
      onDisconnect: () => this.onSocketClosed(),
      debug: () => undefined,
    });
    this.client = client;
    client.activate();
  }

  /** Unsubscribe, stop the client (no further reconnects), clear the lock. */
  disconnect(): void {
    this.manualDisconnect = true;
    this.unsubscribeAll();
    const client = this.client;
    this.client = null;
    this.projectId = '';
    this.sceneId = '';
    this.activeRun.set(null);
    this.connectionState.set('offline');
    void client?.deactivate();
  }

  /**
   * Called by the editor after the scene loads: if scene events arrived
   * while no scene was loaded, reload once when they carry a newer
   * revision (or a restore) — otherwise the loaded document is already
   * authoritative and nothing is re-fetched.
   */
  afterSceneLoaded(): void {
    const missed = this.maxMissedRevision;
    const restore = this.missedRestore;
    this.maxMissedRevision = null;
    this.missedRestore = false;
    if (restore || (missed !== null && missed > this.state.revision())) {
      void this.reloadAuthoritative();
    }
  }

  /**
   * Record a run status observed over REST (polling) or WS, so the
   * active-run lock reflects the latest known state. Terminal statuses
   * clear the lock for that run.
   */
  noteRunStatus(run: AgentRun): void {
    if (isAgentRunTerminal(run.status)) {
      if (this.activeRun()?.runId === run.id) this.activeRun.set(null);
      return;
    }
    this.activeRun.set({ runId: run.id, status: run.status });
  }

  ngOnDestroy(): void {
    this.disconnect();
    this.sceneEventsSubject.complete();
    this.agentEventsSubject.complete();
    this.validationEventsSubject.complete();
  }

  private connectHeaders(): Record<string, string> {
    const token = this.auth.token();
    return token ? { Authorization: `Bearer ${token}` } : {};
  }

  private onConnected(): void {
    this.connectionState.set('connected');
    this.unsubscribeAll();
    const base = `/topic/projects/${this.projectId}`;
    this.subscriptions = [
      this.subscribe(`${base}/scene-events`),
      this.subscribe(`${base}/agent-events`),
      this.subscribe(`${base}/validation-events`),
    ];
  }

  private subscribe(destination: string): { unsubscribe(): void } {
    const client = this.client;
    if (!client) return { unsubscribe: () => undefined };
    return client.subscribe(destination, (message) => this.onMessage(message.body));
  }

  private unsubscribeAll(): void {
    for (const sub of this.subscriptions) {
      try {
        sub.unsubscribe();
      } catch {
        // Unsubscribing a dead subscription must never break disconnect.
      }
    }
    this.subscriptions = [];
  }

  private onSocketClosed(): void {
    if (this.manualDisconnect || !this.client) {
      this.connectionState.set('offline');
      return;
    }
    // The library schedules the next attempt with exponential backoff;
    // refresh the auth header in case the token rotated while down.
    this.client.connectHeaders = this.connectHeaders();
    this.connectionState.set('reconnecting');
  }

  private onStompError(frame: unknown): void {
    const message =
      (isRecord(frame) ? asString(frame['message']) : undefined) ??
      (isRecord(frame) && isRecord(frame['headers']) ? asString(frame['headers']['message']) : undefined) ??
      '';
    if (/authoriz|jwt|token|unauthenticated/i.test(message)) {
      // A rejected CONNECT (bad/expired JWT) would otherwise retry
      // forever against a broker that will never accept it.
      this.manualDisconnect = true;
      this.connectionState.set('offline');
      void this.client?.deactivate();
      this.sync.showToast('Live updates stopped — your session may have expired. Sign in again to reconnect.', 'error');
    }
    // Any other broker error leaves the socket-close reconnect loop alone.
  }

  private onMessage(body: string): void {
    let event: RealtimeEvent;
    try {
      event = JSON.parse(body) as RealtimeEvent;
    } catch {
      return;
    }
    if (!event || typeof event.eventType !== 'string') return;
    if (event.projectId && event.projectId !== this.projectId) return;
    if (event.eventId) {
      if (this.seenEventIds.has(event.eventId)) return;
      this.seenEventIds.add(event.eventId);
      this.seenEventOrder.push(event.eventId);
      if (this.seenEventOrder.length > MAX_SEEN_EVENT_IDS) {
        const oldest = this.seenEventOrder.shift();
        if (oldest) this.seenEventIds.delete(oldest);
      }
    }
    if (SCENE_EVENT_TYPES.has(event.eventType)) {
      this.handleSceneEvent(event);
    } else if (event.eventType === 'VALIDATION_COMPLETED') {
      this.validationEventsSubject.next(event);
    } else if (AGENT_EVENT_TYPES.has(event.eventType)) {
      this.handleAgentEvent(event);
    }
    // Unknown event types are ignored (forward-compatible).
  }

  private handleSceneEvent(event: RealtimeEvent): void {
    this.sceneEventsSubject.next(event);
    if (event.sceneId && event.sceneId !== this.sceneId) return;
    if (!this.state.scene()) {
      if (typeof event.revision === 'number') {
        this.maxMissedRevision = Math.max(this.maxMissedRevision ?? -1, event.revision);
      }
      if (event.eventType === 'VERSION_RESTORED') this.missedRestore = true;
      return;
    }
    if (event.eventType === 'VERSION_RESTORED') {
      void this.reloadAuthoritative();
      return;
    }
    const revision = typeof event.revision === 'number' ? event.revision : null;
    const local = this.state.revision();
    if (revision === null || revision < local || revision > local + 1) {
      // Missing, stale, or gapped revision — never guess; reload.
      void this.reloadAuthoritative();
      return;
    }
    if (revision === local) return; // Own mutation echoed back — already applied.
    // revision === local + 1: apply exactly one object, never a full rebuild.
    switch (event.eventType) {
      case 'OBJECT_ADDED':
      case 'OBJECT_UPDATED': {
        const obj = asSceneObject(event.payload?.['object']);
        if (!obj) {
          void this.reloadAuthoritative();
          return;
        }
        this.state.applyRemoteObject(obj);
        this.state.applyServerRevision(revision);
        break;
      }
      case 'OBJECT_REMOVED': {
        const id = asString(event.objectId) ?? asString(event.payload?.['objectId']);
        if (!id) {
          void this.reloadAuthoritative();
          return;
        }
        this.state.removeRemoteObject(id);
        this.state.applyServerRevision(revision);
        break;
      }
      case 'SCENE_UPDATED':
      case 'SCENE_SAVED':
        this.state.applyServerRevision(revision);
        break;
    }
    // A remote edit moved the revision: the undo/redo history's
    // current-version pointer is stale, so re-seed it from the server
    // (best-effort; the stacks still address real version ids).
    void this.sync.noteRemoteRevision();
  }

  private handleAgentEvent(event: RealtimeEvent): void {
    const payload = isRecord(event.payload) ? event.payload : {};
    const runId = asString(event.runId) ?? asString(payload['runId']);
    if (!runId) return;
    const parsed: AgentRealtimeEvent = {
      eventType: event.eventType,
      runId,
      sceneId: event.sceneId,
      status: agentStatusFor(event.eventType) ?? asAgentStatus(payload['status']),
      toolCallCount: asNumber(payload['toolCallCount']),
      durationMs: asNumber(payload['durationMs']),
      summary: asString(payload['summary']),
      error: asString(payload['error']),
      toolName: asString(payload['toolName']),
      toolCallId: asString(payload['toolCallId']) ?? asString(payload['id']),
      toolStatus:
        payload['status'] === 'OK' || payload['status'] === 'ERROR'
          ? (payload['status'] as 'OK' | 'ERROR')
          : event.eventType === 'TOOL_FAILED'
            ? 'ERROR'
            : event.eventType === 'TOOL_COMPLETED'
              ? 'OK'
              : undefined,
      arguments: isRecord(payload['arguments']) ? payload['arguments'] : undefined,
      result: payload['result'],
    };
    this.lastAgentEventAt.set(runId, Date.now());
    if (parsed.status) {
      this.noteRunStatus({ id: runId, status: parsed.status } as AgentRun);
    }
    this.agentEventsSubject.next(parsed);
  }

  private async reloadAuthoritative(): Promise<void> {
    try {
      // Reload + rebuild the undo/redo stacks: the scene changed
      // outside this client (or a restore landed), so the stacks must
      // reflect the new history. Our own undo/redo restore suppresses
      // the reseed once via the sync service (see there).
      await this.sync.reloadSceneAndReseedHistory();
    } catch {
      this.sync.showToast('A live update arrived, but the latest scene could not be loaded.', 'error');
    }
  }
}

function asAgentStatus(value: unknown): AgentRunStatus | undefined {
  if (typeof value !== 'string') return undefined;
  const statuses: readonly string[] = [
    'QUEUED',
    'RUNNING',
    'VALIDATING',
    'COMPLETED',
    'FAILED',
    'CANCELLED',
    'PARTIALLY_COMPLETED',
  ];
  return (statuses as readonly string[]).includes(value) ? (value as AgentRunStatus) : undefined;
}
