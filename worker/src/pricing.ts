// Dollars per million tokens = micro-dollars per token: input, output, cache read, five-minute cache write.
// Checked against https://platform.claude.com/docs/en/about-claude/pricing on 2026-11-30.
type Rates = [number, number, number, number];

const HAIKU: Rates = [0.1, 0.5, 0.01, 0.125];
/** Haiku 5.5 charges more for the whole request when its prompt, cached tokens included, is over 100,000 tokens. */
const HAIKU_LONG: Rates = [0.5, 2.5, 0.05, 0.625];
const HAIKU_LONG_OVER = 100_000;
/** Not offered; it prices any model the Worker doesn't know, so limits err on the safe side. */
const DEAREST: Rates = [2.0, 10.0, 0.2, 2.5];

export const WEB_SEARCH_MICROS = 10_000; // $10 per 1,000 searches

export const ALLOWED_MODELS = ["claude-haiku-5-5"];

export function ratesFor(model: string, promptTokens: number): Rates {
  if (model !== "claude-haiku-5-5") return DEAREST;
  return promptTokens > HAIKU_LONG_OVER ? HAIKU_LONG : HAIKU;
}

export interface Usage {
  input_tokens?: number;
  output_tokens?: number;
  cache_read_input_tokens?: number;
  cache_creation_input_tokens?: number;
  server_tool_use?: { web_search_requests?: number };
}

export function microDollars(model: string, usage: Usage | undefined): number {
  if (!usage) return 0;
  const input = usage.input_tokens ?? 0;
  const read = usage.cache_read_input_tokens ?? 0;
  const write = usage.cache_creation_input_tokens ?? 0;
  const p = ratesFor(model, input + read + write);
  const tokens = input * p[0] + (usage.output_tokens ?? 0) * p[1] + read * p[2] + write * p[3];
  return Math.round(tokens) + (usage.server_tool_use?.web_search_requests ?? 0) * WEB_SEARCH_MICROS;
}
