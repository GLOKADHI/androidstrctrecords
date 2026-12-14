/**
 * StrictRecords Desktop / React Navigation Responsiveness & Budget Service
 *
 * Implements the 15-second non-destructive initial loading budget, stale-while-revalidate
 * caching, in-flight GET request deduplication, outgoing callback disposal, scroll/filter
 * preservation, and 20-item history pagination without aborting background uploads/sync.
 */

export const INITIAL_LOAD_BUDGET_MS = 15_000;
export const DEFAULT_DEDUP_COOLDOWN_MS = 2_500;
export const DEFAULT_HISTORY_PAGE_SIZE = 20;

export type DependencySource =
  | 'FIREBASE'
  | 'LOCAL_AI'
  | 'BACKEND_API'
  | 'NETWORK'
  | 'LOCAL_STORAGE';

export type NavigationLoadPhase =
  | 'IDLE'
  | 'RENDERING_SKELETON'
  | 'RENDERING_CACHED_REFRESHING'
  | 'FRESH_LOADED'
  | 'STILL_LOADING_IN_BACKGROUND'
  | 'TIMED_OUT_WAITING_FOR_FIREBASE'
  | 'TIMED_OUT_WAITING_FOR_LOCAL_AI'
  | 'TIMED_OUT_WAITING_FOR_BACKEND_API'
  | 'TIMED_OUT_WAITING_FOR_NETWORK'
  | 'TIMED_OUT_WAITING_FOR_LOCAL_STORAGE'
  | 'LOAD_ERROR';

export interface TrackedDependency {
  key: string;
  source: DependencySource;
  description: string;
  startedAtMs: number;
  isBackgroundSafeTask: boolean;
  resolved: boolean;
  errorMessage?: string;
}

export interface DestinationBudgetSnapshot {
  destination: string;
  generation: number;
  phase: NavigationLoadPhase;
  hasCachedContent: boolean;
  freshDataArrived: boolean;
  isBudgetExceeded: boolean;
  elapsedMs: number;
  budgetMs: number;
  pendingSources: DependencySource[];
  slowDependencyPrimary: DependencySource | null;
  diagnosticMessage: string;
  canRetry: boolean;
  backgroundTasksRunningCount: number;
  backgroundTasksAbortedCount: number;
}

export interface SavedDestinationUiState {
  scrollTop: number;
  primaryFilter: string;
  filters: Record<string, string>;
  loadedPages: number;
  updatedAtMs: number;
}

export interface PaginatedSlice<T> {
  items: T[];
  totalCount: number;
  loadedPages: number;
  hasMore: boolean;
  remainingCount: number;
}

interface InternalSession {
  destination: string;
  generation: number;
  startedAtMs: number;
  hasCachedContent: boolean;
  freshDataArrived: boolean;
  budgetExpired: boolean;
  fatalError?: string;
  dependencies: Map<string, TrackedDependency>;
  listeners: Set<(snapshot: DestinationBudgetSnapshot) => void>;
  timerId?: ReturnType<typeof setTimeout>;
  retryAction?: () => void;
}

export class NavigationBudgetCoordinator {
  private readonly budgetMs: number;
  private readonly nowProvider: () => number;
  private generationSeq = 0;
  private sessions = new Map<string, InternalSession>();
  private cachedPayloads = new Map<string, { payload: unknown; cachedAtMs: number; ttlMs: number }>();
  private uiStates = new Map<string, SavedDestinationUiState>();
  private disposables = new Map<string, Set<() => void>>();
  private inFlightRequests = new Map<string, Promise<unknown>>();
  private recentRequests = new Map<string, { value: unknown; completedAtMs: number }>();
  private backgroundSafeTasks = new Map<string, TrackedDependency>();
  private abortedBackgroundCount = 0;

  constructor(budgetMs: number = INITIAL_LOAD_BUDGET_MS, nowProvider: () => number = () => Date.now()) {
    this.budgetMs = budgetMs;
    this.nowProvider = nowProvider;
  }

  private norm(destination: string): string {
    return destination.trim().toLowerCase();
  }

