import { Auth, guard, hex, jsonBody, mutate, requireApi, sql } from "./auth";

type Invite = {owner:string;guest:string|null;offer:string;reply:string|null;
  owner_ok:number;guest_ok:number;expires:number};

// The secret stays in the URL fragment. Only its digest and sealed invitations reach D1.
export async function invitation(auth: Auth, slot: string, method: string) {
  requireApi(hex(slot));
  const me = auth.device.handle;
  if (method === "GET") {
    const row = await sql(auth,"SELECT * FROM invite_links WHERE slot=? AND expires>?",slot,auth.now).first<Invite>();
    if (!row || (me !== row.owner && me !== row.guest)) return {state:"closed"};
    const owner = me === row.owner;
    return {state:row.owner_ok && row.guest_ok ? "connected" : row.guest ? "compare" : "waiting",
      peer:owner ? row.reply : row.offer, confirmed:Boolean(owner ? row.owner_ok : row.guest_ok), expires:row.expires};
  }
  requireApi(method === "POST");
  const {action, payload} = jsonBody(auth);
  if (action === "create" || action === "join" || action === "confirm") {
    requireApi(typeof payload === "string" && /^[A-Za-z0-9+/_=-]{32,14000}$/.test(payload));
  }
  if (action === "create") {
    const expires = auth.now + 86400000;
    return mutate(auth,{expires},[
      guard(auth,"(SELECT count(*) FROM invite_links WHERE owner=? AND expires>?) < 8",me,auth.now),
      sql(auth,"INSERT INTO invite_links(slot,owner,offer,expires) VALUES (?,?,?,?)",slot,me,payload,expires)
    ]);
  }
  if (action === "join") {
    return mutate(auth,{ok:true},[
      guard(auth,"EXISTS(SELECT 1 FROM invite_links WHERE slot=? AND expires>? AND owner<>? AND (guest IS NULL OR guest=?))",slot,auth.now,me,me),
      sql(auth,"UPDATE invite_links SET guest=?,reply=? WHERE slot=? AND guest IS NULL",me,payload,slot)
    ]);
  }
  requireApi(action === "confirm" || action === "cancel");
  const member = guard(auth,"EXISTS(SELECT 1 FROM invite_links WHERE slot=? AND expires>? AND (owner=? OR guest=?)" +
    (action === "confirm" ? " AND guest IS NOT NULL)" : " AND NOT(owner_ok AND guest_ok))"),slot,auth.now,me,me);
  return mutate(auth,{ok:true},[member,action === "cancel"
    ? sql(auth,"DELETE FROM invite_links WHERE slot=?",slot)
    : sql(auth,"UPDATE invite_links SET offer=CASE WHEN owner=? AND owner_ok=0 THEN ? ELSE offer END," +
      "reply=CASE WHEN guest=? AND guest_ok=0 THEN ? ELSE reply END," +
      "owner_ok=MAX(owner_ok,owner=?), guest_ok=MAX(guest_ok,guest=?) WHERE slot=?",me,payload,me,payload,me,me,slot)]);
}

const cert = "08:22:34:BA:8E:F3:8C:1E:A3:3D:64:E1:3D:9B:03:15:37:0F:1D:F1:38:24:F9:AE:47:2B:CB:73:B8:09:4A:C1";
export function publicInvite(url: URL, english: boolean): Response | undefined {
  if (url.pathname === "/.well-known/assetlinks.json") {
    return Response.json([{relation:["delegate_permission/common.handle_all_urls"],
      target:{namespace:"android_app",package_name:"app.ritela",sha256_cert_fingerprints:[cert]}}]);
  }
  if (url.pathname !== "/invite") return;
  const [title,open,install,help] = english
    ? ["An invitation to Ritela","Open Ritela","Download for Android","After installation, open the original link again. If needed, use your system browser."]
    : ["Вас пригласили в Ritela","Открыть в Ritela","Скачать для Android","После установки снова нажмите ссылку в сообщении. Если приложение не открылось, попробуйте системный браузер."];
  return new Response(`<!doctype html><html lang="${english?"en":"ru"}"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Ritela</title>
<style>body{background:#fff8f4;color:#502d40;font:17px/1.5 system-ui;margin:0}main{max-width:24rem;margin:10vh auto;padding:24px}h1{line-height:1.15}a{display:block;color:inherit;text-align:center;padding:15px;margin:12px 0;border-radius:20px;border:1px solid #63364e;text-decoration:none}a[hidden]{display:none}a:first-of-type{background:#63364e;color:white}small{color:#69495a}</style>
<main><b>♡ Ritela</b><h1>${title}</h1><a href="/invite" id="open">${open}</a>
<a href="https://github.com/jeezab/ritela/releases/latest">${install}</a><small>${help}</small></main>
<script>if(/^#[a-f0-9]{64}$/.test(location.hash)){document.getElementById("open").href="intent://"+location.host+"/invite"+location.hash+"#Intent;scheme=https;package=app.ritela;end"}else{document.getElementById("open").hidden=true}</script></html>`,
    {headers:{"Content-Type":"text/html; charset=utf-8","Cache-Control":"no-store","Referrer-Policy":"no-referrer",
      "X-Robots-Tag":"noindex","Content-Security-Policy":"default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'"}});
}
