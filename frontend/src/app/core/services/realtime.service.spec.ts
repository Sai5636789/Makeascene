import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { of } from 'rxjs';
import { ReconnectionTimeMode } from '@stomp/stompjs';
import {
  AgentRealtimeEvent,
  REALTIME_CLIENT_FACTORY,
  REALTIME_MAX_RECONNECT_DELAY_MS,
  REALTIME_RECONNECT_DELAY_MS,
  REALTIME_WEBSOCKET_FACTORY,
  RealtimeEvent,
  RealtimeService,
  StompClientLike,
  StompClientOptions,
} from './realtime.service';
import { ApiService } from './api.service';
import { SceneStateService } from './scene-state.service';
import { SceneSyncService } from './scene-sync.service';
import { newEmptyScene, Scene, SceneObject } from '../models/scene';

const PROJECT_ID = 'project-1';
const SCENE_ID = '00000000-0000-4000-8000-000000000001';
const TOKEN = 'test-jwt-token';

function box(id: string, x = 0): SceneObject {
  return {
    id,
    name: `Box ${id}`,
    type: 'box',
    position: [x, 0.5, 0],
    rotation: [0, 0, 0],
    scale: [1, 1, 1],
    dimensions: { width: 1, height: 1, depth: 1 },
    material: { color: '#4a90d9', metalness: 0.1, roughness: 0.7, opacity: 1 },
    visible: true,
  };
}

function sceneWith(...objects: SceneObject[]): Scene {
  const scene = newEmptyScene(SCENE_ID, 'Test Scene');
  scene.objects = objects;
  scene.revision = 0;
  return scene;
}

function envelope(overrides: Partial<RealtimeEvent> = {}): RealtimeEvent {
  return {
    eventId: 'evt-1',
    eventType: 'OBJECT_ADDED',
    projectId: PROJECT_ID,
    sceneId: SCENE_ID,
    revision: 1,
    timestamp: '2026-11-30T00:00:00Z',
    payload: { object: box('box-2', 2) },
    ...overrides,
  };
}

/** Controllable stand-in for the @stomp/stompjs Client. */
interface StubClient extends StompClientLike {
  options: StompClientOptions | null;
  activateCalls: number;
  deactivateCalls: number;
  subscriptions: Map<string, (message: { body: string }) => void>;
  unsubscribed: string[];
  triggerConnect(): void;
  triggerClose(): void;
  triggerStompError(message: string): void;
  deliver(destination: string, event: RealtimeEvent): void;
}

function createStubClient(): StubClient {
  const stub = {
    connected: false,
    connectHeaders: {} as Record<string, string>,
    options: null as StompClientOptions | null,
    activateCalls: 0,
    deactivateCalls: 0,
    subscriptions: new Map<string, (message: { body: string }) => void>(),
    unsubscribed: [] as string[],
    activate(): void {
      stub.activateCalls += 1;
    },
    deactivate(): Promise<void> {
      stub.deactivateCalls += 1;
      return Promise.resolve();
    },
    subscribe(destination: string, callback: (message: { body: string }) => void) {
      stub.subscriptions.set(destination, callback);
      return {
        unsubscribe(): void {
          stub.subscriptions.delete(destination);
          stub.unsubscribed.push(destination);
        },
      };
    },
    triggerConnect(): void {
      stub.connected = true;
      stub.options?.onConnect();
    },
    triggerClose(): void {
      stub.connected = false;
      stub.options?.onWebSocketClose();
    },
    triggerStompError(message: string): void {
      stub.options?.onStompError({ message, headers: { message } });
    },
    deliver(destination: string, event: RealtimeEvent): void {
      stub.subscriptions.get(destination)?.({ body: JSON.stringify(event) });
    },
  } as StubClient;
  return stub;
}

function setup(withToken = true) {
  if (withToken) localStorage.setItem('scenemind_token', TOKEN);
  const stub = createStubClient();
  const api = {
    getScene: vi.fn(() => of(sceneWith(box('box-1')))),
  };
  TestBed.configureTestingModule({
    providers: [
      { provide: ApiService, useValue: api },
      { provide: REALTIME_CLIENT_FACTORY, useValue: (options: StompClientOptions) => {
        stub.options = options;
        stub.connectHeaders = options.connectHeaders;
        return stub;
      } },
    ],
  });
  const service = TestBed.inject(RealtimeService);
  const state = TestBed.inject(SceneStateService);
  const sync = TestBed.inject(SceneSyncService);
  sync.setContext(PROJECT_ID, SCENE_ID);
  state.loadScene(sceneWith(box('box-1')));
  return { service, state, sync, stub, api };
}

