// Mirror of the app's UsageQuota. Amounts are millionths of a dollar of Claude cost.
// Free: a weekly bundle that starts at the first use. Pro and Max: a daily allowance. Neither is unlimited.

export type Tier = "free" | "pro" | "max";

export const FREE_LIMIT = 70_000; // 7 cents a week
export const PRO_LIMIT = 90_000; // 9 cents a day, about 20 meal requests
export const MAX_LIMIT = 180_000; // double Pro

export function limitFor(tier: Tier): number {
  return tier === "free" ? FREE_LIMIT : tier === "pro" ? PRO_LIMIT : MAX_LIMIT;
}

export function periodDays(tier: Tier): number {
  return tier === "free" ? 7 : 1;
}

export interface QuotaState {
  tier: Tier;
  periodStart: string | null; // YYYY-MM-DD (UTC)
  periodTier: Tier | null;
  spent: number;
  last: number;
  /** When a paid plan runs out (epoch ms). Null = no end date (set by hand with /admin/tier, or on the free plan). */
  paidUntil: number | null;
  /** The Google Play purchase behind the plan, kept so a renewal can be checked without the app. */
  purchaseToken: string | null;
  /** When Google was last asked about that purchase (epoch ms). */
  lastVerified: number;
  /** Requests of this period not settled yet. Their cost is already in [spent]. */
  holds: Hold[];
}

export interface Hold {
  id: string;
  micros: number;
  /** Epoch ms. */
  at: number;
}

export const NEW_STATE: QuotaState = {
  tier: "free", periodStart: null, periodTier: null, spent: 0, last: 0,
  paidUntil: null, purchaseToken: null, lastVerified: 0, holds: [],
};

/** After this long an unsettled request is taken as lost: what was set aside stays spent. */
export const HOLD_LIVE_MS = 10 * 60_000;

/** A paid plan whose end date has passed counts as free; the period check then gives a fresh free week. */
export function expire(state: QuotaState, nowMs: number): QuotaState {
  return state.tier !== "free" && state.paidUntil !== null && nowMs > state.paidUntil ? { ...state, tier: "free" } : state;
}

/** A verified purchase: sets the plan and its end date. Renewing the same plan keeps the current allowance period. */
export function setPaid(state: QuotaState, tier: Tier, paidUntil: number, token: string, nowMs: number): QuotaState {
  return { ...state, tier, paidUntil, purchaseToken: token, lastVerified: nowMs };
}

/**
 * The subscription moved here from another account (a new phone): the allowance already used this period moves with it,
 * so switching phones does not hand out a fresh one. If both accounts are in the same active period, the larger spend wins.
 */
export function carryUsage(next: QuotaState, previous: QuotaState | null, today: string): QuotaState {
  if (!previous) return next;
  const had = activePeriodStart({ ...previous, tier: next.tier }, today);
  if (!had) return next;
  const here = activePeriodStart(next, today);
  if (here && next.spent >= previous.spent) return next;
  // [previous.spent] includes requests still running there. They settle on that account, so here they stay spent in full.
  return { ...next, periodStart: previous.periodStart, periodTier: previous.periodTier, spent: previous.spent, last: previous.last, holds: [] };
}

export function addDays(date: string, days: number): string {
  const [y, m, d] = date.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10);
}

/** The day the current period started, or null if it has ended, never started, or the plan changed since. */
export function activePeriodStart(state: QuotaState, today: string): string | null {
  if (!state.periodStart || state.periodTier !== state.tier) return null;
  return today < addDays(state.periodStart, periodDays(state.tier)) ? state.periodStart : null;
}

export function spentNow(state: QuotaState, today: string): number {
  return activePeriodStart(state, today) ? state.spent : 0;
}

/** True while the allowance for this period is not used up. A request that starts under the limit may finish over. */
export function canUse(state: QuotaState, today: string): boolean {
  return spentNow(state, today) < limitFor(state.tier);
}

export function record(state: QuotaState, today: string, micros: number): QuotaState {
  if (micros <= 0) return state;
  const start = activePeriodStart(state, today);
  return {
    ...state,
    periodStart: start ?? today,
    periodTier: state.tier,
    spent: (start ? state.spent : 0) + micros,
    last: micros,
    holds: start ? state.holds : [],
  };
}

/** What was set aside for one request, and the period it came out of. */
export interface Reservation {
  id: string;
  micros: number;
  periodStart: string;
  periodTier: Tier;
}

export type Admission =
  | { ok: true; state: QuotaState; reservation: Reservation }
  /** "busy": only requests still running have filled the allowance, so some may come back. */
  | { ok: false; reason: "used" | "busy" };

/**
 * Sets a request's worst-case cost aside before it is sent, counted as spent until [settle] corrects it, so requests sent
 * together can't all see the old total. As before, a request that starts under the limit may finish over; because each
 * one's cost is counted from the start, the overshoot is at most one request.
 */
export function reserve(state: QuotaState, today: string, micros: number, id: string, nowMs: number): Admission {
  if (!canUse(state, today)) {
    return { ok: false, reason: spentNow(state, today) - runningNow(state, today, nowMs) < limitFor(state.tier) ? "busy" : "used" };
  }
  const next = record(state, today, micros);
  return {
    ok: true,
    state: { ...next, last: state.last, holds: [...next.holds, { id, micros, at: nowMs }] },
    reservation: { id, micros, periodStart: next.periodStart!, periodTier: state.tier },
  };
}

/** Replaces what was set aside with what the request really cost. It counts against the period it was made in only. */
export function settle(state: QuotaState, r: Reservation, actual: number): QuotaState {
  if (state.periodStart !== r.periodStart || state.periodTier !== r.periodTier) return state;
  if (!state.holds.some((h) => h.id === r.id)) return state;
  const holds = state.holds.filter((h) => h.id !== r.id);
  const spent = Math.max(0, state.spent - r.micros + actual);
  // A refused request must not start the free week.
  if (spent === 0 && holds.length === 0) return { ...state, periodStart: null, periodTier: null, spent: 0, holds };
  return { ...state, spent, holds, last: actual > 0 ? actual : state.last };
}

/** A hand-set plan (admin): no end date and no purchase behind it. */
export function setTier(state: QuotaState, tier: Tier): QuotaState {
  return { ...state, tier, paidUntil: null, purchaseToken: null };
}

export interface Snapshot {
  tier: Tier;
  percentLeft: number;
  resetsOn: string | null;
}

/** What is set aside for requests still running (not the lost ones), which is not yet really spent. */
export function runningNow(state: QuotaState, today: string, nowMs: number): number {
  if (!activePeriodStart(state, today)) return 0;
  return state.holds.filter((h) => nowMs - h.at < HOLD_LIVE_MS).reduce((sum, h) => sum + h.micros, 0);
}

/** What the app is shown: settled spending only, so a request still running doesn't make the allowance look used up. */
export function snapshot(state: QuotaState, today: string, nowMs: number = Date.now()): Snapshot {
  const limit = limitFor(state.tier);
  const spent = spentNow(state, today) - runningNow(state, today, nowMs);
  const start = activePeriodStart(state, today);
  return {
    tier: state.tier,
    percentLeft: Math.floor((Math.max(0, limit - spent) * 100) / limit),
    resetsOn: start ? addDays(start, periodDays(state.tier)) : null,
  };
}