  beginNavigation(
    destination: string,
    options: {
      hasCachedData?: boolean;
      onRetry?: () => void;
      onStateChanged?: (snap: DestinationBudgetSnapshot) => void;
    } = {}
  ): DestinationBudgetSnapshot {
    const key = this.norm(destination);
    const prev = this.sessions.get(key);
    if (prev?.timerId) {
      clearTimeout(prev.timerId);
    }

    const gen = ++this.generationSeq;
    const hasCached = Boolean(options.hasCachedData || this.cachedPayloads.has(key));
    const session: InternalSession = {
      destination: key,
      generation: gen,
      startedAtMs: this.nowProvider(),
      hasCachedContent: hasCached,
      freshDataArrived: false,
      budgetExpired: false,
      dependencies: new Map(),
      listeners: new Set(options.onStateChanged ? [options.onStateChanged] : []),
      retryAction: options.onRetry,
    };
    this.sessions.set(key, session);

    session.timerId = setTimeout(() => {
      const current = this.sessions.get(key);
      if (!current || current.generation !== gen || current.freshDataArrived) return;
      current.budgetExpired = true;
      this.notify(current);
    }, this.budgetMs);

    const snap = this.computeSnapshot(session);
    this.notify(session, snap);
    return snap;
  }

  registerDependency(
    destination: string,
    source: DependencySource,
    dependencyKey: string,
    description: string,
    isBackgroundSafeTask: boolean = false
  ): DestinationBudgetSnapshot | null {
    const key = this.norm(destination);
    const tracked: TrackedDependency = {
      key: dependencyKey,
      source,
      description,
      startedAtMs: this.nowProvider(),
      isBackgroundSafeTask,
      resolved: false,
    };
    if (isBackgroundSafeTask) {
      this.backgroundSafeTasks.set(`${key}:${dependencyKey}`, tracked);
    }
    const session = this.sessions.get(key);
    if (!session) return null;
    session.dependencies.set(dependencyKey, tracked);
    return this.notify(session);
  }

  markDependencyResolved(destination: string, dependencyKey: string): DestinationBudgetSnapshot | null {
    const key = this.norm(destination);
    this.backgroundSafeTasks.delete(`${key}:${dependencyKey}`);
    const session = this.sessions.get(key);
    if (!session) return null;
    const dep = session.dependencies.get(dependencyKey);
    if (dep) {
      dep.resolved = true;
      dep.errorMessage = undefined;
    }
    const allResolved =
      session.dependencies.size > 0 &&
      Array.from(session.dependencies.values()).every((d) => d.resolved);
    if (allResolved && !session.fatalError) {
      session.freshDataArrived = true;
      session.budgetExpired = false;
      if (session.timerId) clearTimeout(session.timerId);
    }
    return this.notify(session);
  }

  markFreshDataLoaded(destination: string, cachePayload?: unknown, ttlMs: number = 30_000): DestinationBudgetSnapshot | null {
    const key = this.norm(destination);
    if (cachePayload !== undefined) {
      this.cachedPayloads.set(key, {
        payload: cachePayload,
        cachedAtMs: this.nowProvider(),
        ttlMs,
      });
    }
    const session = this.sessions.get(key);
    if (!session) return null;
    session.freshDataArrived = true;
    session.budgetExpired = false;
    session.fatalError = undefined;
    if (session.timerId) {
      clearTimeout(session.timerId);
      session.timerId = undefined;
    }
    return this.notify(session);
  }

  markDependencyFailed(
    destination: string,
    dependencyKey: string,
    source: DependencySource,
    errorMessage: string
  ): DestinationBudgetSnapshot | null {
    const key = this.norm(destination);
    this.backgroundSafeTasks.delete(`${key}:${dependencyKey}`);
    const session = this.sessions.get(key);
    if (!session) return null;
    const prev = session.dependencies.get(dependencyKey);
    session.dependencies.set(dependencyKey, {
      key: dependencyKey,
      source,
      description: prev?.description ?? source,
      startedAtMs: prev?.startedAtMs ?? this.nowProvider(),
      isBackgroundSafeTask: prev?.isBackgroundSafeTask ?? false,
      resolved: false,
      errorMessage,
    });
    session.fatalError = errorMessage;
    session.freshDataArrived = false;
    return this.notify(session);
  }

