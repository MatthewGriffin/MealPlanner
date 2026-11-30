// The real request handler against a fake Claude. The stand-in Durable Objects run one call at a time each, like the real
// ones, but the calls between them interleave, which is where requests sent together used to slip past the limit.
import { afterEach, describe, expect, it, vi } from "vitest";

vi.mock("cloudflare:workers", () => ({
  DurableObject: class {
    constructor(protected ctx: unknown, protected env: unknown) {}
  },
}));

import worker from "../src/index";
import { Counters, UserQuota } from "../src/objects";
import { FREE_LIMIT } from "../src/quota";
import { makeToken } from "../src/token";

function namespace(Type: new (ctx: never, env: never) => object, env: () => unknown) {
  const made = new Map<string, unknown>();
  return {
    idFromName: (name: string) => name,
    get(name: string) {
      if (!made.has(name)) {
        const stored = new Map<string, unknown>();
        const ctx = { storage: { get: async (k: string) => structuredClone(stored.get(k)), put: async (k: string, v: unknown) => void stored.set(k, structuredClone(v)) } };
        const object = new Type(ctx as never, env() as never) as Record<string, (...a: unknown[]) => Promise<unknown>>;
        let queue: Promise<unknown> = Promise.resolve();
        made.set(name, new Proxy(object, {
          get: (target, method: string) =>
            method === "then" ? undefined : (...args: unknown[]) => {
              const run = queue.then(() => target[method](...args));
              queue = run.catch(() => {});
              return run;
            },
        }));
      }
      return made.get(name);
    },
  };
}

function setup(globalLimit = 10_000_000) {
  const env: Record<string, unknown> = { TOKEN_SECRET: "test-secret", ANTHROPIC_API_KEY: "fake-key", UPSTREAM_URL: "http://fake.test", GLOBAL_DAILY_LIMIT_MICROS: String(globalLimit) };
  env.USER_QUOTA = namespace(UserQuota as never, () => env);
  env.COUNTERS = namespace(Counters as never, () => env);
  return env as never as Parameters<typeof worker.fetch>[1];
}

const usage = { input_tokens: 10_000, output_tokens: 1_000 }; // 1,500 millionths
const ok = () => new Response(JSON.stringify({ usage }), { status: 200 });

function claude(reply: () => Response) {
  const calls: { headers: Headers; body: Record<string, unknown> }[] = [];
  vi.stubGlobal("fetch", async (_url: string, init: RequestInit) => {
    calls.push({ headers: new Headers(init.headers), body: JSON.parse(String(init.body)) });
    await new Promise((done) => setTimeout(done, 20));
    return reply();
  });
  return calls;
}

async function send(env: ReturnType<typeof setup>, user = "u1", headers: Record<string, string> = {}) {
  const request = new Request("http://worker.test/v1/messages", {
    method: "POST",
    headers: { "x-api-key": await makeToken("test-secret", user), ...headers },
    body: JSON.stringify({ model: "claude-haiku-5-5", max_tokens: 16_000, messages: [{ role: "user", content: "dinner?" }] }),
  });
  return worker.fetch(request, env);
}

const day = () => new Date().toISOString().slice(0, 10);
const spentBy = async (env: ReturnType<typeof setup>, user = "u1") => {
  const e = env as never as { USER_QUOTA: { get(n: string): { exportState(): Promise<{ spent: number; periodStart: string | null }> } } };
  return e.USER_QUOTA.get(user).exportState();
};
const spentByAll = (env: ReturnType<typeof setup>) =>
  (env as never as { COUNTERS: { get(n: string): { add(n: number): Promise<number> } } }).COUNTERS.get(`global:${day()}`).add(0);

afterEach(() => vi.unstubAllGlobals());

