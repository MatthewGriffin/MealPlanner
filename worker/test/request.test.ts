import { describe, expect, it } from "vitest";
import { MAX_IMAGES, apiVersion, prepare } from "../src/request";
import { microDollars } from "../src/pricing";

const image = (data = "QUJD") => ({ type: "image", source: { type: "base64", media_type: "image/jpeg", data } });
const base = (over: Record<string, unknown> = {}) => ({
  model: "claude-haiku-5-5", max_tokens: 16_000, messages: [{ role: "user", content: "dinner?" }], ...over,
});

// The shapes the app sends, as recorded from the Java SDK on 2026-11-30.
const fromApp = base({
  cache_control: { type: "ephemeral" },
  output_config: { effort: "medium" },
  system: [{ type: "text", text: "RULES", cache_control: { type: "ephemeral" } }, { type: "text", text: "Context:\n{}" }],
  tool_choice: { type: "auto" },
  tools: [
    { name: "get_usable_inventory", description: "d", input_schema: { type: "object", properties: {}, required: [] }, cache_control: { type: "ephemeral" } },
    { type: "web_search_20250305", name: "web_search", max_uses: 2, user_location: { type: "approximate", country: "GB" } },
  ],
  messages: [
    { role: "user", content: [image(), { type: "text", text: "hi" }] },
    { role: "assistant", content: [
      { type: "thinking", thinking: "", signature: "s" },
      { type: "server_tool_use", id: "s1", name: "web_search", input: { query: "q" } },
      { type: "web_search_tool_result", tool_use_id: "s1", content: [{ type: "web_search_result", url: "u", title: "t", encrypted_content: "e" }] },
      { type: "text", text: "found", citations: [{ type: "web_search_result_location", url: "u" }] },
      { type: "tool_use", id: "t1", name: "get_usable_inventory", input: { cache_control: "just an argument" } },
    ] },
    { role: "user", content: [{ type: "tool_result", tool_use_id: "t1", content: "{}", is_error: true }] },
  ],
});

describe("what is sent to Claude", () => {
  it("passes everything the app sends through unchanged", () => {
    expect(prepare(fromApp).body).toEqual(fromApp);
    expect(prepare(base({ max_tokens: 64 })).body.max_tokens).toBe(64);
    expect(apiVersion("2026-10-21")).toBe("2026-10-21");
    expect(apiVersion("2023-06-01")).toBe("2023-06-01");
    expect(apiVersion("made-up")).toBe("2023-06-01");
  });

  it("drops fields that change the bill", () => {
    const sent = prepare(base({
      inference_geo: "us", speed: "fast", service_tier: "priority", fallbacks: [{ model: "claude-opus-5-5" }],
      container: "c", mcp_servers: [{}], context_management: {}, thinking: { type: "adaptive" },
      output_config: { effort: "low", task_budget: { total: 1 } },
    })).body;
    expect(Object.keys(sent).sort()).toEqual(["max_tokens", "messages", "model", "output_config"]);
    expect(sent.output_config).toEqual({ effort: "low" });
  });

  it("refuses other tools, models, long caching and outside content", () => {
    for (const type of ["code_execution_20260521", "web_fetch_20260209", "web_search_20260209", "advisor_20260301", "mcp_toolset", "bash_20250124"]) {
      expect(() => prepare(base({ tools: [{ type, name: "x" }] }))).toThrow();
    }
    expect(() => prepare(base({ model: "claude-sonnet-5-5" }))).toThrow();
    expect(() => prepare(base({ stream: true }))).toThrow();
    expect(() => prepare(base({ cache_control: { type: "ephemeral", ttl: "1h" } }))).toThrow();
    expect(() => prepare(base({ system: [{ type: "text", text: "x", cache_control: { type: "ephemeral", ttl: "1h" } }] }))).toThrow();
    expect(() => prepare(base({ messages: [{ role: "user", content: [{ type: "document", source: { type: "url", url: "u" } }] }] }))).toThrow();
    expect(() => prepare(base({ messages: [{ role: "user", content: [{ type: "image", source: { type: "url", url: "u" } }] }] }))).toThrow();
    const nested = { type: "tool_result", tool_use_id: "t", content: [{ type: "document", source: {} }] };
    expect(() => prepare(base({ messages: [{ role: "user", content: [nested] }] }))).toThrow();
    expect(() => prepare(base({ messages: [{ role: "user", content: Array(MAX_IMAGES + 1).fill(image()) }] }))).toThrow();
  });

  it("needs a real max_tokens and caps it, and caps web searches", () => {
    for (const max_tokens of [undefined, "16000", 0, -1, 1.5]) expect(() => prepare(base({ max_tokens }))).toThrow();
    expect(prepare(base({ max_tokens: 1_000_000 })).body.max_tokens).toBe(16_000);
    const many = prepare(base({ tools: [{ type: "web_search_20250305", name: "web_search", max_uses: 50 }] })).body.tools as { max_uses: number }[];
    expect(many[0].max_uses).toBe(2);
  });

  it("sets aside at least the dearest the request can cost, pricing pictures by count and not size", () => {
    const plain = prepare(base()).worstCaseMicros;
    expect(plain).toBeGreaterThanOrEqual(8_000); // 16,000 output tokens
    const small = prepare(base({ messages: [{ role: "user", content: [image("A")] }] })).worstCaseMicros;
    const large = prepare(base({ messages: [{ role: "user", content: [image("A".repeat(1_000_000))] }] })).worstCaseMicros;
    expect(large).toBe(small);
    const long = prepare(base({ messages: [{ role: "user", content: "x".repeat(200_000) }] })).worstCaseMicros;
    expect(long).toBeGreaterThanOrEqual(microDollars("claude-haiku-5-5", { cache_creation_input_tokens: 200_000, output_tokens: 16_000 }));
  });
});

describe("long-prompt price", () => {
  it("charges the whole request more when the prompt, cached tokens included, is over 100,000", () => {
    expect(microDollars("claude-haiku-5-5", { input_tokens: 100_000 })).toBe(10_000);
    expect(microDollars("claude-haiku-5-5", { input_tokens: 100_001 })).toBe(50_001);
    expect(microDollars("claude-haiku-5-5", { input_tokens: 1_000, cache_read_input_tokens: 100_000, output_tokens: 1_000 })).toBe(8_000);
  });
});