  retryDestination(destination: string): DestinationBudgetSnapshot | null {
    const key = this.norm(destination);
    const prev = this.sessions.get(key);
    if (!prev) return null;
    if (prev.timerId) clearTimeout(prev.timerId);
    const snap = this.beginNavigation(key, {
      hasCachedData: prev.hasCachedContent,
      onRetry: prev.retryAction,
    });
    const next = this.sessions.get(key);
    if (next) {
      for (const [depKey, dep] of prev.dependencies.entries()) {
        if (!dep.resolved) {
          next.dependencies.set(depKey, { ...dep, errorMessage: undefined });
        }
      }
      for (const l of prev.listeners) {
        next.listeners.add(l);
      }
    }
    prev.retryAction?.();
    return snap;
  }

  onNavigateAway(destination: string, uiState?: Partial<SavedDestinationUiState>): void {
    const key = this.norm(destination);
    if (uiState) {
      const existing = this.uiStates.get(key);
      this.uiStates.set(key, {
        scrollTop: uiState.scrollTop ?? existing?.scrollTop ?? 0,
        primaryFilter: uiState.primaryFilter ?? existing?.primaryFilter ?? 'ALL',
        filters: uiState.filters ?? existing?.filters ?? {},
        loadedPages: uiState.loadedPages ?? existing?.loadedPages ?? 1,
        updatedAtMs: this.nowProvider(),
      });
    }
    const session = this.sessions.get(key);
    if (session) {
      if (session.timerId) {
        clearTimeout(session.timerId);
        session.timerId = undefined;
      }
      session.listeners.clear();
    }
    const disposers = this.disposables.get(key);
    if (disposers) {
      for (const fn of disposers) {
        try {
          fn();
        } catch {
          // keep disposing remaining callbacks
        }
      }
      this.disposables.delete(key);
    }
  }

  registerDisposable(destination: string, dispose: () => void): void {
    const key = this.norm(destination);
    if (!this.disposables.has(key)) {
      this.disposables.set(key, new Set());
    }
    this.disposables.get(key)!.add(dispose);
  }

  getSavedUiState(destination: string): SavedDestinationUiState | undefined {
    return this.uiStates.get(this.norm(destination));
  }

  getCachedPayload<T>(destination: string): { payload: T; isStale: boolean } | null {
    const entry = this.cachedPayloads.get(this.norm(destination));
    if (!entry) return null;
    const isStale = this.nowProvider() - entry.cachedAtMs >= entry.ttlMs;
    return { payload: entry.payload as T, isStale };
  }

  async deduplicatedFetch<T>(
    key: string,
    fetcher: () => Promise<T>,
    cooldownMs: number = DEFAULT_DEDUP_COOLDOWN_MS,
    forceRefresh: boolean = false
  ): Promise<T> {
    const now = this.nowProvider();
    if (!forceRefresh) {
      const cached = this.recentRequests.get(key);
      if (cached && now - cached.completedAtMs < cooldownMs) {
        return cached.value as T;
      }
    }
    const existing = this.inFlightRequests.get(key);
    if (existing) {
      return existing as Promise<T>;
    }
    const promise = fetcher()
      .then((res) => {
        this.recentRequests.set(key, { value: res, completedAtMs: this.nowProvider() });
        return res;
      })
      .finally(() => {
        this.inFlightRequests.delete(key);
      });
    this.inFlightRequests.set(key, promise);
    return promise;
  }

  paginateItems<T>(
    items: readonly T[],
    loadedPages: number = 1,
    pageSize: number = DEFAULT_HISTORY_PAGE_SIZE
  ): PaginatedSlice<T> {
    const safePages = Math.max(1, Math.floor(loadedPages));
    const safeSize = Math.max(1, Math.floor(pageSize));
    const visibleEnd = Math.min(items.length, safePages * safeSize);
    const remainingCount = Math.max(0, items.length - visibleEnd);
    return {
      items: items.slice(0, visibleEnd),
      totalCount: items.length,
      loadedPages: safePages,
      hasMore: remainingCount > 0,
      remainingCount,
    };
  }

