import { ipAddress, rewrite } from "@vercel/functions";

declare const process: { env: Record<string, string | undefined> };

// Vercel serves the web app; the Kotlin backend runs on Render. API calls go through here so the
// browser only ever talks to one origin (the sign-in cookie stays same-site), and each call carries
// the shared secret plus the visitor's address, which only Vercel can vouch for.
export const config = { matcher: ["/api/:path*", "/health"] };

export default function middleware(request: Request) {
  const backend = process.env.WAKEEL_BACKEND_URL;
  const secret = process.env.WAKEEL_PROXY_SECRET;
  if (!backend || !secret) {
    return Response.json({ error: "Wakeel's server isn't connected yet." }, { status: 503 });
  }
  const url = new URL(request.url);
  const headers = new Headers(request.headers);
  headers.set("x-wakeel-proxy-secret", secret);
  headers.set("x-wakeel-client-ip", ipAddress(request) ?? "unknown");
  return rewrite(new URL(url.pathname + url.search, backend), { request: { headers } });
}