describe('RealtimeService', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    localStorage.clear();
  });

  it('connects with the JWT CONNECT header, heartbeats, and exponential backoff', () => {
    const { service, stub } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    expect(stub.activateCalls).toBe(1);
    expect(stub.connectHeaders).toEqual({ Authorization: `Bearer ${TOKEN}` });
    expect(stub.options?.heartbeatIncoming).toBe(10_000);
    expect(stub.options?.heartbeatOutgoing).toBe(10_000);
    expect(stub.options?.reconnectDelay).toBe(REALTIME_RECONNECT_DELAY_MS);
    expect(stub.options?.reconnectTimeMode).toBe(ReconnectionTimeMode.EXPONENTIAL);
    expect(stub.options?.maxReconnectDelay).toBe(REALTIME_MAX_RECONNECT_DELAY_MS);
    expect(service.connectionState()).toBe('connecting');
    stub.triggerConnect();
    expect(service.connectionState()).toBe('connected');
    expect([...stub.subscriptions.keys()]).toEqual([
      `/topic/projects/${PROJECT_ID}/scene-events`,
      `/topic/projects/${PROJECT_ID}/agent-events`,
      `/topic/projects/${PROJECT_ID}/validation-events`,
    ]);
  });

  it('does not start the client without a JWT', () => {
    const { service, stub } = setup(false);
    service.connect(PROJECT_ID, SCENE_ID);
    expect(stub.activateCalls).toBe(0);
    expect(service.connectionState()).toBe('offline');
  });

  it('applies OBJECT_ADDED incrementally at revision local+1 without reloading', () => {
    const { service, state, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    state.select('box-1');
    stub.deliver(`/topic/projects/${PROJECT_ID}/scene-events`, envelope());
    expect(state.objects().map((o) => o.id)).toEqual(['box-1', 'box-2']);
    expect(state.revision()).toBe(1);
    expect(state.selectedId()).toBe('box-1');
    expect(api.getScene).not.toHaveBeenCalled();
  });

  it('dedupes an event delivered twice with the same eventId', () => {
    const { service, state, stub } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    const event = envelope();
    stub.deliver(`/topic/projects/${PROJECT_ID}/scene-events`, event);
    stub.deliver(`/topic/projects/${PROJECT_ID}/scene-events`, event);
    expect(state.objects().filter((o) => o.id === 'box-2')).toHaveLength(1);
    expect(state.revision()).toBe(1);
  });

  it('applies OBJECT_UPDATED and OBJECT_REMOVED incrementally', () => {
    const { service, state, stub } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-upd', eventType: 'OBJECT_UPDATED', revision: 1, payload: { object: box('box-1', 3) } }),
    );
    expect(state.objects().find((o) => o.id === 'box-1')?.position[0]).toBe(3);
    expect(state.revision()).toBe(1);
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-del', eventType: 'OBJECT_REMOVED', revision: 2, objectId: 'box-1', payload: {} }),
    );
    expect(state.objects().map((o) => o.id)).toEqual([]);
    expect(state.revision()).toBe(2);
  });

  it('ignores an event whose revision equals the local revision (own echo)', () => {
    const { service, state, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-echo', revision: 0, payload: { object: box('box-2', 2) } }),
    );
    expect(state.objects().map((o) => o.id)).toEqual(['box-1']);
    expect(api.getScene).not.toHaveBeenCalled();
  });

  it('reloads the authoritative scene on a revision gap', () => {
    const { service, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-gap', revision: 3 }),
    );
    expect(api.getScene).toHaveBeenCalledTimes(1);
  });

  it('reloads on a missing revision and on VERSION_RESTORED', () => {
    const { service, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-norev', revision: undefined }),
    );
    expect(api.getScene).toHaveBeenCalledTimes(1);
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-restore', eventType: 'VERSION_RESTORED', revision: 1 }),
    );
    expect(api.getScene).toHaveBeenCalledTimes(2);
  });

  it('adopts the revision on SCENE_SAVED without touching objects', () => {
    const { service, state, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-saved', eventType: 'SCENE_SAVED', revision: 1, payload: {} }),
    );
    expect(state.revision()).toBe(1);
    expect(state.objects().map((o) => o.id)).toEqual(['box-1']);
    expect(api.getScene).not.toHaveBeenCalled();
  });

  it('reloads instead of applying when an object payload is missing', () => {
    const { service, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-bad', payload: {} }),
    );
    expect(api.getScene).toHaveBeenCalledTimes(1);
  });

  it('ignores events for another project or scene', () => {
    const { service, state, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-other', projectId: 'other-project' }),
    );
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-other-scene', sceneId: '00000000-0000-4000-8000-000000000099' }),
    );
    expect(state.objects()).toHaveLength(1);
    expect(api.getScene).not.toHaveBeenCalled();
  });

  it('tracks agent runs: AGENT_STARTED sets the lock, AGENT_COMPLETED clears it', () => {
    const { service, stub } = setup();
    const seen: AgentRealtimeEvent[] = [];
    service.agentEvents$.subscribe((event) => seen.push(event));
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/agent-events`,
      envelope({ eventId: 'evt-a1', eventType: 'AGENT_STARTED', runId: 'run-1', revision: undefined, payload: {} }),
    );
    expect(service.agentRunActive()).toBe(true);
    expect(service.activeRun()).toEqual({ runId: 'run-1', status: 'RUNNING' });
    expect(seen).toHaveLength(1);
    expect(seen[0].status).toBe('RUNNING');
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/agent-events`,
      envelope({
        eventId: 'evt-a2',
        eventType: 'AGENT_COMPLETED',
        runId: 'run-1',
        revision: undefined,
        payload: { summary: 'Done', toolCallCount: 2 },
      }),
    );
    expect(service.agentRunActive()).toBe(false);
    expect(service.activeRun()).toBeNull();
    expect(seen[1].status).toBe('COMPLETED');
    expect(seen[1].summary).toBe('Done');
  });

  it('emits tool events with their final status', () => {
    const { service, stub } = setup();
    const seen: AgentRealtimeEvent[] = [];
    service.agentEvents$.subscribe((event) => seen.push(event));
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/agent-events`,
      envelope({
        eventId: 'evt-t1',
        eventType: 'TOOL_COMPLETED',
        runId: 'run-1',
        revision: undefined,
        payload: { toolName: 'create_room', toolCallId: 'tool-1', status: 'OK', durationMs: 120 },
      }),
    );
    expect(seen).toHaveLength(1);
    expect(seen[0].toolName).toBe('create_room');
    expect(seen[0].toolStatus).toBe('OK');
    expect(seen[0].durationMs).toBe(120);
  });

  it('re-subscribes on reconnect and applies events after the socket recovers', () => {
    const { service, state, stub, api } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(`/topic/projects/${PROJECT_ID}/scene-events`, envelope());
    expect(state.objects().map((o) => o.id)).toEqual(['box-1', 'box-2']);
    stub.triggerClose();
    expect(service.connectionState()).toBe('reconnecting');
    // The library reconnects and onConnect re-establishes all three topics.
    stub.triggerConnect();
    expect(service.connectionState()).toBe('connected');
    expect([...stub.subscriptions.keys()]).toEqual([
      `/topic/projects/${PROJECT_ID}/scene-events`,
      `/topic/projects/${PROJECT_ID}/agent-events`,
      `/topic/projects/${PROJECT_ID}/validation-events`,
    ]);
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-after-reconnect', eventType: 'OBJECT_UPDATED', revision: 2, payload: { object: box('box-2', 5) } }),
    );
    expect(state.objects().find((o) => o.id === 'box-2')?.position[0]).toBe(5);
    expect(state.revision()).toBe(2);
    expect(api.getScene).not.toHaveBeenCalled();
  });

  it('still dedupes an eventId seen before a disconnect after reconnecting', () => {
    const { service, state, stub } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    const event = envelope();
    stub.deliver(`/topic/projects/${PROJECT_ID}/scene-events`, event);
    stub.triggerClose();
    stub.triggerConnect();
    stub.deliver(`/topic/projects/${PROJECT_ID}/scene-events`, event);
    expect(state.objects().filter((o) => o.id === 'box-2')).toHaveLength(1);
    expect(state.revision()).toBe(1);
  });

  it('reports reconnecting on an unexpected close and offline on disconnect', () => {
    const { service, stub } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.triggerClose();
    expect(service.connectionState()).toBe('reconnecting');
    service.disconnect();
    expect(service.connectionState()).toBe('offline');
    expect(stub.deactivateCalls).toBe(1);
    expect(stub.unsubscribed).toHaveLength(3);
  });

  it('stops the client on a STOMP ERROR naming authorization', () => {
    const { service, stub } = setup();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.triggerStompError('Invalid JWT on STOMP CONNECT');
    expect(service.connectionState()).toBe('offline');
    expect(stub.deactivateCalls).toBe(1);
  });

  it('reloads once after load when events arrived before any scene was loaded', async () => {
    const { service, state, stub, api } = setup();
    state.clear();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-early', revision: 4 }),
    );
    expect(api.getScene).not.toHaveBeenCalled();
    state.loadScene(sceneWith(box('box-1')));
    service.afterSceneLoaded();
    expect(api.getScene).toHaveBeenCalledTimes(1);
    await Promise.resolve();
  });

  it('does not reload after load when the missed revision is not newer', () => {
    const { service, state, stub, api } = setup();
    state.clear();
    service.connect(PROJECT_ID, SCENE_ID);
    stub.triggerConnect();
    stub.deliver(
      `/topic/projects/${PROJECT_ID}/scene-events`,
      envelope({ eventId: 'evt-early', revision: 0 }),
    );
    state.loadScene(sceneWith(box('box-1')));
    service.afterSceneLoaded();
    expect(api.getScene).not.toHaveBeenCalled();
  });
});

/** Minimal WebSocket stand-in that the real @stomp/stompjs Client can drive. */
class FakeWebSocket {
  static instances: FakeWebSocket[] = [];
  readonly url: string;
  readyState = 0;
  binaryType = 'arraybuffer';
  onopen: ((ev?: unknown) => unknown) | null = null;
  onmessage: ((ev: { data: string }) => unknown) | null = null;
  onclose: ((ev?: unknown) => unknown) | null = null;
  onerror: ((ev: unknown) => unknown) | null = null;
  readonly sent: string[] = [];

  constructor(url: string) {
    this.url = url;
    FakeWebSocket.instances.push(this);
  }

  open(): void {
    this.readyState = 1;
    this.onopen?.({});
  }

  receive(data: string): void {
    this.onmessage?.({ data });
  }

  close(): void {
    this.readyState = 3;
    this.onclose?.({});
  }

  send(data: string): void {
    this.sent.push(data);
  }
}

describe('RealtimeService with the real STOMP client', () => {
  beforeEach(() => {
    localStorage.clear();
    FakeWebSocket.instances = [];
  });

  afterEach(() => {
    localStorage.clear();
  });

  it('sends CONNECT with the JWT, subscribes, and applies a MESSAGE frame', async () => {
    localStorage.setItem('scenemind_token', TOKEN);
    const api = { getScene: vi.fn(() => of(sceneWith(box('box-1')))) };
    TestBed.configureTestingModule({
      providers: [
        { provide: ApiService, useValue: api },
        {
          provide: REALTIME_WEBSOCKET_FACTORY,
          useValue: (url: string) => new FakeWebSocket(url) as unknown,
        },
      ],
    });
    const service = TestBed.inject(RealtimeService);
    const state = TestBed.inject(SceneStateService);
    const sync = TestBed.inject(SceneSyncService);
    sync.setContext(PROJECT_ID, SCENE_ID);
    state.loadScene(sceneWith(box('box-1')));
    service.connect(PROJECT_ID, SCENE_ID);
    // stompjs creates the socket asynchronously (await beforeConnect).
    await new Promise((resolve) => setTimeout(resolve, 0));

    expect(FakeWebSocket.instances).toHaveLength(1);
    const socket = FakeWebSocket.instances[0];
    expect(socket.url).toBe('ws://localhost:8080/ws');
    socket.open();
    await new Promise((resolve) => setTimeout(resolve, 0));
    // CONNECT frame carries the JWT the backend requires on CONNECT.
    expect(socket.sent).toHaveLength(1);
    expect(socket.sent[0]).toContain('CONNECT');
    expect(socket.sent[0]).toContain(`Authorization:Bearer ${TOKEN}`);

    socket.receive('CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\x00');
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(service.connectionState()).toBe('connected');
    const subscribes = socket.sent.filter((frame) => frame.startsWith('SUBSCRIBE'));
    expect(subscribes).toHaveLength(3);
    expect(subscribes.some((f) => f.includes(`/topic/projects/${PROJECT_ID}/scene-events`))).toBe(true);

    const sceneSub = subscribes.find((f) => f.includes('scene-events')) as string;
    const subId = (sceneSub.match(/^id:(.+)$/m) as RegExpMatchArray)[1].trim();
    const body = JSON.stringify(envelope());
    socket.receive(
      `MESSAGE\nsubscription:${subId}\nmessage-id:msg-1\ndestination:/topic/projects/${PROJECT_ID}/scene-events\n\n${body}\x00`,
    );
    expect(state.objects().map((o) => o.id)).toEqual(['box-1', 'box-2']);
    expect(state.revision()).toBe(1);
    expect(api.getScene).not.toHaveBeenCalled();
    service.disconnect();
  });
});