  getSnapshot(destination: string): DestinationBudgetSnapshot | null {
    const session = this.sessions.get(this.norm(destination));
    return session ? this.computeSnapshot(session) : null;
  }

  getAbortedBackgroundTaskCount(): number {
    return this.abortedBackgroundCount;
  }

  private notify(
    session: InternalSession,
    precomputed?: DestinationBudgetSnapshot
  ): DestinationBudgetSnapshot {
    const snap = precomputed ?? this.computeSnapshot(session);
    for (const listener of session.listeners) {
      try {
        listener(snap);
      } catch {
        // ignore listener error
      }
    }
    return snap;
  }

  private computeSnapshot(session: InternalSession): DestinationBudgetSnapshot {
    const elapsedMs = Math.max(0, this.nowProvider() - session.startedAtMs);
    const unresolved = Array.from(session.dependencies.values()).filter((d) => !d.resolved);
    const pendingSources = Array.from(new Set(unresolved.map((d) => d.source)));
    const primarySlow: DependencySource | null = pendingSources.includes('NETWORK')
      ? 'NETWORK'
      : pendingSources.includes('FIREBASE')
      ? 'FIREBASE'
      : pendingSources.includes('LOCAL_AI')
      ? 'LOCAL_AI'
      : pendingSources.includes('BACKEND_API')
      ? 'BACKEND_API'
      : pendingSources[0] ?? null;

    const isBudgetExceeded =
      !session.freshDataArrived && (session.budgetExpired || elapsedMs >= this.budgetMs);

    let phase: NavigationLoadPhase = session.hasCachedContent
      ? 'RENDERING_CACHED_REFRESHING'
      : 'RENDERING_SKELETON';

    if (session.freshDataArrived) {
      phase = 'FRESH_LOADED';
    } else if (isBudgetExceeded) {
      if (unresolved.length > 0 && unresolved.every((d) => d.isBackgroundSafeTask)) {
        phase = 'STILL_LOADING_IN_BACKGROUND';
      } else if (primarySlow === 'NETWORK') {
        phase = 'TIMED_OUT_WAITING_FOR_NETWORK';
      } else if (primarySlow === 'FIREBASE') {
        phase = 'TIMED_OUT_WAITING_FOR_FIREBASE';
      } else if (primarySlow === 'LOCAL_AI') {
        phase = 'TIMED_OUT_WAITING_FOR_LOCAL_AI';
      } else if (primarySlow === 'BACKEND_API') {
        phase = 'TIMED_OUT_WAITING_FOR_BACKEND_API';
      } else if (primarySlow === 'LOCAL_STORAGE') {
        phase = 'TIMED_OUT_WAITING_FOR_LOCAL_STORAGE';
      } else {
        phase = 'STILL_LOADING_IN_BACKGROUND';
      }
    } else if (session.fatalError) {
      phase = 'LOAD_ERROR';
    }

    const depSummary = unresolved.length
      ? unresolved.map((d) => `${d.source}: ${d.description}`).join(', ')
      : primarySlow ?? 'background refresh';

    const diagnosticMessage = session.freshDataArrived
      ? `Fresh data verified (${elapsedMs} ms).`
      : isBudgetExceeded
      ? `${phase} (${Math.max(1, Math.round(elapsedMs / 1000))}s) — Slow dependency: ${depSummary}. Background tasks remain active.`
      : session.fatalError
      ? `Refresh failed: ${session.fatalError}`
      : 'Loading destination data asynchronously…';

    return {
      destination: session.destination,
      generation: session.generation,
      phase,
      hasCachedContent: session.hasCachedContent,
      freshDataArrived: session.freshDataArrived,
      isBudgetExceeded,
      elapsedMs,
      budgetMs: this.budgetMs,
      pendingSources,
      slowDependencyPrimary: primarySlow,
      diagnosticMessage,
      canRetry: isBudgetExceeded || phase === 'LOAD_ERROR',
      backgroundTasksRunningCount: this.backgroundSafeTasks.size,
      backgroundTasksAbortedCount: this.abortedBackgroundCount,
    };
  }
}

export const sharedNavigationBudget = new NavigationBudgetCoordinator();
