// One way to call the API. Every error from the server has the shape {"error": "..."}.
export type Result<T> = { ok: true; data: T } | { ok: false; status: number; error: string };

export const SIGNED_OUT = "wakeel:signed-out";

export async function api<T>(path: string, init?: { method?: string; body?: unknown }): Promise<Result<T>> {
  try {
    const res = await fetch(path, {
      method: init?.method ?? "GET",
      headers: init?.body !== undefined ? { "Content-Type": "application/json" } : undefined,
      body: init?.body !== undefined ? JSON.stringify(init.body) : undefined,
      credentials: "same-origin",
    });
    const text = await res.text();
    const data = text ? safeJson(text) : null;
    if (res.ok) return { ok: true, data: data as T };
    // The owner's session ended (expired, or signed out in another tab): let the dashboard show the sign-in card.
    if (res.status === 401 && path.startsWith("/api/owner/")) window.dispatchEvent(new Event(SIGNED_OUT));
    const message = data && typeof data === "object" && "error" in data ? (data as { error: unknown }).error : null;
    const error = typeof message === "string" && message ? message : defaultError(res.status);
    return { ok: false, status: res.status, error };
  } catch {
    return { ok: false, status: 0, error: "You seem to be offline. Check your connection and try again." };
  }
}

function safeJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function defaultError(status: number) {
  if (status === 401) return "Please sign in.";
  if (status === 429) return "Too many tries. Please wait a few minutes.";
  // The free server sleeps when idle; the first call after a while can time out while it wakes.
  if (status === 502 || status === 503 || status === 504) return "Wakeel's server is waking up. Try again in a minute.";
  return "Something went wrong. Please try again.";
}

export function newId(): string {
  return crypto.randomUUID().replace(/-/g, "");
}

export const money = (cents: number) => `$${(cents / 100).toFixed(2)}`;

export const weekdays = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"];