describe("spending limits with requests sent together", () => {
  it("lets only as many through as the allowance has room to set aside, then charges the real cost", async () => {
    const env = setup();
    const calls = claude(ok);
    const replies = await Promise.all(Array.from({ length: 50 }, () => send(env)));
    // Each sets aside a little over 8,000, so about nine fit under 70,000 before the rest are told to wait.
    expect(calls.length).toBeGreaterThan(1);
    expect(calls.length).toBeLessThanOrEqual(Math.ceil(FREE_LIMIT / 8_000));
    expect(replies.filter((r) => r.status === 200).length).toBe(calls.length);
    expect(replies.filter((r) => r.status === 429).length).toBe(50 - calls.length);
    expect((await spentBy(env)).spent).toBe(calls.length * 1_500);
    expect(await spentByAll(env)).toBe(calls.length * 1_500);
  });

  it("holds the whole-service limit across many accounts", async () => {
    const env = setup(20_000);
    const calls = claude(ok);
    const replies = await Promise.all(Array.from({ length: 30 }, (_, n) => send(env, `u${n}`)));
    expect(calls.length).toBeLessThanOrEqual(3);
    expect(replies.filter((r) => r.status === 503).length).toBe(30 - calls.length);
    expect(await spentByAll(env)).toBe(calls.length * 1_500);
    // A request the service turned away cost its account nothing and did not start its free week.
    const states = await Promise.all(Array.from({ length: 30 }, (_, n) => spentBy(env, `u${n}`)));
    expect(states.filter((s) => s.spent === 0 && s.periodStart === null).length).toBe(30 - calls.length);
  });

  it("says 402 once the allowance is really used", async () => {
    const env = setup();
    claude(() => new Response(JSON.stringify({ usage: { input_tokens: 0, output_tokens: 150_000 } })));
    expect((await send(env)).status).toBe(200);
    expect((await send(env)).status).toBe(402);
  });

  it("charges nothing when Claude turns the request away", async () => {
    for (const status of [400, 429, 529]) {
      const env = setup();
      claude(() => new Response("{}", { status }));
      expect((await send(env)).status).toBe(status);
      expect(await spentBy(env)).toMatchObject({ spent: 0, periodStart: null });
      expect(await spentByAll(env)).toBe(0);
    }
  });

  it("keeps what was set aside when the cost can't be known", async () => {
    const outcomes: (() => Response)[] = [
      () => new Response("not json"),
      () => new Response("{}"),
      () => new Response("{}", { status: 500 }),
      () => new Response("{}", { status: 504 }),
      () => { throw new Error("connection dropped"); },
    ];
    for (const outcome of outcomes) {
      const env = setup();
      claude(outcome);
      await send(env);
      const spent = (await spentBy(env)).spent;
      expect(spent).toBeGreaterThanOrEqual(8_000);
      expect(await spentByAll(env)).toBe(spent);
    }
  });

  it("never shows money set aside for running requests as used", async () => {
    const env = setup();
    claude(ok);
    const replies = await Promise.all(Array.from({ length: 12 }, () => send(env)));
    const left = (r: Response) => Number(r.headers.get("x-pp-percent-left"));
    // Turned away as busy while nothing had finished: nothing is really used yet.
    const busy = replies.filter((r) => r.status === 429);
    expect(busy.length).toBeGreaterThan(0);
    expect(busy.every((r) => left(r) === 100)).toBe(true);
    // Each finished reply shows only the finished ones (1,500 each), however many were still running.
    const done = replies.filter((r) => r.status === 200).map(left).sort((a, b) => b - a);
    expect(done).toEqual(done.map((_, n) => Math.floor(((FREE_LIMIT - 1_500 * (n + 1)) * 100) / FREE_LIMIT)));
  });

  it("doesn't pass the app's beta header on", async () => {
    const calls = claude(ok);
    await send(setup(), "u1", { "anthropic-beta": "anything", "anthropic-version": "2026-10-21" });
    expect(calls[0].headers.get("anthropic-beta")).toBeNull();
    expect(calls[0].headers.get("anthropic-version")).toBe("2026-10-21");
    expect(calls[0].headers.get("x-api-key")).toBe("fake-key");
  });
});
