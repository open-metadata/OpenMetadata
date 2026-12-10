/*
 *  Copyright 2022 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import type { AxiosInstance } from 'axios';
import {
  EXPIRY_THRESHOLD_MILLES,
  extractDetailsFromToken,
} from '../../AuthProvider.util';
import { getOidcToken, setOidcTokenStrict } from '../../SwTokenStorageUtils';
import { CrossTabLock, LockTimeoutError } from './CrossTabLock';
import { TypedEventBus } from './eventBus';
import { ProactiveTimer } from './ProactiveTimer';
import { hasEverSignedOut, hasSignedOutSince } from './ReauthGuard';
import { RefreshQueue } from './RefreshQueue';
import type {
  AuthCoordinatorEvent,
  EventPayloadMap,
  Renewer,
  RenewResult,
  Unsubscribe,
} from './types';
import { VisibilityWatcher } from './VisibilityWatcher';

type IsRefreshable = (status: number, url: string, body: unknown) => boolean;

const LOCK_NAME = 'om-refresh';
const CHANNEL_NAME = 'om-auth';
// AuthProvider's mount effect (fetchAuthConfig round-trip + lazy authenticator
// chunk) registers the renewer asynchronously, while initializeAuthState can
// call ensureFreshToken() synchronously on cold load right after mount. Wait
// briefly for that registration instead of failing the race immediately.
const RENEWER_WAIT_TIMEOUT_MS = 5_000;
// One retry is enough to serialise a "leader failed / timed out" recovery
// across every backgrounded tab: exactly one of the racing followers wins
// the freed lock and refreshes; the rest observe its broadcast. A second
// consecutive failure escalates to `refresh-failed` so the interceptor
// can force the sign-out path instead of spinning against a broken IdP.
const MAX_RECOVERY_ATTEMPTS = 1;

const MAX_PER_REQUEST_RETRIES = 2;
const MAX_REFRESH_CYCLES_PER_WINDOW = 3;
const REFRESH_WINDOW_MS = 30_000;
const REFRESH_FAILED_EVENT: AuthCoordinatorEvent = 'refresh-failed';

// A sign-out started while the refresh was in flight. Not a refresh failure:
// the session was ended on purpose, so nothing may recover it.
class SignedOutDuringRefreshError extends Error {
  constructor() {
    super('Signed out during token refresh');
    this.name = 'SignedOutDuringRefreshError';
  }
}

export class AuthCoordinator {
  private renewer: Renewer | null = null;
  private inflight: Promise<string> | null = null;
  private refreshCycleTimestamps: number[] = [];
  // The most recently minted access token — updated on every
  // successful refresh HERE (via applyRefreshed) AND from sibling
  // tabs (via CrossTabLock's channel — see the onDoneBroadcast
  // subscription in install). Used synchronously by the interceptor
  // to distinguish a "current token is being rejected" real refresh
  // loop from an in-flight straggler carrying a pre-refresh token.
  private lastMintedToken: string | null = null;
  // Monotonic counter bumped once per successful refresh (local OR
  // sibling-tab). The fast-path snapshots it before its async
  // storage read and discards the read if the value changed during
  // the await — a refresh that STARTED AND COMPLETED inside that
  // window would leave `inflight` back to null and the naive
  // re-check would accept the just-known-stale snapshot
  // (Greptile P1 r4073450836).
  private refreshGeneration = 0;
  // The token the current refresh cycle is replacing (see
  // RefreshFailedPayload.staleToken). Set where a cycle starts: a counted
  // 401 (its bearer) or a fast-path read that found the stored token expired.
  private cycleStaleToken: string | null = null;
  // Set by pause() while a sign-out (or a re-auth redirect) runs: no refresh
  // may start or land until resume(). The generation is bumped on both, so a
  // refresh already in flight when either happens is dropped too. Every
  // pause is ended by resume() or by leaving the page:
  // ADR:2026-10-28-auth-coordinator-pause-is-always-resumed-or-unloaded
  private paused = false;
  private pauseGeneration = 0;
  private disposeCrossTabDone: (() => void) | null = null;
  private readonly bus = new TypedEventBus();
  private readonly queue = new RefreshQueue();
  private readonly timer = new ProactiveTimer();
  private readonly visibility = new VisibilityWatcher();
  private readonly lock = new CrossTabLock(LOCK_NAME, CHANNEL_NAME);
  // Resolves on the first non-null registerRenewer() call and stays resolved
  // for the coordinator's lifetime — later registerRenewer(null) calls (e.g.
  // unmount) do not reset it; doRefresh() re-checks `this.renewer` after the
  // wait, so a stale resolution can't mask a currently-unregistered renewer.
  private renewerReady: Promise<void>;
  private resolveRenewerReady!: () => void;

  constructor() {
    this.renewerReady = new Promise<void>((resolve) => {
      this.resolveRenewerReady = resolve;
    });
  }

  registerRenewer(renewer: Renewer | null): void {
    const wasNull = this.renewer === null;
    this.renewer = renewer;
    if (renewer && wasNull) {
      this.resolveRenewerReady();
    }
  }

  on<E extends AuthCoordinatorEvent>(
    event: E,
    cb: (payload: EventPayloadMap[E]) => void
  ): Unsubscribe {
    return this.bus.on(event, cb);
  }

  install(
    axios: AxiosInstance,
    isRefreshable: IsRefreshable,
    onRefreshStart?: () => void
  ): Unsubscribe {
    const id = axios.interceptors.response.use(
      (response) => response,
      async (error) => {
        const status = error?.response?.status;
        const url = error?.config?.url ?? '';
        const body = error?.response?.data;
        if (status !== 401 || !isRefreshable(status, url, body)) {
          throw error;
        }

        const cfg = error.config as { __omAuthRetries?: number } | undefined;
        const retries = (cfg?.__omAuthRetries ?? 0) + 1;
        if (cfg) {
          cfg.__omAuthRetries = retries;
        }
        if (retries > MAX_PER_REQUEST_RETRIES) {
          // A single endpoint that keeps 401'ing after refreshes should
          // fail its own request, not sign the whole app out — the rest
          // of the session may be perfectly healthy. Global recovery
          // still runs via the sliding-window cycle circuit-breaker.
          throw error;
        }

        const countCycle = this.shouldCountNewCycle(error.config);
        if (countCycle) {
          this.recordCycleStaleToken(error.config);
          if (this.recordCycleAndCheckBreaker()) {
            throw error;
          }
          if (onRefreshStart) {
            onRefreshStart();
          }
        }

        const pending = this.queue.enqueue(error.config);
        // Force refresh only for cycles we counted (the failing token
        // IS the current stored one, so the fast-path would just hand
        // it back). Stragglers carrying a pre-refresh token retry
        // through the fast-path, which returns the already-minted
        // fresh token without hitting the IdP — one refresh per burst
        // instead of one per straggler (Greptile P1 r4072893165).
        this.pumpQueue(axios, { force: countCycle }).catch(() => undefined);

        return pending;
      }
    );
    this.visibility.start(
      () => {
        this.syncFromStoredToken().catch(() => undefined);
      },
      () => this.timer.cancel()
    );

    // Keep `lastMintedToken` in sync with sibling tabs so the cycle
    // circuit-breaker recognises a cross-tab-minted token as
    // "current" and can still trip on a persistent 401 storm even
    // when this tab wasn't the one that refreshed.
    this.disposeCrossTabDone?.();
    this.disposeCrossTabDone = this.lock.onDoneBroadcast((payload) => {
      const token = this.extractIdToken(payload);
      if (token) {
        this.lastMintedToken = token;
        this.refreshGeneration += 1;
      }
    });

    return () => {
      axios.interceptors.response.eject(id);
      this.visibility.stop();
      this.disposeCrossTabDone?.();
      this.disposeCrossTabDone = null;
    };
  }

  async ensureFreshToken(options: { force?: boolean } = {}): Promise<string> {
    const force = options.force ?? false;

    if (!force && !this.inflight) {
      const fastPath = await this.tryFastPath();
      if (fastPath !== null) {
        return fastPath;
      }
    }

    // De-dupe concurrent refresh callers so rotating-refresh-token IdPs
    // don't see two racing /auth/refresh calls.
    if (this.inflight) {
      return this.inflight;
    }
    this.inflight = this.doRefresh();
    try {
      return await this.inflight;
    } finally {
      this.inflight = null;
    }
  }

  pause(): void {
    this.paused = true;
    this.pauseGeneration += 1;
    this.timer.cancel();
  }

  resume(): void {
    this.paused = false;
    this.pauseGeneration += 1;
  }

  dispose(): void {
    this.timer.cancel();
    this.visibility.stop();
  }

  // Arms the proactive renewal timer from whatever token is in storage, or
  // refreshes right away when that token is expired or inside the pre-expiry
  // buffer. Runs when the tab regains visibility (browsers throttle or suspend
  // the timer in the background), and after a login or a cold load with a
  // still-valid token: the timer is otherwise only armed by a completed
  // refresh, so the first renewal would always wait for a real request to
  // 401. Blindly calling ensureFreshToken() instead would hit the IdP even
  // when the token is still valid.
  async syncFromStoredToken(): Promise<void> {
    try {
      const token = await getOidcToken();
      if (!token) {
        return;
      }
      const { exp, isExpired } = extractDetailsFromToken(token);
      // A missing / non-positive `exp` means the token is opaque, not a JWT
      // at all, or spec-violating. extractDetailsFromToken returns
      // `isExpired: true` for the jwt-decode-throws branch AND
      // `isExpired: false, timeoutExpiry: 0` for the isNil(exp) branch —
      // neither is signal we can act on. Leave the token in place; the
      // next real 401 will drive a refresh via the axios interceptor.
      // MUST come before the isExpired branch — otherwise opaque tokens
      // fire ensureFreshToken() on every tab focus (Greptile P1 on the
      // sibling hotfix PR).
      if (typeof exp !== 'number' || exp <= 0) {
        return;
      }
      if (isExpired) {
        await this.ensureFreshToken();

        return;
      }
      // Fire a proactive refresh when the remaining lifetime is inside the
      // pre-expiry buffer; otherwise just reschedule the timer with the
      // correct remaining time (no network call).
      const msUntilExpiry = exp * 1000 - Date.now();
      if (msUntilExpiry <= EXPIRY_THRESHOLD_MILLES) {
        await this.ensureFreshToken();

        return;
      }
      this.timer.schedule(exp * 1000, () => {
        this.ensureFreshToken().catch(() => undefined);
      });
    } catch {
      // Storage read errors fall through: the next real 401 will drive the
      // refresh via the axios interceptor.
    }
  }

  private async awaitRenewer(
    timeoutMs = RENEWER_WAIT_TIMEOUT_MS
  ): Promise<void> {
    if (this.renewer) {
      return;
    }
    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => {
        reject(new Error('No renewer registered within timeout'));
      }, timeoutMs);
      this.renewerReady.then(() => {
        clearTimeout(timer);
        resolve();
      });
    });
  }

  private async doRefresh(): Promise<string> {
    // Checked before the renewer runs, after it resolves, and before anything
    // is persisted or emitted. The stored marker covers a sign-out in another
    // tab whose storage event has not reached this one yet.
    const startedAt = Date.now();
    const pauseGeneration = this.pauseGeneration;
    const signedOut = () =>
      this.paused ||
      this.pauseGeneration !== pauseGeneration ||
      hasSignedOutSince(startedAt);

    // The checks above only see a sign-out that overtakes this refresh. One
    // that already finished left storage empty, and the next login stores a
    // token before any refresh, so an empty store behind a sign-out marker
    // means renewing would revive the session the user ended. A failed read
    // is not evidence of a sign-out.
    if (hasEverSignedOut() && (await this.isTokenStoreEmpty())) {
      throw new SignedOutDuringRefreshError();
    }

    await this.awaitRenewer();
    const renewer = this.renewer;
    if (!renewer) {
      throw new Error('No renewer registered');
    }
    if (signedOut()) {
      throw new SignedOutDuringRefreshError();
    }

    return this.runExclusiveRefresh(renewer, 0, signedOut);
  }

  private async isTokenStoreEmpty(): Promise<boolean> {
    try {
      return (await getOidcToken()) === '';
    } catch {
      return false;
    }
  }

  // Recovery path is bounded to `MAX_RECOVERY_ATTEMPTS` so a broken IdP
  // cannot spin forever. Every attempt goes through `runExclusive`, which
  // keeps the "exactly one renewer() call across tabs per attempt"
  // guarantee — critical for IdPs that rotate the refresh token on use
  // (Auth0, some OIDC providers). Without the second lock acquisition,
  // N backgrounded tabs all falling back after a leader failure would
  // each fire `renewer()` concurrently against the same rotated refresh
  // token, and reuse-detection would invalidate every session.
  private async runExclusiveRefresh(
    renewer: Renewer,
    attempt: number,
    signedOut: () => boolean
  ): Promise<string> {
    // Capture the renewer's result outside the try/catch. If publish (the
    // strict persist) throws AFTER renewer succeeds, we still hold a valid
    // token in memory; the current tab must stay authenticated for the rest
    // of its session rather than emit `refresh-failed` and sign the user
    // out. Only the durability across reload is lost, and CrossTabLock's
    // own try/catch already broadcasts `failed` for followers to retry.
    // Greptile P1 (r4039793087).
    let renewedResult: RenewResult | undefined;
    let outcome;
    try {
      // Persist + broadcast under the same lock the renewer holds. If we
      // released the lock first and only THEN awaited setOidcToken +
      // notifyDone, a second tab whose `ifAvailable:true` probe landed in
      // that gap would acquire the freed lock and call renewer() again —
      // and with IdPs that rotate refresh tokens on use (Auth0, some OIDC
      // providers), the duplicate call would consume the just-rotated
      // token and invalidate the first tab's fresh session. See the
      // greptile P1 finding and the docblock on
      // `CrossTabLock.runExclusive`.
      outcome = await this.lock.runExclusive<RenewResult>(
        async () => {
          const result = await renewer();
          if (signedOut()) {
            throw new SignedOutDuringRefreshError();
          }
          // The renewer contract is to return a not-yet-expired ID token
          // or throw. A result with a missing/empty `idToken` or an
          // `expiresAt` already in the past (beyond the pre-expiry leeway
          // `isRenewResult` allows) would otherwise be persisted under the
          // lock and re-arm the proactive timer with the past expiry
          // (delay clamps to 0 → a self-sustaining renew loop → circuit
          // breaker sign-out). Reject it here so the symptom collapses to
          // a single `refresh-failed` exactly like a renewer that threw,
          // and no dead token reaches storage or sibling tabs. Symmetric
          // to the follower's `isRenewResult` guard on the `done` payload.
          if (!this.isRenewResult(result)) {
            throw new Error(
              `Renewer returned an invalid or already-expired token (idToken present=${Boolean(
                (result as { idToken?: unknown } | null | undefined)?.idToken
              )}, expiresAt=${
                (result as { expiresAt?: unknown } | null | undefined)
                  ?.expiresAt ?? 'n/a'
              })`
            );
          }
          renewedResult = result;

          return result;
        },
        {
          publish: async (result) => {
            // Persist BEFORE broadcasting so a sibling tab that immediately
            // reads storage can never observe the old expired token behind
            // a fresh `done`. Use the strict variant so a silent-write
            // failure (private-browsing IndexedDB, quota, SW crash) throws
            // out of `publish` — the try/catch in
            // `CrossTabLock.runExclusive` then broadcasts `failed` under
            // the same lock hold, and followers retry through the lock
            // instead of trusting an unpersisted `done` payload the next
            // cold-load would see stale storage behind. Greptile P1
            // (r4035047159).
            await setOidcTokenStrict(result.idToken);
            this.lock.notifyDone(result);
          },
        }
      );
    } catch (err) {
      return this.handleLeaderPathError(
        err,
        renewer,
        attempt,
        renewedResult,
        signedOut
      );
    }

    if (outcome.role === 'follower') {
      const message = outcome.message;
      if (signedOut()) {
        throw new SignedOutDuringRefreshError();
      }
      if (message.type === 'done' && this.isRenewResult(message.payload)) {
        // Persist the payload BEFORE applying it in memory. Storage
        // is the source of truth for the axios request interceptor's
        // Bearer (via `getOidcToken()`); if the leader's own persist
        // threw (publish-failure path — abbd913 broadcasts `done`
        // rather than `failed` so rotating-refresh IdPs don't get
        // duplicate renewer() calls), storage still holds the OLD
        // token and requests would 401 with it (gitar-bot
        // r4083324168). Followers persisting is idempotent with the
        // leader's own write in the healthy case and is the recovery
        // path when the leader's write failed.
        try {
          await setOidcTokenStrict(message.payload.idToken);
        } catch {
          // If our persist ALSO throws (private-mode IndexedDB /
          // SW crash), keep the token in memory anyway — the tab
          // stays authenticated for this session even if storage
          // is unrecoverable. Better than signing out.
        }

        return this.applyRefreshed(message.payload);
      }

      // Leader broadcast `failed` (or `done` without a usable payload).
      // Retry once more through the lock — the leader has released it and
      // this tab (or one of its peers) will take over. Serialisation
      // across tabs is preserved; a bad IdP still terminates after
      // `MAX_RECOVERY_ATTEMPTS` rather than turning into a refresh storm.
      if (attempt < MAX_RECOVERY_ATTEMPTS) {
        return this.runExclusiveRefresh(renewer, attempt + 1, signedOut);
      }
      const reason =
        message.type === 'failed'
          ? message.reason ?? 'leader failed after retries'
          : 'leader broadcast unusable payload after retries';
      this.bus.emit(REFRESH_FAILED_EVENT, {
        reason,
        source: 'follower',
        staleToken: this.cycleStaleToken ?? undefined,
      });

      throw new Error(reason);
    }

    // Persistence + notify already ran under the lock via the `publish`
    // hook above; here we only wire the coordinator-side side-effects
    // (emit `refreshed`, schedule the proactive timer). A sign-out can still
    // have started while `publish` awaited the write.
    if (signedOut()) {
      throw new SignedOutDuringRefreshError();
    }

    return this.applyRefreshed(outcome.value);
  }

  // Extracted from `runExclusiveRefresh` to keep its cyclomatic complexity
  // under the project's sonarjs ceiling — the three-way classification
  // (retryable follower timeout / persist-only failure with token in hand /
  // real renewer failure) is meaningful and worth reading on its own.
  private async handleLeaderPathError(
    err: unknown,
    renewer: Renewer,
    attempt: number,
    renewedResult: RenewResult | undefined,
    signedOut: () => boolean
  ): Promise<string> {
    // Also covers a sign-out that landed while `publish` was persisting: the
    // `renewedResult` fallback below must not bring that session back.
    if (err instanceof SignedOutDuringRefreshError || signedOut()) {
      throw new SignedOutDuringRefreshError();
    }
    // Follower timed out waiting for the leader (slow IdP, leader tab
    // closed mid-refresh, missed broadcast). Retry through the lock so
    // any other follower that also fell back races us for the exclusive
    // slot instead of running its own renewer in parallel.
    if (err instanceof LockTimeoutError && attempt < MAX_RECOVERY_ATTEMPTS) {
      return this.runExclusiveRefresh(renewer, attempt + 1, signedOut);
    }
    // Renewer succeeded but the persist/broadcast step threw — the
    // strict-write path keeps the fresh token in `inMemoryState` so
    // `getOidcToken` in this tab still returns it. Apply the refresh
    // locally so this tab stays authenticated for its session, rather
    // than signing the user out because a sibling tab won't survive
    // reload. Followers already got `failed` via CrossTabLock's own
    // try/catch and will retry through the lock.
    if (renewedResult) {
      return this.applyRefreshed(renewedResult);
    }
    // Leader's own renewer threw. `runExclusive` already broadcast
    // `failed` to followers; propagate the failure here. Also the
    // bounded-retry give-up path: emit `refresh-failed` so downstream
    // consumers (interceptors, the queue drain) see the same signal.
    const reason = err instanceof Error ? err.message : String(err);
    this.bus.emit(REFRESH_FAILED_EVENT, {
      reason,
      error: err,
      source: 'renewer',
      staleToken: this.cycleStaleToken ?? undefined,
    });

    throw err;
  }

  // Fast-path: reuse a still-time-fresh stored token (another tab may
  // have already refreshed it) instead of hitting the IdP. Returns
  // `null` when the caller should fall through to a real refresh:
  //   - a refresh completed during our async storage read
  //     (`refreshGeneration` delta — Greptile P1 r4073450836);
  //   - a concurrent forced refresh set `this.inflight` during the
  //     await (code-review finding on cda0d24);
  //   - storage is empty, the token failed to decode, or its exp is
  //     inside the pre-expiry buffer.
  private async tryFastPath(): Promise<string | null> {
    const genBefore = this.refreshGeneration;
    try {
      const stored = await getOidcToken();
      if (this.refreshGeneration !== genBefore && this.lastMintedToken) {
        return this.lastMintedToken;
      }
      if (this.inflight || !stored) {
        return null;
      }
      const details = extractDetailsFromToken(stored);
      // Opaque bot token: no `exp` claim, extractDetailsFromToken
      // returns `{ exp: undefined, isExpired: false }`. The fast-path
      // honours it — this is intentional, opaque tokens have no
      // expiry to check against and are the calling contract for
      // service-account style credentials. Anything ELSE with an
      // absent/non-positive exp comes from
      // extractDetailsFromToken's catch branch (jwt-decode threw),
      // which sets `isExpired: true` on `{ exp: 0 }` — a corrupt or
      // torn JWT that must NOT be handed back as a bearer.
      if (details.exp === undefined && !details.isExpired) {
        return stored;
      }
      if (typeof details.exp !== 'number' || details.exp <= 0) {
        return null;
      }
      const msRemaining = details.exp * 1000 - Date.now();
      if (msRemaining > EXPIRY_THRESHOLD_MILLES) {
        return stored;
      }
      this.cycleStaleToken = stored;

      return null;
    } catch {
      // Storage flaky (SW not ready). Fall through to doRefresh().
      return null;
    }
  }

  private applyRefreshed(result: RenewResult): string {
    this.cycleStaleToken = null;
    this.lastMintedToken = result.idToken;
    this.refreshGeneration += 1;
    this.bus.emit('refreshed', {
      expiresAt: result.expiresAt,
      idToken: result.idToken,
    });
    // `isRenewResult` accepts a result whose `expiresAt` is up to
    // `EXPIRY_THRESHOLD_MILLES` in the past (clock skew / processing
    // delay). ProactiveTimer clamps a non-positive delay to 0, so
    // scheduling such a result would fire the timer immediately,
    // re-enter `ensureFreshToken`, and — if the renewer kept returning
    // that same cached boundary token (the Auth0 v2 fast-path
    // regression this PR guards against) — renew, write, and broadcast
    // in a tight loop that never reaches the 401 circuit breaker. Only
    // arm the timer when the remaining lifetime clears the pre-expiry
    // buffer; otherwise the next real 401 still drives a refresh via
    // the axios interceptor (Greptile P1 review on this PR).
    if (result.expiresAt > Date.now() + EXPIRY_THRESHOLD_MILLES) {
      this.timer.schedule(result.expiresAt, () => {
        this.ensureFreshToken().catch(() => undefined);
      });
    }

    return result.idToken;
  }

  // Only count a cycle when the failing request carried the
  // most-recently minted token — a genuine "the refresh didn't help"
  // signal. A 401 with an older token is an in-flight straggler that
  // predates a refresh (this tab's OR a sibling tab's — the
  // cross-tab BroadcastChannel keeps `lastMintedToken` in sync so a
  // sibling-minted token still counts here). Also skip on concurrent
  // 401s during one in-flight refresh so they share the entry.
  private shouldCountNewCycle(config: unknown): boolean {
    if (this.inflight) {
      return false;
    }
    if (this.lastMintedToken === null) {
      return true;
    }

    return this.extractBearer(config) === this.lastMintedToken;
  }

  // Returns true if the breaker just tripped (caller should throw).
  private recordCycleAndCheckBreaker(): boolean {
    const now = Date.now();
    this.refreshCycleTimestamps = this.refreshCycleTimestamps.filter(
      (t) => now - t < REFRESH_WINDOW_MS
    );
    this.refreshCycleTimestamps.push(now);
    if (this.refreshCycleTimestamps.length > MAX_REFRESH_CYCLES_PER_WINDOW) {
      this.bus.emit(REFRESH_FAILED_EVENT, {
        reason: `Auth refresh loop circuit-breaker tripped: > ${MAX_REFRESH_CYCLES_PER_WINDOW} cycles in ${REFRESH_WINDOW_MS}ms`,
        source: 'circuit-breaker',
      });

      return true;
    }

    return false;
  }

  private extractIdToken(payload: unknown): string | null {
    if (!payload || typeof payload !== 'object') {
      return null;
    }
    const token = (payload as { idToken?: unknown }).idToken;

    return typeof token === 'string' && token.length > 0 ? token : null;
  }

  // A 401-driven cycle replaces the token that 401 carried.
  private recordCycleStaleToken(config: unknown): void {
    this.cycleStaleToken = this.extractBearer(config) ?? this.cycleStaleToken;
  }

  private extractBearer(config: unknown): string | null {
    const headers = (
      config as { headers?: Record<string, unknown> } | undefined
    )?.headers;
    const raw = headers?.Authorization ?? headers?.authorization;
    if (typeof raw !== 'string') {
      return null;
    }
    const match = /^Bearer\s+(.+)$/i.exec(raw);

    return match ? match[1] : null;
  }

  private isRenewResult(value: unknown): value is RenewResult {
    if (!value || typeof value !== 'object') {
      return false;
    }
    const v = value as { idToken?: unknown; expiresAt?: unknown };

    return (
      typeof v.idToken === 'string' &&
      v.idToken.length > 0 &&
      typeof v.expiresAt === 'number' &&
      v.expiresAt > Date.now() - EXPIRY_THRESHOLD_MILLES
    );
  }

  private async pumpQueue(
    axios: AxiosInstance,
    options: { force?: boolean } = {}
  ): Promise<void> {
    try {
      const token = await this.ensureFreshToken(options);
      await this.queue.drain(token, axios);
    } catch {
      await this.queue.drain(null, axios);
    }
  }
}

export const authCoordinator = new AuthCoordinator();
