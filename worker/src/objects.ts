import { DurableObject } from "cloudflare:workers";
import { NEW_STATE, QuotaState, Reservation, Snapshot, Tier, carryUsage, expire, reserve, setPaid, setTier, settle, snapshot } from "./quota";
import { entitlementFrom, fetchSubscription } from "./play";

export interface Env {
  USER_QUOTA: DurableObjectNamespace<UserQuota>;
  COUNTERS: DurableObjectNamespace<Counters>;
  PURCHASE_OWNER: DurableObjectNamespace<PurchaseOwner>;
  DEVICE_OWNER: DurableObjectNamespace<DeviceOwner>;
  ANTHROPIC_API_KEY: string;
  TOKEN_SECRET: string;
  ADMIN_SECRET: string;
  UPSTREAM_URL: string;
  GLOBAL_DAILY_LIMIT_MICROS: string;
  REGISTRATIONS_PER_IP_PER_DAY: string;
  /** "off" (no check), "log" (check and log, never refuse) or "enforce" (refuse a failed check). */
  INTEGRITY_MODE?: string;
  PACKAGE_NAME?: string;
  /** Google service-account key JSON (secret) used to decode Play Integrity tokens. */
  GOOGLE_SA_JSON?: string;
}

const MAX_FOLLOWER_KEYS = 10;

/**
 * One per user. A method that waits only on storage runs without other calls in between, so [reserve] can't race. Waiting
 * on anything else (Google) does let other calls in, so state must be read again afterwards.
 */
export class UserQuota extends DurableObject<Env> {
  private async raw(): Promise<QuotaState> {
    return { ...NEW_STATE, ...((await this.ctx.storage.get<QuotaState>("state")) ?? {}) };
  }

  /** The state with an expired paid plan counted as free. */
  private async load(): Promise<QuotaState> {
    return expire(await this.raw(), Date.now());
  }

  /** If a paid plan has run out and a purchase is on file, ask Google once whether it renewed. */
  private async renewIfDue(): Promise<void> {
    const now = Date.now();
    const state = await this.raw();
    if (!state.purchaseToken || state.paidUntil === null || now <= state.paidUntil) return;
    if (now - state.lastVerified < 10 * 60_000 || !this.env.GOOGLE_SA_JSON) return;
    // Marked first, so requests arriving while Google answers don't all ask too.
    await this.ctx.storage.put("state", { ...state, lastVerified: now });
    let change: (fresh: QuotaState) => QuotaState = (fresh) => fresh;
    try {
      const payload = await fetchSubscription(this.env.GOOGLE_SA_JSON, this.env.PACKAGE_NAME ?? "app.pantrypal.mealplanner", state.purchaseToken);
      const ent = entitlementFrom(payload, now);
      const token = state.purchaseToken;
      change = ent ? (fresh) => setPaid(fresh, ent.tier, ent.paidUntil, token, now) : (fresh) => ({ ...fresh, purchaseToken: null });
    } catch {
      // Google could not be reached: stay on free until the next try, which is at least ten minutes away.
    }
    // Read again: requests may have spent from the allowance, or the plan changed, while Google answered.
    const fresh = await this.raw();
    if (fresh.purchaseToken === state.purchaseToken) await this.ctx.storage.put("state", change(fresh));
  }

  /** This account's stored state, so a subscription that moves to another account can take the usage so far with it. */
  async exportState(): Promise<QuotaState> {
    return this.raw();
  }

  /** A verified purchase for this account. [previous] is the account the subscription came from, if it moved. */
  async setPaid(today: string, tier: Tier, paidUntil: number, token: string, previous: QuotaState | null = null): Promise<Snapshot> {
    const next = carryUsage(setPaid(await this.raw(), tier, paidUntil, token, Date.now()), previous, today);
    await this.ctx.storage.put("state", next);
    return snapshot(expire(next, Date.now()), today);
  }

