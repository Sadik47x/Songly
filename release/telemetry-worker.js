/**
 * Optional free Cloudflare Worker (paired with a D1 binding named `DB`) for Songly's
 * privacy-safe anonymous active-user & crash counter.
 *
 * D1 schema:
 * CREATE TABLE IF NOT EXISTS telemetry_events (
 *   id INTEGER PRIMARY KEY AUTOINCREMENT,
 *   event TEXT NOT NULL,
 *   install_hash TEXT NOT NULL,
 *   app_version TEXT NOT NULL,
 *   version_code INTEGER NOT NULL,
 *   android_sdk INTEGER NOT NULL,
 *   detail TEXT,
 *   ts_ms INTEGER NOT NULL
 * );
 */
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "POST" && url.pathname === "/event") {
      const body = await request.json();
      await env.DB.prepare(
        "INSERT INTO telemetry_events (event, install_hash, app_version, version_code, android_sdk, detail, ts_ms) VALUES (?, ?, ?, ?, ?, ?, ?)"
      )
        .bind(
          String(body.event || "unknown").slice(0, 32),
          String(body.install_hash || "").slice(0, 24),
          String(body.app_version || "").slice(0, 24),
          Number(body.version_code || 0),
          Number(body.android_sdk || 0),
          String(body.summary || body.device_brand || "").slice(0, 180),
          Number(body.ts_ms || Date.now())
        )
        .run();
      return Response.json({ ok: true });
    }
    return new Response("Songly Telemetry Ready", { status: 200 });
  },
};
