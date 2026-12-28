import { env } from "cloudflare:workers";
import { applyD1Migrations, type D1Migration } from "cloudflare:test";
import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import worker from "../src/index";
import { Env, b64, canonical, sha, utf8, verify } from "../src/auth";
import signatureVectors from "../test-vectors/api-signatures.json";
import runtimeTranscript from "../test-vectors/runtime-auto.json";
import { transferBytes } from "../src/authorities";
import { cleanup } from "../src/cleanup";
import { measure } from "./measure";

const bindings = {...env, RATE_LIMITER: {limit: async () => ({success: true})},
  REGISTRATION_RATE_LIMITER: {limit: async () => ({success: true})}} as unknown as Env & {TEST_MIGRATIONS: D1Migration[]};
type Client = {handle: string; publicKey: string; privateKey: CryptoKey};
const random = () => [...crypto.getRandomValues(new Uint8Array(32))].map(x => x.toString(16).padStart(2, "0")).join("");
async function newClient(): Promise<Client> {
  const keys = await crypto.subtle.generateKey({name: "ECDSA", namedCurve: "P-256"}, true, ["sign", "verify"]);
  return {handle: crypto.randomUUID(), publicKey: b64(await crypto.subtle.exportKey("spki", keys.publicKey)), privateKey: keys.privateKey};
}
async function sign(client: Client, value: string) {
  return b64(await crypto.subtle.sign({name: "ECDSA", hash: "SHA-256"}, client.privateKey, utf8(value)));
}
async function request(client: Client, method: string, target: string, value: unknown = undefined,
  capability = "", requestId: string = crypto.randomUUID(), time = String(Date.now())) {
  const body = value instanceof Uint8Array ? value : value === undefined ? new Uint8Array() : utf8(JSON.stringify(value));
  const headers = new Headers({"x-ritela-device": client.handle, "x-ritela-key-version": "1",
    "x-ritela-time": time, "x-ritela-request": requestId, "x-ritela-capability": capability});
  headers.set("x-ritela-signature", await sign(client, canonical(method, target, client.handle, "1", time,
    requestId, await sha(body), await sha(capability))));
  return new Request("https://relay.invalid" + target, {method, headers, ...(method === "GET" ? {} : {body: body.slice().buffer})});
}
async function call(client: Client, method: string, target: string, value?: unknown, cap = "") {
  return worker.fetch(await request(client, method, target, value, cap), bindings);
}
async function enroll(): Promise<Client> {
  const client = await newClient(); const token = random();
  await bindings.DB.prepare("INSERT INTO activation_tokens(token_hash,expires_at) VALUES(?,?)")
    .bind(await sha(token), Date.now() + 600000).run();
  const response = await call(client, "POST", "/v1/devices", {handle: client.handle, publicKey: client.publicKey, activation: token});
  expect(response.status).toBe(200); return client;
}
async function route(owner: Client, sender: Client, authority?: Client) {
  const id = random(), capability = random();
  expect((await call(owner, "POST", "/v1/routes", {route: id, sender: sender.handle, capability,
    authority: authority?.handle, expiresAt: Date.now() + 86400000})).status).toBe(200);
  return {id, capability};
}
const path = (r: {id: string}, id: string, kind = "MESSAGE", generation = 0, grant = "none") =>
  `/v1/routes/${r.id}/packets/${id}?class=${kind}&expires=${Date.now() + 3600000}&generation=${generation}&grant=${grant}`;
const fetchPath = (c: Client) => `/v1/devices/${c.handle}/packets`;

beforeAll(async () => { await applyD1Migrations(bindings.DB, bindings.TEST_MIGRATIONS); });
beforeEach(async () => {
  for (const table of ["packets", "packet_tombstones", "baseline_reservations", "routes", "author_transitions", "author_fences",
    "request_nonces", "daily_usage", "relay_devices", "activation_tokens", "mutation_guards", "pairing_replies", "invite_links"])
    await bindings.DB.prepare(`DELETE FROM ${table}`).run();
  await bindings.DB.prepare("UPDATE relay_state SET bytes=0,packets=0,tombstones=0,nonces=0," +
    "reserved_bytes=0,reserved_count=0,recovery_epoch=? WHERE id=1")
    .bind(bindings.RECOVERY_EPOCH).run();
});

