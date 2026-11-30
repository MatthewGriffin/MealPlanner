// What may be sent to Claude with the household's key. Only what the app really sends gets through, because other fields
// (data residency, fast mode, fallback models, other server tools, hour-long caching) are billed in ways pricing.ts
// doesn't count. The request is rebuilt rather than filtered, so a field added to the API later can't slip through.
import { ALLOWED_MODELS, WEB_SEARCH_MICROS, ratesFor } from "./pricing";

export const MAX_OUTPUT_TOKENS = 16_000;
export const MAX_WEB_SEARCHES = 2;
export const MAX_IMAGES = 12;
/** More than Claude charges for any one picture (it shrinks large ones first). */
const TOKENS_PER_IMAGE = 5_000;
/** An allowance for what one web search puts into the prompt. An estimate: search results have no fixed size. */
const TOKENS_PER_SEARCH = 20_000;

const API_VERSIONS = ["2023-06-01", "2026-10-21"];

export const apiVersion = (sent: string | null) => (sent && API_VERSIONS.includes(sent) ? sent : "2023-06-01");

type Json = Record<string, unknown>;

export class BadRequest extends Error {}

const isObject = (v: unknown): v is Json => !!v && typeof v === "object" && !Array.isArray(v);

function pick(from: Json, keys: string[]): Json {
  return Object.fromEntries(keys.filter((k) => from[k] !== undefined).map((k) => [k, from[k]]));
}

/** Only the default five-minute cache: an hour-long write costs more than pricing.ts counts. */
function cacheControl(value: unknown): Json {
  if (value === undefined || value === null) return {};
  if (!isObject(value) || value.type !== "ephemeral" || (value.ttl !== undefined && value.ttl !== "5m")) {
    throw new BadRequest("Only five-minute caching is available.");
  }
  return { cache_control: { type: "ephemeral" } };
}

const BLOCK_FIELDS: Record<string, string[]> = {
  text: ["type", "text"],
  image: ["type", "source"],
  tool_use: ["type", "id", "name", "input", "caller"],
  tool_result: ["type", "tool_use_id", "content", "is_error"],
  thinking: ["type", "thinking", "signature"],
  redacted_thinking: ["type", "data"],
  server_tool_use: ["type", "id", "name", "input", "caller"],
  web_search_tool_result: ["type", "tool_use_id", "content", "caller"],
};

interface Found {
  images: number;
  /** The base64 characters of the pictures, which are not priced as text. */
  imageChars: number;
}

function block(value: unknown, found: Found, allowed: string[] = Object.keys(BLOCK_FIELDS)): Json {
  if (!isObject(value) || typeof value.type !== "string" || !allowed.includes(value.type)) {
    throw new BadRequest("That kind of content is not available.");
  }
  const out: Json = { ...pick(value, BLOCK_FIELDS[value.type]), ...cacheControl(value.cache_control) };
  // Claude's own turn is sent back as it came, citations included.
  if (value.type === "text" && value.citations !== undefined && value.citations !== null) out.citations = value.citations;
  if (value.type === "image") {
    const source = value.source;
    // A picture fetched from a link or a file could be any size, so it has to be in the request.
    if (!isObject(source) || source.type !== "base64" || typeof source.data !== "string") {
      throw new BadRequest("Pictures must be sent in the request.");
    }
    out.source = pick(source, ["type", "media_type", "data"]);
    found.images += 1;
    found.imageChars += source.data.length;
  }
  if (value.type === "tool_result" && Array.isArray(value.content)) {
    out.content = value.content.map((inner) => block(inner, found, ["text", "image"]));
  }
  return out;
}

function content(value: unknown, found: Found, allowed?: string[]): unknown {
  if (typeof value === "string") return value;
  if (!Array.isArray(value)) throw new BadRequest("Invalid content.");
  return value.map((b) => block(b, found, allowed));
}