  /** Sets [micros] aside for a request about to be sent, or says why it can't go. */
  async reserve(
    today: string,
    micros: number
  ): Promise<{ ok: true; reservation: Reservation; snapshot: Snapshot } | { ok: false; reason: "used" | "busy"; snapshot: Snapshot }> {
    await this.renewIfDue();
    const state = await this.load();
    const admission = reserve(state, today, micros, crypto.randomUUID(), Date.now());
    if (!admission.ok) return { ok: false, reason: admission.reason, snapshot: snapshot(state, today) };
    await this.ctx.storage.put("state", admission.state);
    return { ok: true, reservation: admission.reservation, snapshot: snapshot(admission.state, today) };
  }

  async settle(today: string, reservation: Reservation, actual: number): Promise<Snapshot> {
    // The stored state, not [load]'s: a plan that ran out meanwhile must not hide the period being settled.
    const next = settle(await this.raw(), reservation, actual);
    await this.ctx.storage.put("state", next);
    return snapshot(expire(next, Date.now()), today);
  }

  async setPlan(today: string, tier: Tier): Promise<Snapshot> {
    const next = setTier(await this.raw(), tier);
    await this.ctx.storage.put("state", next);
    return snapshot(next, today);
  }

  /** Switches a follower's key on. At most MAX_FOLLOWER_KEYS at once. */
  async addFollowerKey(keyId: string): Promise<boolean> {
    const keys = (await this.ctx.storage.get<string[]>("fkeys")) ?? [];
    if (keys.includes(keyId)) return true;
    if (keys.length >= MAX_FOLLOWER_KEYS) return false;
    await this.ctx.storage.put("fkeys", [...keys, keyId]);
    return true;
  }

  async removeFollowerKey(keyId: string): Promise<void> {
    const keys = (await this.ctx.storage.get<string[]>("fkeys")) ?? [];
    await this.ctx.storage.put("fkeys", keys.filter((k) => k !== keyId));
  }

  async hasFollowerKey(keyId: string): Promise<boolean> {
    return ((await this.ctx.storage.get<string[]>("fkeys")) ?? []).includes(keyId);
  }

  async view(today: string): Promise<Snapshot> {
    await this.renewIfDue();
    return snapshot(await this.load(), today);
  }
}

/** A named number: registrations per IP per day, and the whole service's spend per day. */
export class Counters extends DurableObject<Env> {
  async add(amount: number): Promise<number> {
    const total = ((await this.ctx.storage.get<number>("n")) ?? 0) + amount;
    await this.ctx.storage.put("n", total);
    return total;
  }

  /** Adds [amount] if the number is still under [limit]. One call, so two requests can't both take the last room. */
  async addIfUnder(amount: number, limit: number): Promise<boolean> {
    const total = (await this.ctx.storage.get<number>("n")) ?? 0;
    if (total >= limit) return false;
    await this.ctx.storage.put("n", total + amount);
    return true;
  }
}

/** One per purchase (named by a keyed hash of the purchase token): remembers which account holds it, so one purchase cannot unlock many installs. */
export class PurchaseOwner extends DurableObject<Env> {
  /** Makes [userId] the holder and returns the previous holder, if a different account had it. */
  async claim(userId: string): Promise<string | null> {
    const previous = (await this.ctx.storage.get<string>("owner")) ?? null;
    await this.ctx.storage.put("owner", userId);
    return previous && previous !== userId ? previous : null;
  }
}

/** One per phone (named by a keyed hash of its Android ID): remembers which account belongs to it, so a reinstall gets the same account back. */
export class DeviceOwner extends DurableObject<Env> {
  async get(): Promise<string | null> {
    return (await this.ctx.storage.get<string>("owner")) ?? null;
  }

  /** Makes [userId] the owner if nobody is yet, and returns whoever the owner is. */
  async claim(userId: string): Promise<string> {
    const existing = await this.get();
    if (existing) return existing;
    await this.ctx.storage.put("owner", userId);
    return userId;
  }
}