describe("closed pilot relay on local workerd/D1", () => {
  it("accepts the Android automatic baseline, approval, update and receipt transcript on real D1", async () => {
    await bindings.DB.prepare("DELETE FROM sqlite_sequence WHERE name='packets'").run();
    let clock = 0;
    const mocked = vi.spyOn(Date, "now").mockImplementation(() => clock);
    try {
      for (const [index, step] of runtimeTranscript.entries()) {
        clock = Number(step.headers["X-Ritela-Time"]);
        const body = Uint8Array.from(atob(step.body), c => c.charCodeAt(0));
        const response = await worker.fetch(new Request("https://relay.invalid" + step.target,
          {method: step.method, headers: step.headers, ...(step.method === "GET" ? {} : {body})}), bindings);
        expect(response.status, `${index}: ${step.method} ${step.target}: ${await response.text()}`).toBe(200);
      }
    } finally { mocked.mockRestore(); }
  });
  it("automatically registers signed devices without tokens and keeps legacy enrollment", async () => {
    const a = await newClient(); const body = {handle: a.handle, publicKey: a.publicKey};
    expect((await call(a, "POST", "/v1/devices", body)).status).toBe(200);
    expect((await call(a, "POST", "/v1/devices", body)).status).toBe(200);
    expect(await bindings.DB.prepare("SELECT COUNT(*) AS n FROM activation_tokens").first<number>("n")).toBe(0);
    expect((await enroll()).handle).toBeTruthy();
    expect((await call(a, "DELETE", `/v1/devices/${a.handle}`)).status).toBe(200);
    expect((await call(a, "POST", "/v1/devices", body)).status).toBe(403);
  });
  it("gates public enrollment and throttles before D1 writes", async () => {
    const a = await newClient(); const body = {handle: a.handle, publicKey: a.publicKey};
    expect((await worker.fetch(await request(a, "POST", "/v1/devices", body),
      {...bindings, AUTO_REGISTRATION: "false"})).status).toBe(403);
    expect((await worker.fetch(await request(a, "POST", "/v1/devices", body), {...bindings,
      REGISTRATION_RATE_LIMITER: {limit: async () => ({success: false})} as RateLimit})).status).toBe(429);
    expect(await bindings.DB.prepare("SELECT COUNT(*) AS n FROM relay_devices").first<number>("n")).toBe(0);
    const wrong = await newClient();
    expect((await call(wrong, "POST", "/v1/devices", body)).status).toBe(401);
  });
  it("enforces the registration ceiling atomically and keeps admitted retries idempotent", async () => {
    const a = await newClient(), b = await newClient();
    await bindings.DB.batch(Array.from({length: 99}, () => bindings.DB.prepare(
      "INSERT INTO relay_devices(handle,api_public_key,key_version,state,recovery_epoch,created_at) VALUES(?,?,1,'ACTIVE',?,?)"
    ).bind(crypto.randomUUID(), a.publicKey, bindings.RECOVERY_EPOCH, Date.now())));
    const outcomes = await Promise.all([a, b].map(c => call(c, "POST", "/v1/devices",
      {handle: c.handle, publicKey: c.publicKey})));
    expect(outcomes.map(r => r.status).sort()).toEqual([200, 429]);
    expect(await bindings.DB.prepare("SELECT COUNT(*) AS n FROM relay_devices").first<number>("n")).toBe(100);
    const winner = outcomes[0].status === 200 ? a : b;
    expect((await call(winner, "POST", "/v1/devices", {handle: winner.handle, publicKey: winner.publicKey})).status).toBe(200);
  });
  it("rejects a bounded malformed control corpus without persisting side effects", async () => {
    const a = await enroll();
    const before = await bindings.DB.prepare("SELECT * FROM relay_state").first();
    const corpus = ["", "null", "[]", "true", "17", "\"text\"", "{", '{"packets":',
      ...Array.from({length: 16}, (_, n) => "[".repeat(n + 1) + "x" + "]".repeat(n + 1))];
    for (const value of corpus) {
      const response = await call(a, "POST", `/v1/devices/${a.handle}/ack`, utf8(value));
      expect(response.status).toBe(400);
      expect(response.headers.get("Cache-Control")).toBe("no-store");
      expect(Object.keys(await response.json() as object)).toEqual(["error"]);
    }
    expect((await call(a, "POST", `/v1/devices/${a.handle}/ack`, new Uint8Array(16385))).status).toBe(413);
    expect(await bindings.DB.prepare("SELECT * FROM relay_state").first()).toEqual(before);
  });

  it("an invalid mixed ACK batch cannot delete the valid owned packet", async () => {
    const a = await enroll(), b = await enroll(), other = await enroll();
    const owned = await route(b, a), foreign = await route(other, a);
    const id = crypto.randomUUID();
    expect((await call(a, "PUT", path(owned, id), utf8("synthetic"), owned.capability)).status).toBe(200);
    const before = await bindings.DB.prepare("SELECT * FROM relay_state").first();
    const response = await call(b, "POST", `/v1/devices/${b.handle}/ack`, {packets: [
      {route: owned.id, id}, {route: foreign.id, id: crypto.randomUUID()}
    ]});
    expect(response.status).toBe(409);
    expect(await bindings.DB.prepare("SELECT * FROM relay_state").first()).toEqual(before);
    expect((await (await call(b, "GET", fetchPath(b))).json() as any).packets.map((p: any) => p.id)).toEqual([id]);
  });

  it("drains a bounded burst through cursor pages with no fetch writes or duplicates", async () => {
    const a = await enroll(), b = await enroll(), r = await route(b, a);
    const ids = new Set<string>();
    for (let n = 0; n < 36; n++) {
      const id = crypto.randomUUID(); ids.add(id);
      expect((await call(a, "PUT", path(r, id), new Uint8Array(8192).fill(n), r.capability)).status).toBe(200);
    }
    const seen = new Set<string>(); let cursor = "0"; let pages = 0;
    while (seen.size < ids.size && pages < 4) {
      const m = measure(bindings.DB);
      const response = await worker.fetch(await request(b, "GET", fetchPath(b) + "?cursor=" + cursor), {...bindings, DB: m.db});
      expect(response.status).toBe(200);
      const raw = await response.text(); expect(utf8(raw).length).toBeLessThanOrEqual(512 * 1024);
      const page = JSON.parse(raw);
      expect(page.packets.length).toBeGreaterThan(0); expect(page.packets.length).toBeLessThanOrEqual(32);
      expect(m.totals.rowsWritten).toBe(0); expect(m.totals.rowsRead).toBeLessThanOrEqual(512);
      for (const p of page.packets) {
        expect(ids.has(p.id)).toBe(true); expect(seen.has(p.id)).toBe(false); seen.add(p.id);
        expect(atob(p.ciphertext).length).toBe(8192);
      }
      expect(Number(page.cursor)).toBeGreaterThan(Number(cursor)); cursor = page.cursor; pages++;
    }
    expect(seen).toEqual(ids); expect(pages).toBe(2);
    expect((await bindings.DB.prepare("SELECT bytes FROM relay_state").first<any>()).bytes).toBe(36 * 8192);
    expect((await call(b, "POST", `/v1/devices/${b.handle}/ack`, {
      packets: [...ids].map(id => ({route: r.id, id}))
    })).status).toBe(200);
    expect((await bindings.DB.prepare("SELECT bytes FROM relay_state").first<any>()).bytes).toBe(0);
  });

  it("repeats concurrent registration and confirms device deletion without restoring rights", async () => {
    const client = await newClient(), token = random();
    await bindings.DB.prepare("INSERT INTO activation_tokens(token_hash,expires_at) VALUES(?,?)")
      .bind(await sha(token), Date.now() + 60000).run();
    const body = {handle: client.handle, publicKey: client.publicKey, activation: token};
    const responses = await Promise.all([call(client, "POST", "/v1/devices", body), call(client, "POST", "/v1/devices", body)]);
    expect(responses.map(x => x.status)).toEqual([200, 200]);
    expect((await call(client, "DELETE", `/v1/devices/${client.handle}`)).status).toBe(200);
    expect((await call(client, "DELETE", `/v1/devices/${client.handle}`)).status).toBe(200);
    expect((await call(client, "GET", fetchPath(client))).status).toBe(401);
    expect((await call(client, "POST", "/v1/devices", body)).status).toBe(403);
  });
  it("reserves the complete baseline before upload and consumes quota exactly once", async () => {
    const a = await enroll(), b = await enroll(), grant = random();
    await call(a, "POST", `/v1/authorities/${a.handle}/initialize`, {grant});
    const r = await route(b, a, a), reservation = crypto.randomUUID();
    const body = {id: reservation, bytes: 2097152, parts: 8, expiresAt: Date.now() + 60000};
    expect((await call(a, "POST", `/v1/routes/${r.id}/reserve`, body)).status).toBe(409);
    expect((await call(b, "POST", `/v1/routes/${r.id}/reserve`, body)).status).toBe(200);
    expect((await call(b, "POST", `/v1/routes/${r.id}/reserve`, body)).status).toBe(200);
    expect((await bindings.DB.prepare("SELECT reserved_bytes FROM relay_state").first<any>()).reserved_bytes).toBe(2097152);
    await bindings.DB.prepare("UPDATE daily_usage SET bytes=1048576 WHERE device_handle=?").bind(a.handle).run();
    const target = path(r, crypto.randomUUID(), "AUTHOR", 1, grant) + "&reservation=" + reservation;
    expect((await call(a, "PUT", target, new Uint8Array(262144), r.capability)).status).toBe(200);
    expect((await call(a, "PUT", target, new Uint8Array(262144), r.capability)).status).toBe(200);
    const state = await bindings.DB.prepare("SELECT * FROM relay_state").first<any>();
    expect(state.bytes).toBe(262144); expect(state.reserved_bytes).toBe(2097152 - 262144);
    expect(state.packets + state.reserved_count).toBe(8);
    expect((await bindings.DB.prepare("SELECT bytes FROM daily_usage WHERE device_handle=?").bind(a.handle).first<any>()).bytes).toBe(1048576);
    expect((await call(b, "DELETE", `/v1/routes/${r.id}`)).status).toBe(200);
    const revoked = await bindings.DB.prepare("SELECT * FROM relay_state").first<any>();
    expect(revoked.bytes + revoked.reserved_bytes).toBe(0); expect(revoked.reserved_count).toBe(0);
  });

  it("reservation overflow rolls back and expiry releases all reserved capacity", async () => {
    const a = await enroll(), b = await enroll(), grant = random();
    await call(a, "POST", `/v1/authorities/${a.handle}/initialize`, {grant});
    const r = await route(b, a, a), other = await route(b, a, a), third = await route(b, a, a);
    const reserve = () => ({id: crypto.randomUUID(), bytes: 6291456, parts: 64, expiresAt: Date.now() + 60000});
    expect((await call(b, "POST", `/v1/routes/${r.id}/reserve`, reserve())).status).toBe(200);
    expect((await call(b, "POST", `/v1/routes/${other.id}/reserve`, reserve())).status).toBe(200);
    expect((await call(b, "POST", `/v1/routes/${third.id}/reserve`, reserve())).status).toBe(429);
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM baseline_reservations").first<any>()).n).toBe(2);
    await cleanup(bindings, Date.now() + 60001);
    const state = await bindings.DB.prepare("SELECT * FROM relay_state").first<any>();
    expect(state.reserved_bytes).toBe(0); expect(state.reserved_count).toBe(0);
  });

  it("global row-density admission is atomic even for tiny payloads", async () => {
    const a = await enroll(), b = await enroll(); const r = await route(b, a);
    await bindings.DB.prepare("UPDATE relay_state SET packets=32768").run();
    expect((await call(a, "PUT", path(r, crypto.randomUUID()), new Uint8Array(1), r.capability)).status).toBe(429);
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM packets").first<any>()).n).toBe(0);
    expect((await bindings.DB.prepare("SELECT bytes FROM relay_state").first<any>()).bytes).toBe(0);
  });
  it("verifies both JCA and WebCrypto signature vectors and the exact canonical bytes", async () => {
    const message = canonical("GET", "/v1/devices/00000000-0000-4000-8000-000000000001/packets?cursor=0&limit=32",
      "00000000-0000-4000-8000-000000000001", "1", "1700000000000",
      "00000000-0000-4000-8000-000000000002", await sha(new Uint8Array()), await sha(""));
    expect(signatureVectors.map(v => v.source).sort()).toEqual(["JCA", "WebCrypto"]);
    for (const v of signatureVectors) {
      expect(v.message).toBe(message);
      expect(await verify(v.publicKey, message, v.signature)).toBe(true);
      expect(await verify(v.publicKey, message + "x", v.signature)).toBe(false);
    }
  });
  it("returns 429 before storage when the edge limiter rejects", async () => {
    const limited = {...bindings, RATE_LIMITER: {limit: async () => ({success: false})}};
    const response = await worker.fetch(new Request("https://relay.invalid/v1/devices"), limited);
    expect(response.status).toBe(429); expect(response.headers.get("Retry-After")).toBe("60");
  });

  it("measures local D1 costs without sensitive diagnostic fields", async () => {
    const a = await enroll(), b = await enroll(); const r = await route(b, a);
    const summaries: Record<string, unknown> = {};
    async function measured(label: string, req: Request) {
      const m = measure(bindings.DB); const started = performance.now();
      const res = await worker.fetch(req, {...bindings, DB: m.db});
      expect(m.totals.rowsRead).toBeLessThanOrEqual(64);
      const responseBytes = utf8(await res.text()).length;
      // Cursor digit count depends on AUTOINCREMENT history, so snapshot a stable byte ceiling.
      summaries[label] = {rowsReadUpperBound: 2 ** Math.ceil(Math.log2(Math.max(1, m.totals.rowsRead))), rowsWritten: m.totals.rowsWritten,
        statements: m.totals.statements, responseBytesUpperBound: 2 ** Math.ceil(Math.log2(Math.max(1, responseBytes)))};
      expect(res.status).toBe(200); return m.totals;
    }
    const empty = await measured("emptyFetch", await request(b, "GET", fetchPath(b)));
    expect(empty.rowsWritten).toBe(0);
    const id = crypto.randomUUID(), target = path(r, id);
    await measured("upload8KiB", await request(a, "PUT", target, new Uint8Array(8192), r.capability));
    await measured("duplicateUpload", await request(a, "PUT", target, new Uint8Array(8192), r.capability));
    await measured("fetch8KiB", await request(b, "GET", fetchPath(b)));
    await measured("importAck", await request(b, "POST", `/v1/devices/${b.handle}/ack`, {packets: [{route: r.id, id}]}));
    await measured("cancelBeforeUpload", await request(a, "DELETE", `/v1/routes/${r.id}/packets/${crypto.randomUUID()}`));
    await measured("revoke", await request(b, "DELETE", `/v1/routes/${r.id}`));
    expect(summaries).toMatchSnapshot();
  });
  it("requires activation and proof of possession; redeem is atomic", async () => {
    const a = await newClient(), b = await newClient(), token = random();
    const body = {handle: a.handle, publicKey: a.publicKey, activation: token};
    expect((await call(a, "POST", "/v1/devices", body)).status).toBe(403);
    await bindings.DB.prepare("INSERT INTO activation_tokens(token_hash,expires_at) VALUES(?,?)")
      .bind(await sha(token), Date.now() + 60000).run();
    const results = await Promise.all([call(a, "POST", "/v1/devices", body),
      call(b, "POST", "/v1/devices", {...body, handle: b.handle, publicKey: b.publicKey})]);
    expect(results.map(x => x.status).sort()).toEqual([200, 403]);
    const winner = results[0].status === 200 ? a : b;
    expect((await call(winner, "POST", "/v1/devices", {handle: winner.handle, publicKey: winner.publicKey, activation: token})).status).toBe(200);
  });

  it("isolates reads and requires assigned sender plus capability", async () => {
    const a = await enroll(), b = await enroll(), stranger = await enroll(); const r = await route(b, a);
    const id = crypto.randomUUID(), payload = utf8("synthetic opaque ciphertext");
    expect((await call(stranger, "PUT", path(r, id), payload, r.capability)).status).toBe(403);
    expect((await call(a, "PUT", path(r, id), payload, random())).status).toBe(403);
    expect((await call(a, "PUT", path(r, id), payload, r.capability)).status).toBe(200);
    expect((await call(a, "GET", fetchPath(b))).status).toBe(403);
    const response = await call(b, "GET", fetchPath(b)); const data = await response.json() as any;
    expect(data.packets[0].ciphertext).toBe(b64(payload));
    expect((await (await call(stranger, "GET", fetchPath(stranger))).json() as any).packets).toEqual([]);
    expect((await call(stranger, "DELETE", `/v1/routes/${r.id}`)).status).toBe(409);
  });

  it("rejects signature/path/body changes and bounded-clock replay", async () => {
    const a = await enroll();
    const req = await request(a, "GET", fetchPath(a));
    expect((await worker.fetch(new Request(req.url + "?cursor=1", {headers: req.headers}), bindings)).status).toBe(401);
    expect((await worker.fetch(await request(a, "GET", fetchPath(a), undefined, "", crypto.randomUUID(),
      String(Date.now() - 300001)), bindings)).status).toBe(401);
    const bad = await request(a, "POST", "/v1/routes", {});
    expect((await worker.fetch(new Request(bad.url, {method: "POST", headers: bad.headers, body: "{\"changed\":true}"}), bindings)).status).toBe(401);
  });

  it("keeps immutable IDs and idempotent nonce results; empty fetch has no nonce writes", async () => {
    const a = await enroll(), b = await enroll(); const r = await route(b, a), id = crypto.randomUUID();
    const target = path(r, id), data = utf8("one"); const req = await request(a, "PUT", target, data, r.capability);
    expect((await worker.fetch(new Request(req.url, {method: req.method, headers: req.headers, body: data.slice().buffer}), bindings)).status).toBe(200);
    expect((await worker.fetch(new Request(req.url, {method: req.method, headers: req.headers, body: data.slice().buffer}), bindings)).status).toBe(200);
    expect((await call(a, "PUT", target, utf8("other"), r.capability)).status).toBe(409);
    const altered = await request(a, "PUT", target, utf8("other"), r.capability,
      req.headers.get("x-ritela-request")!, req.headers.get("x-ritela-time")!);
    expect((await worker.fetch(altered, bindings)).status).toBe(409);
    const count = await bindings.DB.prepare("SELECT COUNT(*) AS n FROM request_nonces").first<any>();
    await call(b, "GET", fetchPath(b)); await call(a, "GET", fetchPath(a));
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM request_nonces").first<any>()).n).toBe(count.n);
  });

  it("cancel before upload leaves a tombstone and revoke serializes with upload", async () => {
    const a = await enroll(), b = await enroll(); const r = await route(b, a), id = crypto.randomUUID();
    expect((await call(a, "DELETE", `/v1/routes/${r.id}/packets/${id}`)).status).toBe(200);
    expect((await call(a, "PUT", path(r, id), utf8("late"), r.capability)).status).toBe(200);
    expect((await (await call(b, "GET", fetchPath(b))).json() as any).packets).toHaveLength(0);
    await Promise.all([call(a, "PUT", path(r, crypto.randomUUID()), utf8("race"), r.capability),
      call(b, "DELETE", `/v1/routes/${r.id}`)]);
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM packets").first<any>()).n).toBe(0);
    expect((await bindings.DB.prepare("SELECT bytes FROM relay_state").first<any>()).bytes).toBe(0);
  });

  it("reserves daily quota atomically and rolls back failed batches", async () => {
    const a = await enroll(), b = await enroll(); const r = await route(b, a);
    await bindings.DB.prepare("INSERT INTO daily_usage(device_handle,day,bytes) VALUES(?,?,?)")
      .bind(a.handle, Math.floor(Date.now() / 86400000), 1048576 - 100).run();
    const results = await Promise.all([0, 1].map(() => call(a, "PUT", path(r, crypto.randomUUID()), new Uint8Array(75), r.capability)));
    expect(results.map(x => x.status).sort()).toEqual([200, 429]);
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM packets").first<any>()).n).toBe(1);
    expect((await bindings.DB.prepare("SELECT bytes FROM relay_state").first<any>()).bytes).toBe(75);
    expect((await bindings.DB.prepare("SELECT bytes FROM daily_usage WHERE device_handle=?").bind(a.handle).first<any>()).bytes).toBe(1048576 - 25);
  });

  it("bounds streamed uploads and fetch bytes; ACK is owner-only and atomic", async () => {
    const a = await enroll(), b = await enroll(), stranger = await enroll(); const r = await route(b, a);
    expect((await call(a, "PUT", path(r, crypto.randomUUID()), new Uint8Array(262145), r.capability)).status).toBe(413);
    const ids = [crypto.randomUUID(), crypto.randomUUID()];
    for (const id of ids) expect((await call(a, "PUT", path(r, id), new Uint8Array(262144), r.capability)).status).toBe(200);
    const fetched = await call(b, "GET", fetchPath(b)); const text = await fetched.text();
    expect(text.length).toBeLessThanOrEqual(512 * 1024); expect(JSON.parse(text).packets).toHaveLength(1);
    expect((await call(stranger, "POST", `/v1/devices/${b.handle}/ack`, {packets: [{route: r.id, id: ids[0]}]})).status).toBe(403);
    expect((await call(b, "POST", `/v1/devices/${b.handle}/ack`, {packets: [
      {route: r.id, id: ids[0]}, {route: random(), id: crypto.randomUUID()}]})).status).toBe(409);
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM packets").first<any>()).n).toBe(2);
    expect((await call(b, "POST", `/v1/devices/${b.handle}/ack`, {packets: [{route: r.id, id: ids[0]}]})).status).toBe(200);
    expect((await call(a, "PUT", path(r, ids[0]), new Uint8Array(262144), r.capability)).status).toBe(200);
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM packets").first<any>()).n).toBe(1);
  });

  it("CAS transfer needs both keys, fences old generation and is idempotent", async () => {
    const a = await enroll(), next = await enroll(), competitor = await enroll(), b = await enroll();
    const grant = random(), nextGrant = random();
    expect((await call(a, "POST", `/v1/authorities/${a.handle}/initialize`, {grant})).status).toBe(200);
    const r = await route(b, a, a);
    expect((await call(a, "PUT", path(r, crypto.randomUUID(), "AUTHOR", 1, grant), utf8("old"), r.capability)).status).toBe(200);
    async function proposal(device: Client) {
      const transition = crypto.randomUUID();
      const raw = transferBytes(a.handle, device.handle, 1, grant, nextGrant, transition);
      return {next: device.handle, transition, expected: 1, oldGrant: grant, newGrant: nextGrant,
        oldSignature: await sign(a, raw), nextSignature: await sign(device, raw)};
    }
    const first = await proposal(next), second = await proposal(competitor);
    expect((await call(a, "POST", `/v1/authorities/${a.handle}/transfer`, {...first, nextSignature: first.oldSignature})).status).toBe(403);
    const results = await Promise.all([call(a, "POST", `/v1/authorities/${a.handle}/transfer`, first),
      call(a, "POST", `/v1/authorities/${a.handle}/transfer`, second)]);
    expect(results.map(x => x.status).sort()).toEqual([200, 409]);
    const winner = results[0].status === 200 ? first : second;
    expect((await call(a, "POST", `/v1/authorities/${a.handle}/transfer`, winner)).status).toBe(200);
    expect((await call(a, "PUT", path(r, crypto.randomUUID(), "AUTHOR", 1, grant), utf8("stale"), r.capability)).status).toBe(409);
    expect((await bindings.DB.prepare("SELECT COUNT(*) AS n FROM packets").first<any>()).n).toBe(0);
  });

  it("expires without GET writes, cleans bounded batches and fails closed after restore epoch", async () => {
    const a = await enroll(), b = await enroll(); const r = await route(b, a);
    await call(a, "PUT", path(r, crypto.randomUUID()), utf8("expiry"), r.capability);
    await bindings.DB.prepare("UPDATE packets SET expires_at=?").bind(Date.now() - 1).run();
    expect((await (await call(b, "GET", fetchPath(b))).json() as any).packets).toHaveLength(0);
    const meta = await cleanup(bindings);
    expect(meta[2].meta.rows_written).toBeGreaterThan(0);
    expect((await bindings.DB.prepare("SELECT bytes FROM relay_state").first<any>()).bytes).toBe(0);
    const changed = {...bindings, RECOVERY_EPOCH: "new-external-epoch-00000000000000"};
    expect((await worker.fetch(await request(a, "GET", fetchPath(a)), changed)).status).toBe(503);
    await bindings.DB.prepare("UPDATE relay_state SET recovery_epoch=?").bind(changed.RECOVERY_EPOCH).run();
    expect((await worker.fetch(await request(a, "GET", fetchPath(a)), changed)).status).toBe(401);
  });

  it("serves a generic page without claiming links and supports revocation", async () => {
    const a=await enroll(), b=await enroll();
    const slot=random(), path="/v1/links/"+slot;
    const payload=random();
    expect((await call(a,"POST",path,{action:"create",payload})).status).toBe(200);
    const page=await worker.fetch(new Request("https://local/invite#"+slot),bindings);
    expect(page.status).toBe(200);
    expect(page.headers.get("Referrer-Policy")).toBe("no-referrer");
    const html=await page.text();
    expect(html).not.toContain(slot);
    expect(html).not.toContain(payload);
    expect((await worker.fetch(new Request("https://local/.well-known/assetlinks.json"),bindings)).status).toBe(200);
    expect((await call(b,"POST",path,{action:"cancel"})).status).not.toBe(200);
    expect((await call(a,"POST",path,{action:"cancel"})).status).toBe(200);
    expect((await call(b,"POST",path,{action:"join",payload:random()})).status).not.toBe(200);
  });

  it("requires both devices and allows only one guest", async () => {
    const a=await enroll(), b=await enroll(), c=await enroll();
    const path="/v1/links/"+random();
    const state=async (device: typeof a) => (await (await call(device,"GET",path)).json() as any).state;
    expect((await call(a,"POST",path,{action:"create",payload:random()})).status).toBe(200);
    expect(await state(a)).toBe("waiting");
    expect(await state(b)).toBe("closed");
    expect((await call(b,"POST",path,{action:"join",payload:random()})).status).toBe(200);
    expect((await call(c,"POST",path,{action:"join",payload:random()})).status).not.toBe(200);
    expect((await call(b,"POST",path,{action:"confirm",payload:random()})).status).toBe(200);
    expect(await state(a)).toBe("compare");
    expect((await call(a,"POST",path,{action:"confirm",payload:random()})).status).toBe(200);
    expect(await state(b)).toBe("connected");
    expect(await state(c)).toBe("closed");
    await bindings.DB.prepare("UPDATE invite_links SET expires=0").run();
    expect(await state(a)).toBe("closed");
  });

  it("stores one pairing reply until it expires", async () => {
    const a = await enroll(), b = await enroll();
    const slot = random();
    const expiresAt = Date.now() + 600000;
    expect((await call(a, "POST", "/v1/pairing", {slot, invitation: "signed-invite", expiresAt})).status).toBe(200);
    expect((await call(b, "POST", "/v1/pairing", {slot, invitation: "other", expiresAt})).status).toBe(200);
    expect((await (await call(b, "GET", "/v1/pairing/" + slot)).json() as any).invitation).toBe("signed-invite");
    await bindings.DB.prepare("UPDATE pairing_replies SET expires_at=?").bind(Date.now() - 1).run();
    expect((await (await call(a, "GET", "/v1/pairing/" + slot)).json() as any).invitation).toBeNull();
  });
});