function tool(value: unknown): Json {
  if (!isObject(value)) throw new BadRequest("Invalid tool.");
  if (value.type === undefined || value.type === "custom") {
    return { ...pick(value, ["name", "description", "input_schema", "strict"]), ...cacheControl(value.cache_control) };
  }
  if (value.type !== "web_search_20250305") throw new BadRequest("That tool is not available.");
  const uses = Number.isInteger(value.max_uses) && (value.max_uses as number) > 0 ? (value.max_uses as number) : MAX_WEB_SEARCHES;
  const out: Json = { type: value.type, name: "web_search", max_uses: Math.min(uses, MAX_WEB_SEARCHES), ...cacheControl(value.cache_control) };
  if (isObject(value.user_location)) out.user_location = pick(value.user_location, ["type", "country", "city", "region", "timezone"]);
  return out;
}

export interface Prepared {
  model: string;
  body: Json;
  /** The most this request is expected to cost, in millionths of a dollar. Set aside before it is sent. */
  worstCaseMicros: number;
}

export function prepare(raw: unknown): Prepared {
  if (!isObject(raw)) throw new BadRequest("Invalid request.");
  const model = String(raw.model ?? "");
  if (!ALLOWED_MODELS.includes(model)) throw new BadRequest("That model is not available.");
  if (raw.stream === true) throw new BadRequest("Streaming is not supported.");
  const max = raw.max_tokens;
  if (typeof max !== "number" || !Number.isInteger(max) || max < 1) throw new BadRequest("max_tokens must be a whole number above 0.");
  if (!Array.isArray(raw.messages)) throw new BadRequest("messages is required.");

  const found: Found = { images: 0, imageChars: 0 };
  const body: Json = {
    model,
    max_tokens: Math.min(max, MAX_OUTPUT_TOKENS),
    messages: raw.messages.map((m) => {
      if (!isObject(m) || (m.role !== "user" && m.role !== "assistant")) throw new BadRequest("Invalid message.");
      return { role: m.role, content: content(m.content, found) };
    }),
    ...cacheControl(raw.cache_control),
  };
  if (raw.system !== undefined) body.system = content(raw.system, found, ["text"]);

  let searches = 0;
  if (raw.tools !== undefined) {
    if (!Array.isArray(raw.tools)) throw new BadRequest("Invalid tools.");
    const tools = raw.tools.map(tool);
    const web = tools.filter((t) => t.type === "web_search_20250305");
    if (web.length > 1) throw new BadRequest("Only one web search tool is allowed.");
    searches = web.length ? (web[0].max_uses as number) : 0;
    body.tools = tools;
  }
  if (raw.tool_choice !== undefined) {
    const choice = raw.tool_choice;
    if (!isObject(choice) || (choice.type !== "auto" && choice.type !== "none")) throw new BadRequest("That tool_choice is not available.");
    body.tool_choice = pick(choice, ["type", "disable_parallel_tool_use"]);
  }
  if (isObject(raw.output_config) && raw.output_config.effort !== undefined) {
    const effort = raw.output_config.effort;
    if (effort !== "low" && effort !== "medium" && effort !== "high") throw new BadRequest("That effort is not available.");
    body.output_config = { effort };
  }
  if (found.images > MAX_IMAGES) throw new BadRequest("Too many pictures in one request.");

  // A token is at least one byte, so the text's size in bytes is a safe upper limit on its tokens.
  const textBytes = new TextEncoder().encode(JSON.stringify(body)).length - found.imageChars;
  const inputTokens = textBytes + found.images * TOKENS_PER_IMAGE + searches * TOKENS_PER_SEARCH;
  const [, output, , cacheWrite] = ratesFor(model, inputTokens);
  const worstCaseMicros = Math.ceil(inputTokens * cacheWrite + (body.max_tokens as number) * output) + searches * WEB_SEARCH_MICROS;
  return { model, body, worstCaseMicros };
}
