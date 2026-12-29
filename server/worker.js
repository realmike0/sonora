// Server Wrapped di Sonora (Cloudflare Worker + D1). Segreti: BREVO_KEY, SENDER_EMAIL, TELEGRAM_BOT_TOKEN, SERVER_KEY, ADMIN_KEY.
const J = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { "content-type": "application/json" } });
const err = (m, s = 400) => J({ error: m }, s);

async function sha(s) {
  const b = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, "0")).join("");
}
const rnd = (n) => [...crypto.getRandomValues(new Uint8Array(n))].map((x) => x.toString(16).padStart(2, "0")).join("");
const validEmail = (e) => typeof e === "string" && e.length < 200 && /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(e);


const tgApi = (env, method, body) =>
  fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/${method}`, {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body),
  });

// Id del Wrapped: con SERVER_KEY è un'impronta con chiave (non ricavabile da email/numero); le vecchie passano al primo accesso.
const wid = async (env, kind, value) => (keyReady(env) ? hmac(env, kind + value) : sha(kind === "tel:" ? "tel:" + value : value));
async function moveWrappedId(env, oldId, newId) {
  if (!oldId || oldId === newId) return;
  if (!(await env.DB.prepare("SELECT 1 FROM users WHERE id=?").bind(oldId).first())) return;
  if (await env.DB.prepare("SELECT 1 FROM users WHERE id=?").bind(newId).first()) return;
  await env.DB.batch([
    env.DB.prepare("UPDATE events SET user_id=? WHERE user_id=?").bind(newId, oldId),
    env.DB.prepare("UPDATE tokens SET user_id=? WHERE user_id=?").bind(newId, oldId),
    env.DB.prepare("UPDATE users SET id=? WHERE id=?").bind(newId, oldId),
  ]);
}
async function newToken(env, uid) {
  await env.DB.prepare("INSERT OR IGNORE INTO users(id,created) VALUES(?,?)").bind(uid, Date.now()).run();
  const token = rnd(32);
  await env.DB.prepare("INSERT INTO tokens(token_hash,user_id) VALUES(?,?)").bind(await sha(token), uid).run();
  return token;
}



// ───────── Chiavi del server (segreto SERVER_KEY): email cifrate, impronte con chiave, IP in hash ─────────
const enc = new TextEncoder();
const hex = (buf) => [...new Uint8Array(buf)].map((x) => x.toString(16).padStart(2, "0")).join("");
const unhex = (h) => Uint8Array.from(h.match(/../g).map((x) => parseInt(x, 16)));
const keyReady = (env) => typeof env.SERVER_KEY === "string" && env.SERVER_KEY.length >= 16;
async function hmac(env, s) {
  const k = await crypto.subtle.importKey("raw", enc.encode("hmac:" + env.SERVER_KEY), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return hex(await crypto.subtle.sign("HMAC", k, enc.encode(s)));
}
async function aesKey(env) {
  const d = await crypto.subtle.digest("SHA-256", enc.encode("enc:" + env.SERVER_KEY));
  return crypto.subtle.importKey("raw", d, "AES-GCM", false, ["encrypt", "decrypt"]);
}
async function seal(env, text) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = await crypto.subtle.encrypt({ name: "AES-GCM", iv }, await aesKey(env), enc.encode(text));
  return hex(iv) + ":" + hex(ct);
}
async function unseal(env, s) {
  const [i, c] = String(s).split(":");
  const pt = await crypto.subtle.decrypt({ name: "AES-GCM", iv: unhex(i) }, await aesKey(env), unhex(c));
  return new TextDecoder().decode(pt);
}
async function sendMail(env, to, subject, text) {
  const r = await fetch("https://api.brevo.com/v3/smtp/email", {
    method: "POST",
    headers: { "api-key": env.BREVO_KEY, "content-type": "application/json" },
    body: JSON.stringify({ sender: { name: "Sonora", email: env.SENDER_EMAIL }, to: [{ email: to }], subject, textContent: text }),
  });
  return r.ok;
}
// Genera e invia il codice di verifica email di 6 cifre (valido 10 minuti).
async function issueCode(env, uid, email) {
  const code = String(100000 + (crypto.getRandomValues(new Uint32Array(1))[0] % 900000));
  const now = Date.now();
  await env.DB.prepare("UPDATE sid_mail SET code_hash=?, exp=?, attempts=0, last_sent=? WHERE user_id=?")
    .bind(await sha(uid + code), now + 10 * 60000, now, uid).run();
  return sendMail(env, email, "Verifica il tuo Sonora ID", `Il tuo codice di verifica Sonora è ${code}. Vale 10 minuti. Se non l'hai richiesto, ignora questa email.`);
}
const isBanned = async (env, k) => !!(k && (await env.DB.prepare("SELECT 1 FROM sid_ban WHERE k=?").bind(k).first()));
// Sospensione temporanea: restituisce la data di fine (ms) se l'utente è sospeso, altrimenti 0.
const suspendedUntil = async (env, uid) => {
  const r = await env.DB.prepare("SELECT until FROM sid_susp WHERE user_id=?").bind(uid).first();
  return r && r.until > Date.now() ? r.until : 0;
};
const suspMsg = (until) => "Account sospeso fino al " + new Date(until).toLocaleDateString("it-IT");
const isVerified = async (env, uid) => {
  const m = await env.DB.prepare("SELECT verified FROM sid_mail WHERE user_id=?").bind(uid).first();
  return !!(m && m.verified);
};

// ───────── Sonora ID (email + password): sincronizza i brani preferiti ─────────
async function pbkdf2(pw, saltHex) {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(pw), "PBKDF2", false, ["deriveBits"]);
  const salt = Uint8Array.from(saltHex.match(/../g).map((h) => parseInt(h, 16)));
  const bits = await crypto.subtle.deriveBits({ name: "PBKDF2", hash: "SHA-256", salt, iterations: 100000 }, key, 256);
  return [...new Uint8Array(bits)].map((x) => x.toString(16).padStart(2, "0")).join("");
}
const sameStr = (a, b) => {
  if (a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return d === 0;
};
// Conta i tentativi per ora; restituisce true se il limite è superato.
async function tooMany(env, key, max) {
  const k = key + ":" + Math.floor(Date.now() / 3600000);
  const row = await env.DB.prepare("SELECT n FROM rl WHERE k=?").bind(k).first();
  if (row && row.n >= max) return true;
  await env.DB.prepare("INSERT INTO rl(k,n) VALUES(?,1) ON CONFLICT(k) DO UPDATE SET n=n+1").bind(k).run();
  return false;
}
async function passwordOk(env, uid, pw) {
  if (typeof pw !== "string" || pw.length > 200) return false;
  const u = await env.DB.prepare("SELECT salt,pw_hash FROM sid_users WHERE user_id=?").bind(uid).first();
  return !!u && sameStr(await pbkdf2(pw, u.salt), u.pw_hash);
}
const SID_TTL = 90 * 86400000; // le sessioni durano 90 giorni
// Dispositivo di una sessione: id casuale generato dall'app (mai l'IP in chiaro), nome, luogo approssimativo.
const devInfo = (req) => {
  const ip = req.headers.get("cf-connecting-ip") || "";
  const masked = ip.includes(":") ? ip.split(":").slice(0, 3).join(":") + ":…" : ip.split(".").slice(0, 2).join(".") + ".x.x";
  const cf = req.cf || {};
  return {
    id: String(req.headers.get("x-device-id") || "").replace(/[^\w-]/g, "").slice(0, 64),
    name: String(req.headers.get("x-device-name") || "").replace(/[\u0000-\u001f<>]/g, " ").trim().slice(0, 60) || "Dispositivo sconosciuto",
    place: [cf.city, cf.country].filter(Boolean).join(", ").slice(0, 80), masked,
  };
};
async function newSidToken(env, uid, req) {
  const token = rnd(32);
  const th = await sha(token);
  const d = req ? devInfo(req) : null;
  const now = Date.now();
  const batch = [];
  // Stesso dispositivo = stessa sessione: le vecchie sessioni di quel dispositivo vengono sostituite.
  if (d && d.id) {
    const dh = await sha(uid + d.id);
    batch.push(
      env.DB.prepare("DELETE FROM sid_tokens WHERE token_hash IN (SELECT token_hash FROM sid_dev WHERE user_id=? AND dev_id=?)").bind(uid, dh),
      env.DB.prepare("DELETE FROM sid_dev WHERE user_id=? AND dev_id=?").bind(uid, dh),
    );
  }
  batch.push(
    env.DB.prepare("INSERT INTO sid_tokens(token_hash,user_id) VALUES(?,?)").bind(th, uid),
    env.DB.prepare("INSERT OR REPLACE INTO sid_tok_meta(token_hash,created) VALUES(?,?)").bind(th, now),
  );
  if (d) batch.push(env.DB.prepare("INSERT OR REPLACE INTO sid_dev(token_hash,user_id,dev_id,name,place,ip_mask,created,last) VALUES(?,?,?,?,?,?,?,?)")
    .bind(th, uid, d.id ? await sha(uid + d.id) : "", d.name, d.place, d.masked, now, now));
  await env.DB.batch(batch);
  return token;
}
// Email "nuovo accesso": solo se il dispositivo non è mai stato usato con questo account e l'account ne ha già altri.
async function notifyNewLogin(env, req, uid, email) {
  if (!keyReady(env) || !email) return;
  const d = devInfo(req);
  const dh = d.id ? await sha(uid + d.id) : "";
  const any = await env.DB.prepare("SELECT 1 AS x FROM sid_dev WHERE user_id=? LIMIT 1").bind(uid).first();
  if (!any) return;
  const known = dh && (await env.DB.prepare("SELECT 1 AS x FROM sid_dev WHERE user_id=? AND dev_id=? LIMIT 1").bind(uid, dh).first());
  if (known) return;
  const when = new Date().toLocaleString("it-IT", { timeZone: "Europe/Rome" });
  await sendMail(env, email, "Nuovo accesso al tuo Sonora ID",
    `Qualcuno ha effettuato l'accesso al tuo Sonora ID.\n\nDispositivo: ${d.name}\nPosizione approssimativa: ${d.place || "sconosciuta"}\nIP: ${d.masked}\nQuando: ${when}\n\nSei stato tu? Allora non devi fare niente.\nSe non sei stato tu, apri Sonora → Gestisci → Dispositivi collegati, scollega il dispositivo e cambia la password.`).catch(() => false);
}
async function sidFrom(req, env) {
  const m = (req.headers.get("authorization") || "").match(/^Bearer (.+)$/);
  if (!m) return null;
  const th = await sha(m[1]);
  const r = await env.DB.prepare("SELECT t.user_id, k.created FROM sid_tokens t LEFT JOIN sid_tok_meta k ON k.token_hash=t.token_hash WHERE t.token_hash=?").bind(th).first();
  if (!r) return null;
  const now = Date.now();
  if (r.created == null) {
    // Sessioni create prima della scadenza: la durata parte dal primo utilizzo.
    await env.DB.prepare("INSERT OR IGNORE INTO sid_tok_meta(token_hash,created) VALUES(?,?)").bind(th, now).run();
  } else if (now - r.created > SID_TTL) {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM sid_tokens WHERE token_hash=?").bind(th),
      env.DB.prepare("DELETE FROM sid_tok_meta WHERE token_hash=?").bind(th),
      env.DB.prepare("DELETE FROM sid_dev WHERE token_hash=?").bind(th),
    ]);
    return null;
  }
  return r.user_id;
}
async function sonoraId(req, env, path) {
  const ip = (await sha(req.headers.get("cf-connecting-ip") || "x")).slice(0, 24);
  if (req.method === "POST" && path === "/v1/id/register") {
    if (!keyReady(env)) return err("Server non configurato", 503);
    const { email: raw, password } = await req.json();
    if (!validEmail(raw)) return err("Email non valida");
    if (typeof password !== "string" || password.length < 8 || password.length > 200) return err("La password deve avere almeno 8 caratteri");
    if (await tooMany(env, "reg:" + ip, 10)) return err("Troppi tentativi, riprova più tardi", 429);
    const iph = await hmac(env, "ip:" + (req.headers.get("cf-connecting-ip") || "x"));
    if (await isBanned(env, "ip:" + iph)) return err("Registrazione non disponibile", 403);
    const email = raw.trim().toLowerCase();
    const eh = await hmac(env, "sid:" + email);
    const legacy = await sha("sid:" + email);
    if (await env.DB.prepare("SELECT 1 FROM sid_users WHERE email_hash IN (?,?)").bind(eh, legacy).first()) return err("Esiste già un Sonora ID con questa email", 409);
    const salt = rnd(16);
    const uid = "sid_" + rnd(12);
    await env.DB.prepare("INSERT INTO sid_users(email_hash,user_id,salt,pw_hash,created) VALUES(?,?,?,?,?)")
      .bind(eh, uid, salt, await pbkdf2(password, salt), Date.now()).run();
    await env.DB.prepare("INSERT INTO sid_mail(user_id,email_enc,verified,code_hash,exp,attempts,last_sent) VALUES(?,?,0,'',0,0,0)").bind(uid, await seal(env, email)).run();
    if (!(await issueCode(env, uid, email))) {
      await env.DB.batch([env.DB.prepare("DELETE FROM sid_mail WHERE user_id=?").bind(uid), env.DB.prepare("DELETE FROM sid_users WHERE user_id=?").bind(uid)]);
      return err("Invio email non riuscito: controlla l'indirizzo e riprova", 502);
    }
    return J({ token: await newSidToken(env, uid, req), verified: false });
  }
  if (req.method === "POST" && path === "/v1/id/login") {
    const { email: raw, password } = await req.json();
    if (!validEmail(raw) || typeof password !== "string" || password.length > 200) return err("Email o password non corretti", 401);
    const email = raw.trim().toLowerCase();
    const legacy = await sha("sid:" + email);
    if ((await tooMany(env, "login:" + legacy + ":" + ip, 10)) || (await tooMany(env, "loginip:" + ip, 40))) return err("Troppi tentativi, riprova più tardi", 429);
    let u = null, migrate = false, eh = null;
    if (keyReady(env)) {
      eh = await hmac(env, "sid:" + email);
      u = await env.DB.prepare("SELECT user_id,salt,pw_hash FROM sid_users WHERE email_hash=?").bind(eh).first();
    }
    if (!u) {
      u = await env.DB.prepare("SELECT user_id,salt,pw_hash FROM sid_users WHERE email_hash=?").bind(legacy).first();
      migrate = !!u;
    }
    if (!u || !sameStr(await pbkdf2(password, u.salt), u.pw_hash)) return err("Email o password non corretti", 401);
    if (await isBanned(env, "user:" + u.user_id)) return err("Account sospeso", 403);
    // Account creati prima della verifica: passano all'impronta con chiave e salvano l'email cifrata.
    if (migrate && keyReady(env)) {
      await env.DB.batch([
        env.DB.prepare("UPDATE sid_users SET email_hash=? WHERE user_id=?").bind(eh, u.user_id),
        env.DB.prepare("INSERT OR IGNORE INTO sid_mail(user_id,email_enc,verified,code_hash,exp,attempts,last_sent) VALUES(?,?,0,'',0,0,0)").bind(u.user_id, await seal(env, email)),
      ]);
      await issueCode(env, u.user_id, email).catch(() => false);
    }
    await notifyNewLogin(env, req, u.user_id, email);
    return J({ token: await newSidToken(env, u.user_id, req), verified: await isVerified(env, u.user_id) });
  }
  const uid = await sidFrom(req, env);
  if (!uid) return err("Non autorizzato", 401);
  if (req.method === "GET" && path === "/v1/id/me") {
    const m = await env.DB.prepare("SELECT email_enc,verified FROM sid_mail WHERE user_id=?").bind(uid).first();
    return J({ verified: !!(m && m.verified), email: m && keyReady(env) ? await unseal(env, m.email_enc).catch(() => null) : null });
  }
  if (req.method === "POST" && path === "/v1/id/verify") {
    const { code } = await req.json();
    if (!/^\d{6}$/.test(String(code))) return err("Il codice ha 6 cifre");
    const m = await env.DB.prepare("SELECT verified,code_hash,exp,attempts FROM sid_mail WHERE user_id=?").bind(uid).first();
    if (!m) return err("Nessuna verifica in corso", 404);
    if (m.verified) return J({ verified: true });
    if (!m.code_hash || m.exp < Date.now() || m.attempts >= 5) return err("Codice scaduto: chiedine uno nuovo");
    if (!sameStr(m.code_hash, await sha(uid + String(code)))) {
      await env.DB.prepare("UPDATE sid_mail SET attempts=attempts+1 WHERE user_id=?").bind(uid).run();
      return err("Codice errato");
    }
    await env.DB.prepare("UPDATE sid_mail SET verified=1, code_hash='' WHERE user_id=?").bind(uid).run();
    return J({ verified: true });
  }
  if (req.method === "POST" && path === "/v1/id/resend") {
    if (!keyReady(env)) return err("Server non configurato", 503);
    const m = await env.DB.prepare("SELECT email_enc,verified,last_sent FROM sid_mail WHERE user_id=?").bind(uid).first();
    if (!m) return err("Nessuna verifica in corso", 404);
    if (m.verified) return J({ verified: true });
    if (Date.now() - m.last_sent < 60000) return err("Aspetta un minuto prima di chiedere un altro codice", 429);
    if (await tooMany(env, "vr:" + uid, 5)) return err("Troppi codici richiesti, riprova più tardi", 429);
    if (!(await issueCode(env, uid, await unseal(env, m.email_enc)))) return err("Invio email non riuscito", 502);
    return J({ ok: true });
  }
  if (req.method === "POST" && path === "/v1/id/sync") {
    const { likes, removed } = await req.json();
    const L = Array.isArray(likes) ? likes.slice(0, 1000) : [];
    const R = Array.isArray(removed) ? removed.slice(0, 1000) : [];
    const now = Date.now();
    const up = env.DB.prepare("INSERT OR IGNORE INTO sid_likes(user_id,track_id,title,artist,thumb,dur,ts) VALUES(?,?,?,?,?,?,?)");
    const del = env.DB.prepare("DELETE FROM sid_likes WHERE user_id=? AND track_id=?");
    const batch = [
      ...L.filter((t) => t && typeof t.id === "string").map((t, i) =>
        up.bind(uid, t.id.slice(0, 40), String(t.title || "").slice(0, 200), String(t.artist || "").slice(0, 200), String(t.thumb || "").slice(0, 400), Math.max(0, +t.dur || 0), now - i)),
      ...R.filter((x) => typeof x === "string").map((x) => del.bind(uid, x.slice(0, 40))),
    ];
    if (batch.length) await env.DB.batch(batch);
    const rows = await env.DB.prepare("SELECT track_id,title,artist,thumb,dur FROM sid_likes WHERE user_id=? ORDER BY ts DESC LIMIT 5000").bind(uid).all();
    return J({ likes: rows.results.map((r) => ({ id: r.track_id, title: r.title, artist: r.artist, thumb: r.thumb, dur: r.dur })) });
  }
  if (req.method === "POST" && path === "/v1/id/sync-playlists") {
    const b = await req.json();
    const P = Array.isArray(b.playlists) ? b.playlists.slice(0, 60) : [];
    const R = Array.isArray(b.removed) ? b.removed.slice(0, 200) : [];
    const rows = await env.DB.prepare("SELECT pl_id,name,tracks,updated,deleted FROM sid_pl WHERE user_id=?").bind(uid).all();
    const cur = new Map(rows.results.map((r) => [r.pl_id, r]));
    const now = Date.now();
    const up = env.DB.prepare("INSERT INTO sid_pl(user_id,pl_id,name,tracks,updated,deleted) VALUES(?,?,?,?,?,0) ON CONFLICT(user_id,pl_id) DO UPDATE SET name=excluded.name,tracks=excluded.tracks,updated=excluded.updated,deleted=0");
    const tomb = env.DB.prepare("INSERT INTO sid_pl(user_id,pl_id,name,tracks,updated,deleted) VALUES(?,?,'','[]',?,1) ON CONFLICT(user_id,pl_id) DO UPDATE SET name='',tracks='[]',updated=excluded.updated,deleted=1");
    const batch = [];
    for (const pl of P) {
      if (!pl || typeof pl.id !== "string" || !Array.isArray(pl.tracks)) continue;
      const id = pl.id.slice(0, 60), upd = Math.min(now, Math.max(0, +pl.updated || 0));
      const old = cur.get(id);
      if (old && old.updated >= upd) continue; // sul server c'è una versione più recente (o una cancellazione)
      const tracks = pl.tracks.slice(0, 500).filter((t) => t && typeof t.id === "string").map((t) => ({
        id: t.id.slice(0, 40), title: String(t.title || "").slice(0, 200), artist: String(t.artist || "").slice(0, 200), thumb: String(t.thumb || "").slice(0, 400), dur: Math.max(0, +t.dur || 0),
      }));
      const name = String(pl.name || "Playlist").slice(0, 80);
      batch.push(up.bind(uid, id, name, JSON.stringify(tracks), upd));
      cur.set(id, { pl_id: id, name, tracks: JSON.stringify(tracks), updated: upd, deleted: 0 });
    }
    for (const x of R) {
      if (typeof x !== "string") continue;
      const id = x.slice(0, 60);
      batch.push(tomb.bind(uid, id, now));
      cur.set(id, { pl_id: id, name: "", tracks: "[]", updated: now, deleted: 1 });
    }
    if (batch.length) await env.DB.batch(batch);
    return J({ playlists: [...cur.values()].map((r) => ({ id: r.pl_id, name: r.name, updated: r.updated, deleted: !!r.deleted, tracks: r.deleted ? [] : JSON.parse(r.tracks || "[]") })) });
  }
  if (req.method === "GET" && path === "/v1/id/devices") {
    const m = (req.headers.get("authorization") || "").match(/^Bearer (.+)$/);
    const cur = await sha(m[1]);
    const rows = await env.DB.prepare("SELECT d.token_hash,d.name,d.place,d.ip_mask,d.created,d.last FROM sid_dev d JOIN sid_tokens t ON t.token_hash=d.token_hash WHERE d.user_id=? ORDER BY d.last DESC LIMIT 30").bind(uid).all();
    await env.DB.prepare("UPDATE sid_dev SET last=? WHERE token_hash=?").bind(Date.now(), cur).run();
    return J({ items: rows.results.map((r) => ({ id: r.token_hash.slice(0, 16), name: r.name, place: r.place, ip: r.ip_mask, created: r.created, last: r.last, current: r.token_hash === cur })) });
  }
  if (req.method === "POST" && path === "/v1/id/devices/revoke") {
    const b = await req.json();
    if (await tooMany(env, "pwchk:" + uid, 8)) return err("Troppi tentativi, riprova più tardi", 429);
    if (!(await passwordOk(env, uid, b.password))) return err("Password non corretta", 403);
    const m = (req.headers.get("authorization") || "").match(/^Bearer (.+)$/);
    const cur = await sha(m[1]);
    if (b.all === true) {
      await env.DB.batch([
        env.DB.prepare("DELETE FROM sid_dev WHERE user_id=? AND token_hash<>?").bind(uid, cur),
        env.DB.prepare("DELETE FROM sid_tokens WHERE user_id=? AND token_hash<>?").bind(uid, cur),
      ]);
      return J({ ok: true });
    }
    if (!/^[a-f0-9]{16}$/.test(String(b.id))) return err("Dispositivo non valido");
    const t = await env.DB.prepare("SELECT token_hash FROM sid_tokens WHERE user_id=? AND token_hash LIKE ?").bind(uid, b.id + "%").first();
    if (t && t.token_hash !== cur) {
      await env.DB.batch([
        env.DB.prepare("DELETE FROM sid_tokens WHERE token_hash=?").bind(t.token_hash),
        env.DB.prepare("DELETE FROM sid_dev WHERE token_hash=?").bind(t.token_hash),
      ]);
    }
    return J({ ok: true });
  }
  if (req.method === "POST" && path === "/v1/id/password") {
    const b = await req.json();
    if (await tooMany(env, "pwchk:" + uid, 8)) return err("Troppi tentativi, riprova più tardi", 429);
    if (!(await passwordOk(env, uid, b.old))) return err("Password attuale non corretta", 403);
    if (typeof b.new !== "string" || b.new.length < 8 || b.new.length > 200) return err("La nuova password deve avere almeno 8 caratteri");
    const m = (req.headers.get("authorization") || "").match(/^Bearer (.+)$/);
    const cur = await sha(m[1]);
    const salt = rnd(16);
    await env.DB.batch([
      env.DB.prepare("UPDATE sid_users SET salt=?, pw_hash=? WHERE user_id=?").bind(salt, await pbkdf2(b.new, salt), uid),
      env.DB.prepare("DELETE FROM sid_tokens WHERE user_id=? AND token_hash<>?").bind(uid, cur),
      env.DB.prepare("DELETE FROM sid_dev WHERE user_id=? AND token_hash<>?").bind(uid, cur),
    ]);
    const mm = await env.DB.prepare("SELECT email_enc FROM sid_mail WHERE user_id=?").bind(uid).first();
    if (mm && keyReady(env)) sendMail(env, await unseal(env, mm.email_enc), "La password di Sonora è stata cambiata", "La password del tuo Sonora ID è stata cambiata e gli altri dispositivi sono stati scollegati.\nSe non sei stato tu, contattaci su Telegram: t.me/sonoraclient").catch(() => 0);
    return J({ ok: true });
  }
  if (req.method === "POST" && path === "/v1/id/email/start") {
    if (!keyReady(env)) return err("Server non configurato", 503);
    const b = await req.json();
    if (await tooMany(env, "pwchk:" + uid, 8)) return err("Troppi tentativi, riprova più tardi", 429);
    if (!(await passwordOk(env, uid, b.password))) return err("Password non corretta", 403);
    if (!validEmail(b.email)) return err("Email non valida");
    const email = String(b.email).trim().toLowerCase();
    const nh = await hmac(env, "sid:" + email);
    if (await env.DB.prepare("SELECT 1 AS x FROM sid_users WHERE email_hash=?").bind(nh).first()) return err("Questa email è già usata da un altro account");
    if (await tooMany(env, "emchg:" + uid, 5)) return err("Troppi codici richiesti, riprova più tardi", 429);
    const code = String(100000 + (crypto.getRandomValues(new Uint32Array(1))[0] % 900000));
    await env.DB.prepare("INSERT OR REPLACE INTO sid_mail_chg(user_id,email_enc,new_hash,code_hash,exp,attempts) VALUES(?,?,?,?,?,0)")
      .bind(uid, await seal(env, email), nh, await sha("chg" + uid + code), Date.now() + 10 * 60000).run();
    if (!(await sendMail(env, email, "Conferma la nuova email di Sonora", `Il codice per confermare la nuova email del tuo Sonora ID è ${code}. Vale 10 minuti. Se non l'hai richiesto, ignora questa email.`))) return err("Invio email non riuscito: controlla l'indirizzo", 502);
    return J({ ok: true });
  }
  if (req.method === "POST" && path === "/v1/id/email/confirm") {
    const { code } = await req.json();
    if (!/^\d{6}$/.test(String(code))) return err("Il codice ha 6 cifre");
    const c = await env.DB.prepare("SELECT email_enc,new_hash,code_hash,exp,attempts FROM sid_mail_chg WHERE user_id=?").bind(uid).first();
    if (!c) return err("Nessun cambio email in corso", 404);
    if (c.exp < Date.now() || c.attempts >= 5) return err("Codice scaduto: ricomincia");
    if (!sameStr(c.code_hash, await sha("chg" + uid + String(code)))) {
      await env.DB.prepare("UPDATE sid_mail_chg SET attempts=attempts+1 WHERE user_id=?").bind(uid).run();
      return err("Codice errato");
    }
    const old = await env.DB.prepare("SELECT email_enc FROM sid_mail WHERE user_id=?").bind(uid).first();
    await env.DB.batch([
      env.DB.prepare("UPDATE sid_users SET email_hash=? WHERE user_id=?").bind(c.new_hash, uid),
      env.DB.prepare("INSERT OR REPLACE INTO sid_mail(user_id,email_enc,verified,code_hash,exp,attempts,last_sent) VALUES(?,?,1,'',0,0,0)").bind(uid, c.email_enc),
      env.DB.prepare("DELETE FROM sid_mail_chg WHERE user_id=?").bind(uid),
    ]);
    if (old) sendMail(env, await unseal(env, old.email_enc), "La email di Sonora è stata cambiata", "L'email del tuo Sonora ID è stata cambiata. Se non sei stato tu, contattaci su Telegram: t.me/sonoraclient").catch(() => 0);
    return J({ ok: true, email: await unseal(env, c.email_enc) });
  }
  if (req.method === "POST" && path === "/v1/id/logout") {
    const m = (req.headers.get("authorization") || "").match(/^Bearer (.+)$/);
    const lh = await sha(m[1]);
    await env.DB.batch([env.DB.prepare("DELETE FROM sid_tokens WHERE token_hash=?").bind(lh), env.DB.prepare("DELETE FROM sid_dev WHERE token_hash=?").bind(lh)]);
    return J({ ok: true });
  }
  if (req.method === "DELETE" && path === "/v1/id") {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM sid_likes WHERE user_id=?").bind(uid),
      env.DB.prepare("DELETE FROM sid_ded_meta WHERE user_id=?").bind(uid),
      env.DB.prepare("DELETE FROM sid_ded WHERE user_id=?").bind(uid),
      env.DB.prepare("DELETE FROM sid_mail WHERE user_id=?").bind(uid),
      env.DB.prepare("DELETE FROM sid_tokens WHERE user_id=?").bind(uid),
      env.DB.prepare("DELETE FROM sid_dev WHERE user_id=?").bind(uid),
      env.DB.prepare("DELETE FROM sid_mail_chg WHERE user_id=?").bind(uid),
      env.DB.prepare("DELETE FROM sid_users WHERE user_id=?").bind(uid),
    ]);
    return J({ ok: true });
  }
  return err("Non trovato", 404);
}

// ───────── AI (Cloudflare Workers AI): voti, scelte giornaliere, ordine dei brani ─────────
const AI_MODEL = "@cf/meta/llama-3.1-8b-instruct";

// ───────── Dediche: visibili a tutti gli utenti registrati ─────────
const BAD_MSG = /(https?:\/\/|www\.|\.com\b|\.it\b|t\.me\/|@\w{3,}|\+?\d[\d\s]{8,})/i;
const clean = (s, n) => String(s || "").replace(/[\u0000-\u001f<>]/g, " ").replace(/\s+/g, " ").trim().slice(0, n);
async function dedRoutes(req, env, path) {
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);
  if (req.method === "GET" && path === "/v1/id/ded") {
    const rows = await env.DB.prepare(
      "SELECT id,user_id,from_name,to_name,msg,track_id,title,artist,thumb,ts FROM sid_ded WHERE hidden=0 ORDER BY ts DESC LIMIT 60"
    ).all();
    return J({ items: rows.results.map((r) => ({
      id: r.id, from: r.from_name, to: r.to_name, msg: r.msg, track: r.track_id, title: r.title,
      artist: r.artist, thumb: r.thumb, ts: r.ts, mine: r.user_id === uid,
    })) });
  }
  if (req.method === "POST" && path === "/v1/id/ded") {
    if (!(await isVerified(env, uid))) return err("Verifica la tua email per scrivere dediche", 403);
    const susp = await suspendedUntil(env, uid);
    if (susp) return err(suspMsg(susp), 403);
    const iph = keyReady(env) ? await hmac(env, "ip:" + (req.headers.get("cf-connecting-ip") || "x")) : "";
    if ((await isBanned(env, "user:" + uid)) || (await isBanned(env, "ip:" + iph))) return err("Non puoi scrivere dediche", 403);
    if (await tooMany(env, "ded:" + uid, 5)) return err("Troppe dediche, riprova più tardi", 429);
    const b = await req.json();
    const to = clean(b.to, 30), from = clean(b.from, 24) || "Anonimo", msg = clean(b.msg, 160);
    const track = clean(b.track, 40);
    const title = clean(b.title, 200), artist = clean(b.artist, 200);
    if (!/^[\w-]{11}$/.test(track) || !to) return err("Scegli un brano e a chi dedicarlo");
    if (BAD_MSG.test([msg, to, from, title, artist].join(" ").normalize("NFKC"))) return err("Link e contatti non sono ammessi nelle dediche");
    const id = rnd(8);
    await env.DB.prepare("INSERT INTO sid_ded(id,user_id,from_name,to_name,msg,track_id,title,artist,thumb,ts) VALUES(?,?,?,?,?,?,?,?,?,?)")
      .bind(id, uid, from, to, msg, track, title, artist, "https://i.ytimg.com/vi/" + track + "/mqdefault.jpg", Date.now()).run();
    // L'impronta dell'IP serve solo a ripulire lo spam: si azzera dopo 30 giorni.
    await env.DB.batch([
      env.DB.prepare("INSERT INTO sid_ded_meta(ded_id,user_id,ip_hash,ts) VALUES(?,?,?,?)").bind(id, uid, iph, Date.now()),
      env.DB.prepare("UPDATE sid_ded_meta SET ip_hash='' WHERE ts<?").bind(Date.now() - 30 * 86400000),
    ]);
    return J({ ok: true, id });
  }
  const m = path.match(/^\/v1\/id\/ded\/([a-f0-9]{16})(\/report)?$/);
  if (m) {
    if (req.method === "DELETE" && !m[2]) {
      await env.DB.prepare("DELETE FROM sid_ded WHERE id=? AND user_id=?").bind(m[1], uid).run();
      return J({ ok: true });
    }
    if (req.method === "POST" && m[2]) {
      await env.DB.prepare("INSERT OR IGNORE INTO sid_ded_reports(ded_id,user_id) VALUES(?,?)").bind(m[1], uid).run();
      const n = await env.DB.prepare("SELECT COUNT(*) AS n FROM sid_ded_reports WHERE ded_id=?").bind(m[1]).first();
      if (n && n.n >= 3) await env.DB.prepare("UPDATE sid_ded SET hidden=1 WHERE id=?").bind(m[1]).run();
      return J({ ok: true });
    }
  }
  return err("Non trovato", 404);
}


// ───────── Ruoli (admin / moderatori), posta in arrivo, ticket ─────────
const ADMIN_PREFIX = "sid_6aee"; // l'id che inizia così è sempre l'amministratore
const isAdminUid = (uid) => !!uid && uid.startsWith(ADMIN_PREFIX);
async function roleOf(env, uid) {
  if (isAdminUid(uid)) return { role: "admin", since: 0 };
  const m = uid ? await env.DB.prepare("SELECT since FROM sid_mod WHERE user_id=?").bind(uid).first() : null;
  return m ? { role: "mod", since: m.since } : { role: "user", since: 0 };
}
async function notify(env, uid, kind, text) {
  await env.DB.prepare("INSERT INTO sid_inbox(id,user_id,kind,text,ts) VALUES(?,?,?,?,?)").bind(rnd(8), uid, kind, clean(text, 600), Date.now()).run();
}
// Azioni sugli utenti, usate sia dall'app Admin sia dai moderatori (con limiti).
async function userAction(env, uid, action, o) {
  const k = "user:" + uid;
  if (action === "ban") {
    await env.DB.prepare("INSERT OR IGNORE INTO sid_ban(k,ts) VALUES(?,?)").bind(k, Date.now()).run();
    await notify(env, uid, "ban", "Il tuo account è stato bannato: non puoi più commentare né scrivere dediche. Se pensi sia un errore, apri un ticket.");
  } else if (action === "unban") {
    await env.DB.prepare("DELETE FROM sid_ban WHERE k=?").bind(k).run();
    await notify(env, uid, "info", "Il ban al tuo account è stato tolto.");
  } else if (action === "suspend") {
    const days = Math.max(1, Math.min(o.maxDays || 365, parseInt(o.days) || 7));
    const until = Date.now() + days * 86400000;
    await env.DB.prepare("INSERT INTO sid_susp(user_id,until) VALUES(?,?) ON CONFLICT(user_id) DO UPDATE SET until=excluded.until").bind(uid, until).run();
    await notify(env, uid, "suspend", "Il tuo account è sospeso fino al " + new Date(until).toLocaleDateString("it-IT") + ": non puoi commentare né scrivere dediche.");
  } else if (action === "unsuspend") {
    await env.DB.prepare("DELETE FROM sid_susp WHERE user_id=?").bind(uid).run();
    await notify(env, uid, "info", "La sospensione del tuo account è stata tolta.");
  } else if (action === "warn") {
    const text = clean(o.text, 500);
    if (text.length < 3) return err("Scrivi il reclamo");
    await notify(env, uid, "warn", (o.from && o.from !== "Sonora" ? o.from + ": " : "") + text);
    const mm = await env.DB.prepare("SELECT email_enc,verified FROM sid_mail WHERE user_id=?").bind(uid).first();
    if (mm && mm.verified && keyReady(env)) sendMail(env, await unseal(env, mm.email_enc), "Un avviso da Sonora", text + "\n\nSe pensi sia un errore apri un ticket dall'app (Impostazioni → Posta in arrivo) o scrivici su Telegram: t.me/sonoraclient").catch(() => 0);
  } else return err("Azione non valida");
  return J({ ok: true });
}
async function inboxRoutes(req, env, path) {
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);
  if (req.method === "GET" && path === "/v1/id/inbox") {
    const rows = await env.DB.prepare("SELECT id,kind,text,ts,read FROM sid_inbox WHERE user_id=? ORDER BY ts DESC LIMIT 60").bind(uid).all();
    return J({ items: rows.results.map((r) => ({ id: r.id, kind: r.kind, text: r.text, ts: r.ts, read: !!r.read })) });
  }
  if (req.method === "POST" && path === "/v1/id/inbox/read") {
    await env.DB.prepare("UPDATE sid_inbox SET read=1 WHERE user_id=?").bind(uid).run();
    return J({ ok: true });
  }
  return err("Non trovato", 404);
}
async function ticketRoutes(req, env, path) {
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);
  if (req.method === "GET" && path === "/v1/id/tickets") {
    const rows = await env.DB.prepare("SELECT id,subject,status,updated FROM sid_ticket WHERE user_id=? ORDER BY updated DESC LIMIT 30").bind(uid).all();
    return J({ items: rows.results });
  }
  if (req.method === "POST" && path === "/v1/id/tickets") {
    if (await tooMany(env, "tk:" + uid, 6)) return err("Troppi ticket, riprova più tardi", 429);
    const open = await env.DB.prepare("SELECT COUNT(*) AS n FROM sid_ticket WHERE user_id=? AND status='open'").bind(uid).first();
    if (open && open.n >= 3) return err("Hai già 3 ticket aperti");
    const b = await req.json();
    const subject = clean(b.subject, 80), text = clean(b.text, 1000);
    if (subject.length < 3 || text.length < 3) return err("Scrivi oggetto e messaggio");
    const id = rnd(8), now = Date.now();
    await env.DB.batch([
      env.DB.prepare("INSERT INTO sid_ticket(id,user_id,subject,status,created,updated,unread_admin) VALUES(?,?,?,?,?,?,1)").bind(id, uid, subject, "open", now, now),
      env.DB.prepare("INSERT INTO sid_tmsg(id,ticket_id,side,text,ts) VALUES(?,?,?,?,?)").bind(rnd(8), id, "user", text, now),
    ]);
    return J({ ok: true, id });
  }
  const m = path.match(/^\/v1\/id\/tickets\/([a-f0-9]{16})(\/msg)?$/);
  if (m) {
    const t = await env.DB.prepare("SELECT id,subject,status FROM sid_ticket WHERE id=? AND user_id=?").bind(m[1], uid).first();
    if (!t) return err("Ticket non trovato", 404);
    if (req.method === "GET" && !m[2]) {
      const rows = await env.DB.prepare("SELECT side,text,ts FROM sid_tmsg WHERE ticket_id=? ORDER BY ts ASC LIMIT 300").bind(t.id).all();
      return J({ id: t.id, subject: t.subject, status: t.status, messages: rows.results });
    }
    if (req.method === "POST" && m[2]) {
      if (t.status !== "open") return err("Ticket chiuso");
      if (await tooMany(env, "tkm:" + uid, 60)) return err("Troppi messaggi, riprova più tardi", 429);
      const b = await req.json();
      const text = clean(b.text, 1000);
      if (text.length < 1) return err("Scrivi un messaggio");
      const now = Date.now();
      await env.DB.batch([
        env.DB.prepare("INSERT INTO sid_tmsg(id,ticket_id,side,text,ts) VALUES(?,?,?,?,?)").bind(rnd(8), t.id, "user", text, now),
        env.DB.prepare("UPDATE sid_ticket SET updated=?, unread_admin=1 WHERE id=?").bind(now, t.id),
      ]);
      return J({ ok: true });
    }
  }
  return err("Non trovato", 404);
}
// Strumenti dei moderatori (e dell'admin dall'app): agiscono partendo da un commento.
async function modRoutes(req, env, path) {
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);
  const me = await roleOf(env, uid);
  if (me.role === "user") return err("Non sei un moderatore", 403);
  if (req.method !== "POST" || path !== "/v1/id/mod/act") return err("Non trovato", 404);
  const b = await req.json();
  const c = await env.DB.prepare("SELECT id,user_id,name,text FROM sid_comments WHERE id=?").bind(String(b.comment)).first();
  if (!c) return err("Commento non trovato", 404);
  const target = c.user_id;
  const tr = await roleOf(env, target);
  const action = b.action;
  if (action === "report") {
    const text = clean(b.text, 400);
    await env.DB.prepare("INSERT INTO sid_modreport(id,reporter,target,comment_id,comment_text,text,ts,status) VALUES(?,?,?,?,?,?,?,0)").bind(rnd(8), uid, target, c.id, c.text, text, Date.now()).run();
    return J({ ok: true });
  }
  if (tr.role === "admin" || (tr.role === "mod" && me.role !== "admin")) return err("Non puoi agire su questo utente", 403);
  if (target === uid) return err("Non su te stesso", 403);
  if (action === "remove") {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM sid_comments WHERE id=?").bind(c.id),
      env.DB.prepare("DELETE FROM sid_comm_rep2 WHERE comment_id=?").bind(c.id),
    ]);
    return J({ ok: true });
  }
  if (action === "suspend") return await userAction(env, target, "suspend", { days: b.days, maxDays: me.role === "admin" ? 365 : 7 });
  if (action === "warn") return await userAction(env, target, "warn", { text: b.text, from: "Moderatore" });
  return err("Azione non valida");
}

// ───────── Commenti Sonora (con Sonora ID, moderati dall'AI) + album in attesa ─────────
const MOD_SYSTEM = "Sei un moderatore di commenti sotto le canzoni. Rispondi SOLO con JSON {\"ok\":true} oppure {\"ok\":false,\"why\":\"motivo breve\"}. Rifiuta: insulti e offese, odio o discriminazione, minacce, molestie, contenuti sessuali espliciti, spam, pubblicità, link o contatti. Accetta opinioni sulla musica, anche critiche educate, e frasi in qualunque lingua.";
async function moderate(env, text) {
  if (!env.AI) return { ok: true };
  try {
    const r = await askAi(env, MOD_SYSTEM, "Commento: " + JSON.stringify(text), 60);
    return { ok: r.ok !== false, why: clean(r.why, 80) };
  } catch (e) {
    return { ok: true }; // se l'AI non risponde, restano i filtri semplici e le segnalazioni
  }
}

// ───────── Sonora Connect (telecomando tra i tuoi dispositivi), ascolto insieme e playlist della community ─────────
const CONN_CMDS = new Set(["toggle", "play", "pause", "next", "prev", "seek"]);
function cleanState(st) {
  if (!st || typeof st !== "object" || typeof st.id !== "string") return null;
  return {
    id: st.id.slice(0, 20), title: clean(st.title, 200), artist: clean(st.artist, 200), thumb: clean(st.thumb, 400),
    pos: Math.max(0, +st.pos || 0), dur: Math.max(0, +st.dur || 0), playing: !!st.playing,
    syncAt: Math.max(0, +st.syncAt || 0),
  };
}
function cleanTracks(arr, max) {
  return (Array.isArray(arr) ? arr : []).slice(0, max).filter((t) => t && typeof t.id === "string" && /^[\w-]{6,20}$/.test(t.id)).map((t) => ({
    id: t.id, title: clean(t.title, 200), artist: clean(t.artist, 200), thumb: clean(t.thumb, 400), dur: Math.max(0, +t.dur || 0),
  }));
}
async function liveRoutes(req, env, path, url) {
  // L'elenco delle playlist della community si legge senza account.
  if (req.method === "GET" && path === "/v1/community/playlists") {
    const q = clean(url.searchParams.get("q"), 40).toLowerCase();
    const uid = await sidFrom(req, env);
    const rows = q
      ? await env.DB.prepare("SELECT id,user_id,author,name,descr,n,ts,saves FROM sid_shpl WHERE hidden=0 AND lower(name) LIKE ? ORDER BY ts DESC LIMIT 40").bind("%" + q.replace(/[%_]/g, "") + "%").all()
      : await env.DB.prepare("SELECT id,user_id,author,name,descr,n,ts,saves FROM sid_shpl WHERE hidden=0 ORDER BY ts DESC LIMIT 40").all();
    return J({ items: rows.results.map((r) => ({ id: r.id, author: r.author, name: r.name, descr: r.descr, count: r.n, ts: r.ts, saves: r.saves, mine: !!uid && r.user_id === uid })) });
  }
  let m = path.match(/^\/v1\/community\/playlists\/([a-f0-9]{16})$/);
  if (m && req.method === "GET") {
    const r = await env.DB.prepare("SELECT name,tracks FROM sid_shpl WHERE id=? AND hidden=0").bind(m[1]).first();
    if (!r) return err("Playlist non trovata", 404);
    return J({ name: r.name, tracks: JSON.parse(r.tracks || "[]") });
  }
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);

  // ── Playlist della community
  if (req.method === "POST" && path === "/v1/id/community/playlists") {
    if (!(await isVerified(env, uid))) return err("Verifica la tua email per pubblicare", 403);
    const susp = await suspendedUntil(env, uid);
    if (susp) return err(suspMsg(susp), 403);
    if (await isBanned(env, "user:" + uid)) return err("Non puoi pubblicare", 403);
    if (await tooMany(env, "shpl:" + uid, 5)) return err("Troppe playlist pubblicate, riprova più tardi", 429);
    const b = await req.json();
    const name = clean(b.name, 60), descr = clean(b.descr, 200), author = clean(b.author, 24) || "Anonimo";
    const tracks = cleanTracks(b.tracks, 200);
    if (name.length < 2 || tracks.length < 2) return err("Serve un nome e almeno 2 brani");
    if (BAD_MSG.test([name, descr, author].join(" ").normalize("NFKC"))) return err("Link e contatti non sono ammessi");
    const mod = await moderate(env, name + " " + descr);
    if (!mod.ok) return err("Playlist non pubblicata: " + (mod.why || "non rispetta le regole della community"), 422);
    const id = rnd(8);
    await env.DB.prepare("INSERT INTO sid_shpl(id,user_id,author,name,descr,tracks,n,ts) VALUES(?,?,?,?,?,?,?,?)")
      .bind(id, uid, author, name, descr, JSON.stringify(tracks), tracks.length, Date.now()).run();
    return J({ ok: true, id });
  }
  m = path.match(/^\/v1\/id\/community\/playlists\/([a-f0-9]{16})(\/save|\/report)?$/);
  if (m) {
    if (req.method === "DELETE" && !m[2]) {
      const role = (await roleOf(env, uid)).role;
      if (role === "admin" || role === "mod") await env.DB.prepare("DELETE FROM sid_shpl WHERE id=?").bind(m[1]).run();
      else await env.DB.prepare("DELETE FROM sid_shpl WHERE id=? AND user_id=?").bind(m[1], uid).run();
      return J({ ok: true });
    }
    if (req.method === "POST" && m[2] === "/save") {
      await env.DB.prepare("UPDATE sid_shpl SET saves=saves+1 WHERE id=?").bind(m[1]).run();
      return J({ ok: true });
    }
    if (req.method === "POST" && m[2] === "/report") {
      const role = (await roleOf(env, uid)).role;
      const w = role === "admin" ? 99 : role === "mod" ? 2 : 1;
      await env.DB.prepare("INSERT OR IGNORE INTO sid_shpl_rep(pl_id,user_id,w) VALUES(?,?,?)").bind(m[1], uid, w).run();
      const n = await env.DB.prepare("SELECT COALESCE(SUM(w),0) AS n FROM sid_shpl_rep WHERE pl_id=?").bind(m[1]).first();
      if (n && n.n >= 3) await env.DB.prepare("UPDATE sid_shpl SET hidden=1 WHERE id=?").bind(m[1]).run();
      return J({ ok: true });
    }
  }

  // ── Sonora Connect: presenza, stato e comandi tra i dispositivi dello stesso account
  if (req.method === "POST" && path === "/v1/live/ping") {
    const b = await req.json();
    const did = clean(b.did, 40), name = clean(b.name, 40) || "Dispositivo";
    if (!/^[\w-]{6,40}$/.test(did)) return err("Dispositivo non valido");
    const now = Date.now();
    const st = cleanState(b.state);
    await env.DB.prepare("INSERT INTO sid_conn(user_id,did,name,state,last) VALUES(?,?,?,?,?) ON CONFLICT(user_id,did) DO UPDATE SET name=excluded.name,state=excluded.state,last=excluded.last")
      .bind(uid, did, name, st ? JSON.stringify(st) : "", now).run();
    const cmds = await env.DB.prepare("SELECT id,cmd,arg FROM sid_cmd WHERE user_id=? AND to_did=? AND ts>? ORDER BY id LIMIT 10").bind(uid, did, now - 60000).all();
    if (cmds.results.length || Math.random() < 0.05) await env.DB.prepare("DELETE FROM sid_cmd WHERE user_id=? AND (to_did=? OR ts<?)").bind(uid, did, now - 60000).run();
    const devs = await env.DB.prepare("SELECT did,name,state,last FROM sid_conn WHERE user_id=? AND did<>? AND last>? ORDER BY last DESC LIMIT 10").bind(uid, did, now - 60000).all();
    return J({
      now,
      devices: devs.results.map((d) => ({ did: d.did, name: d.name, last: d.last, state: d.state ? JSON.parse(d.state) : null })),
      cmds: cmds.results.map((c) => ({ cmd: c.cmd, arg: c.arg })),
    });
  }
  if (req.method === "POST" && path === "/v1/live/cmd") {
    const b = await req.json();
    const to = clean(b.to, 40), cmd = clean(b.cmd, 12);
    if (!/^[\w-]{6,40}$/.test(to) || !CONN_CMDS.has(cmd)) return err("Comando non valido");
    const dev = await env.DB.prepare("SELECT did FROM sid_conn WHERE user_id=? AND did=?").bind(uid, to).first();
    if (!dev) return err("Dispositivo non trovato", 404);
    const pend = await env.DB.prepare("SELECT COUNT(*) AS n FROM sid_cmd WHERE user_id=? AND to_did=?").bind(uid, to).first();
    if (pend && pend.n >= 20) return err("Troppi comandi in attesa", 429);
    await env.DB.prepare("INSERT INTO sid_cmd(user_id,to_did,cmd,arg,ts) VALUES(?,?,?,?,?)").bind(uid, to, cmd, clean(b.arg, 20), Date.now()).run();
    return J({ ok: true });
  }

  // ── Ascolto insieme: una stanza con codice, comanda chi l'ha creata
  if (req.method === "POST" && path === "/v1/live/room/create") {
    if (await tooMany(env, "room:" + uid, 10)) return err("Troppe stanze create, riprova più tardi", 429);
    const b = await req.json();
    const st = cleanState(b.state);
    const hostDid = clean(b.did, 40);
    if (!/^[\w-]{6,40}$/.test(hostDid)) return err("Dispositivo non valido");
    const now = Date.now();
    await env.DB.prepare("DELETE FROM sid_room WHERE updated<?").bind(now - 6 * 3600000).run();
    const abc = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    let code = "";
    for (let t = 0; t < 5; t++) {
      code = Array.from(crypto.getRandomValues(new Uint8Array(6)), (x) => abc[x % abc.length]).join("");
      const ex = await env.DB.prepare("SELECT code FROM sid_room WHERE code=?").bind(code).first();
      if (!ex) break;
      code = "";
    }
    if (!code) return err("Riprova", 503);
    await env.DB.prepare("INSERT INTO sid_room(code,host,state,updated,created) VALUES(?,?,?,?,?)")
      .bind(code, uid + ":" + hostDid, JSON.stringify({ ...(st || {}), at: now }), now, now).run();
    return J({ code });
  }
  if (req.method === "GET" && path === "/v1/live/room") {
    const code = clean(url.searchParams.get("code"), 8).toUpperCase();
    const r = await env.DB.prepare("SELECT host,state,updated FROM sid_room WHERE code=?").bind(code).first();
    if (!r) return err("Stanza non trovata o chiusa", 404);
    return J({ now: Date.now(), host: r.host === uid, state: r.state ? JSON.parse(r.state) : null, updated: r.updated });
  }
  if (req.method === "POST" && path === "/v1/live/room/set") {
    const b = await req.json();
    const code = clean(b.code, 8).toUpperCase();
    const st = cleanState(b.state);
    const r = await env.DB.prepare("SELECT host FROM sid_room WHERE code=?").bind(code).first();
    if (!r) return err("Stanza chiusa", 404);
    const hostUid = String(r.host || "").split(":")[0];
    if (r.host !== uid && hostUid !== uid) return err("Solo chi ha creato la stanza la controlla", 403);
    const now = Date.now();
    await env.DB.prepare("UPDATE sid_room SET state=?,updated=? WHERE code=?").bind(JSON.stringify({ ...(st || {}), at: now }), now, code).run();
    return J({ ok: true });
  }
  if (req.method === "POST" && path === "/v1/live/room/close") {
    const b = await req.json();
    const code = clean(b.code, 8).toUpperCase();
    const r = await env.DB.prepare("SELECT host FROM sid_room WHERE code=?").bind(code).first();
    if (r) {
      const hostUid = String(r.host || "").split(":")[0];
      if (r.host === uid || hostUid === uid) await env.DB.prepare("DELETE FROM sid_room WHERE code=?").bind(code).run();
    }
    return J({ ok: true });
  }
  return err("Non trovato", 404);
}

// ───────── Assistenza (chatbot AI + ticket gestiti dai moderatori), chat dello staff, foto profilo ─────────
const SUPPORT_SYSTEM = "Sei l'assistente di Sonora, un'app Android gratuita per ascoltare musica da YouTube Music con testi sincronizzati. Rispondi SOLO con JSON {\"reply\":\"...\",\"human\":false}. Risposte brevi (massimo 4 frasi), cortesi, nella lingua dell'utente. Cosa sai: Sonora ID è l'account per sincronizzare preferiti e playlist su più telefoni (si gestisce con l'app Sonora Framework, da Impostazioni); i commenti sono controllati dall'AI e dai moderatori; ban, sospensioni e reclami arrivano nella Posta in arrivo in Impostazioni; Sonora Connect comanda gli altri tuoi telefoni; Ascolta insieme usa una stanza con codice; si installa da F-Droid, Obtainium o dalle Releases di GitHub; se un brano non parte aggiorna l'app, controlla la rete e svuota la cache dalle impostazioni; i download si fanno dal menu del brano. Non inventare funzioni che non conosci. Imposta human:true se l'utente chiede una persona, vuole contestare un ban o una sospensione, chiede di essere sbloccato, segnala un problema che non sai risolvere o è arrabbiato; in quel caso invitalo a premere «Parla con un moderatore».";
async function supportRoutes(req, env, path) {
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);

  // ── Chatbot
  if (req.method === "POST" && path === "/v1/id/support/bot") {
    if (!env.AI) return J({ reply: "L'assistente AI non è disponibile ora. Premi «Parla con un moderatore».", human: true });
    if (await tooMany(env, "bot:" + uid, 40)) return err("Troppi messaggi, riprova più tardi", 429);
    if (await tooMany(env, "ai:all", 600)) return err("L'AI è molto richiesta, riprova più tardi", 429);
    const b = await req.json();
    const text = clean(b.text, 500);
    if (text.length < 1) return err("Scrivi un messaggio");
    const hist = (Array.isArray(b.hist) ? b.hist : []).slice(-6).map((h) => (h && h.r === "u" ? "Utente: " : "Assistente: ") + clean(h && h.t, 400)).join("\n");
    try {
      const o = await askAi(env, SUPPORT_SYSTEM, (hist ? "Conversazione finora:\n" + hist + "\n" : "") + "Nuovo messaggio dell'utente: " + JSON.stringify(text), 300);
      return J({ reply: clean(o.reply, 800) || "Non ho capito, puoi riformulare?", human: !!o.human });
    } catch (e) {
      return J({ reply: "Non riesco a rispondere ora. Premi «Parla con un moderatore».", human: true });
    }
  }

  // ── Foto profilo (JPEG piccolo, sincronizzato con il Sonora ID)
  if (path === "/v1/id/avatar") {
    if (req.method === "GET") {
      const r = await env.DB.prepare("SELECT data,updated FROM sid_avatar WHERE user_id=?").bind(uid).first();
      return J(r ? { data: r.data, updated: r.updated } : { data: "", updated: 0 });
    }
    if (req.method === "PUT") {
      if (await tooMany(env, "av:" + uid, 10)) return err("Troppi cambi di foto, riprova più tardi", 429);
      const b = await req.json();
      const data = String(b.data || "");
      if (data.length > 60000 || !/^[A-Za-z0-9+/=]+$/.test(data)) return err("Immagine non valida");
      let bytes;
      try { bytes = Uint8Array.from(atob(data), (c) => c.charCodeAt(0)); } catch (e) { return err("Immagine non valida"); }
      if (bytes.length < 200 || bytes[0] !== 0xff || bytes[1] !== 0xd8) return err("Serve un'immagine JPEG");
      await env.DB.prepare("INSERT INTO sid_avatar(user_id,data,updated) VALUES(?,?,?) ON CONFLICT(user_id) DO UPDATE SET data=excluded.data,updated=excluded.updated").bind(uid, data, Date.now()).run();
      return J({ ok: true });
    }
    if (req.method === "DELETE") {
      await env.DB.prepare("DELETE FROM sid_avatar WHERE user_id=?").bind(uid).run();
      return J({ ok: true });
    }
  }

  // ── Da qui in poi: solo moderatori e admin
  const me = await roleOf(env, uid);
  if (me.role === "user") return err("Non sei un moderatore", 403);

  // Ticket gestiti dai moderatori (oltre che dall'admin dalla sua app)
  if (req.method === "GET" && path === "/v1/id/support/tickets") {
    const rows = await env.DB.prepare(
      "SELECT t.id,t.subject,t.status,t.updated,t.unread_admin,(SELECT text FROM sid_tmsg m WHERE m.ticket_id=t.id ORDER BY ts DESC LIMIT 1) AS last FROM sid_ticket t WHERE t.status='open' ORDER BY t.updated DESC LIMIT 60"
    ).all();
    return J({ items: rows.results.map((r) => ({ id: r.id, subject: r.subject, status: r.status, updated: r.updated, unread: !!r.unread_admin, last: r.last || "" })) });
  }
  const tk = path.match(/^\/v1\/id\/support\/tickets\/([a-f0-9]{16})(\/msg|\/close)?$/);
  if (tk) {
    const t = await env.DB.prepare("SELECT id,user_id,subject,status FROM sid_ticket WHERE id=?").bind(tk[1]).first();
    if (!t) return err("Ticket non trovato", 404);
    if (req.method === "GET" && !tk[2]) {
      const rows = await env.DB.prepare("SELECT side,text,ts FROM sid_tmsg WHERE ticket_id=? ORDER BY ts ASC LIMIT 300").bind(t.id).all();
      await env.DB.prepare("UPDATE sid_ticket SET unread_admin=0 WHERE id=?").bind(t.id).run();
      return J({ id: t.id, subject: t.subject, status: t.status, messages: rows.results });
    }
    if (req.method === "POST" && tk[2] === "/msg") {
      if (t.status !== "open") return err("Ticket chiuso");
      const b = await req.json();
      const text = clean(b.text, 1000);
      if (text.length < 1) return err("Scrivi un messaggio");
      const now = Date.now();
      await env.DB.batch([
        env.DB.prepare("INSERT INTO sid_tmsg(id,ticket_id,side,text,ts) VALUES(?,?,?,?,?)").bind(rnd(8), t.id, me.role === "admin" ? "admin" : "mod", text, now),
        env.DB.prepare("UPDATE sid_ticket SET updated=?, unread_admin=0 WHERE id=?").bind(now, t.id),
      ]);
      await notify(env, t.user_id, "ticket", "Nuova risposta al ticket «" + t.subject + "»");
      return J({ ok: true });
    }
    if (req.method === "POST" && tk[2] === "/close") {
      await env.DB.prepare("UPDATE sid_ticket SET status='closed', updated=? WHERE id=?").bind(Date.now(), t.id).run();
      await notify(env, t.user_id, "info", "Il ticket «" + t.subject + "» è stato chiuso.");
      return J({ ok: true });
    }
  }

  // ── Chat dello staff: gruppo di tutti i moderatori e chat diretta di ognuno con l'admin
  const cfg = await env.DB.prepare("SELECT v FROM sid_cfg WHERE k='staff_chat'").first();
  const enabled = !cfg || cfg.v !== "0";
  if (req.method === "GET" && path === "/v1/id/staff/state") {
    let dms = [];
    if (me.role === "admin") {
      const rows = await env.DB.prepare("SELECT m.user_id, (SELECT name FROM sid_staff s WHERE s.user_id=m.user_id AND s.name<>'' ORDER BY ts DESC LIMIT 1) AS name, (SELECT MAX(ts) FROM sid_staff s WHERE s.thread='dm:'||m.user_id) AS last FROM sid_mod m LIMIT 80").all();
      dms = rows.results.map((r) => ({ uid: r.user_id, name: r.name || "Moderatore " + r.user_id.slice(-4), last: r.last || 0 }));
    }
    return J({ enabled, role: me.role, me: uid, dms });
  }
  if (req.method === "POST" && path === "/v1/id/staff/toggle") {
    if (me.role !== "admin") return err("Solo l'admin", 403);
    const b = await req.json();
    await env.DB.prepare("INSERT INTO sid_cfg(k,v) VALUES('staff_chat',?) ON CONFLICT(k) DO UPDATE SET v=excluded.v").bind(b.on ? "1" : "0").run();
    return J({ ok: true, enabled: !!b.on });
  }
  if (req.method === "GET" && path === "/v1/id/staff/msgs") {
    const url2 = new URL(req.url);
    const th = clean(url2.searchParams.get("t"), 60);
    if (!/^(all|dm:[\w-]{6,80})$/.test(th)) return err("Conversazione non valida");
    if (th !== "all" && me.role !== "admin" && th !== "dm:" + uid) return err("Non autorizzato", 403);
    const since = Math.max(0, +url2.searchParams.get("since") || 0);
    const rows = await env.DB.prepare("SELECT id,user_id,name,role,kind,text,ts FROM sid_staff WHERE thread=? AND ts>? ORDER BY ts ASC LIMIT 200").bind(th, since).all();
    return J({ enabled, items: rows.results.map((r) => ({ id: r.id, name: r.name, role: r.role, kind: r.kind, text: r.text, ts: r.ts, mine: r.user_id === uid })) });
  }
  if (req.method === "POST" && path === "/v1/id/staff/msg") {
    const b = await req.json();
    const th = clean(b.t, 60);
    if (!/^(all|dm:[\w-]{6,80})$/.test(th)) return err("Conversazione non valida");
    if (th !== "all" && me.role !== "admin" && th !== "dm:" + uid) return err("Non autorizzato", 403);
    if (!enabled && me.role !== "admin") return err("La chat dello staff è disattivata dall'admin", 403);
    if (await tooMany(env, "staff:" + uid, 120)) return err("Troppi messaggi, riprova più tardi", 429);
    const text = clean(b.text, 800);
    if (text.length < 1) return err("Scrivi un messaggio");
    const kind = me.role === "admin" && b.notice && th === "all" ? "notice" : "msg";
    await env.DB.prepare("INSERT INTO sid_staff(id,thread,user_id,name,role,kind,text,ts) VALUES(?,?,?,?,?,?,?,?)")
      .bind(rnd(8), th, uid, clean(b.name, 24), me.role, kind, text, Date.now()).run();
    return J({ ok: true });
  }
  return err("Non trovato", 404);
}
async function commentRoutes(req, env, path, url) {
  if (req.method === "GET" && path === "/v1/comments") {
    const track = clean(url.searchParams.get("track"), 20);
    if (!/^[\w-]{11}$/.test(track)) return J({ items: [] });
    const rows = await env.DB.prepare("SELECT c.id,c.user_id,c.name,c.text,c.ts,m.since AS msince,(SELECT updated FROM sid_avatar a WHERE a.user_id=c.user_id) AS av FROM sid_comments c LEFT JOIN sid_mod m ON m.user_id=c.user_id WHERE c.track_id=? AND c.hidden=0 ORDER BY c.ts DESC LIMIT 80").bind(track).all();
    const uid = await sidFrom(req, env);
    const me = uid ? await roleOf(env, uid) : { role: "user" };
    return J({ me: me.role, items: rows.results.map((r) => ({
      id: r.id, name: r.name, text: r.text, ts: r.ts, mine: !!uid && r.user_id === uid,
      role: isAdminUid(r.user_id) ? "admin" : r.msince ? "mod" : "user", since: r.msince || 0, av: r.av || 0,
    })) });
  }
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);
  if (req.method === "POST" && path === "/v1/id/comments") {
    if (!(await isVerified(env, uid))) return err("Verifica la tua email per commentare", 403);
    const susp = await suspendedUntil(env, uid);
    if (susp) return err(suspMsg(susp), 403);
    const iph = keyReady(env) ? await hmac(env, "ip:" + (req.headers.get("cf-connecting-ip") || "x")) : "";
    if ((await isBanned(env, "user:" + uid)) || (await isBanned(env, "ip:" + iph))) return err("Non puoi commentare", 403);
    if (await tooMany(env, "com:" + uid, 20)) return err("Troppi commenti, riprova più tardi", 429);
    const b = await req.json();
    const track = clean(b.track, 20), name = clean(b.name, 24) || "Anonimo", text = clean(b.text, 280);
    if (!/^[\w-]{11}$/.test(track) || text.length < 2) return err("Scrivi un commento");
    if (BAD_MSG.test([text, name].join(" ").normalize("NFKC"))) return err("Link e contatti non sono ammessi");
    const mod = await moderate(env, text);
    if (!mod.ok) return err("Commento non pubblicato: " + (mod.why || "non rispetta le regole della community"), 422);
    const id = rnd(8);
    await env.DB.prepare("INSERT INTO sid_comments(id,track_id,user_id,name,text,ts) VALUES(?,?,?,?,?,?)").bind(id, track, uid, name, text, Date.now()).run();
    return J({ ok: true, id });
  }
  const m = path.match(/^\/v1\/id\/comments\/([a-f0-9]{16})(\/report)?$/);
  if (m) {
    if (req.method === "DELETE" && !m[2]) {
      await env.DB.prepare("DELETE FROM sid_comments WHERE id=? AND user_id=?").bind(m[1], uid).run();
      return J({ ok: true });
    }
    if (req.method === "POST" && m[2]) {
      // Le segnalazioni pesano in base a chi le fa: l'admin conta moltissimo, un moderatore di più di un utente.
      const w = (await roleOf(env, uid)).role === "admin" ? 99 : (await roleOf(env, uid)).role === "mod" ? 2 : 1;
      await env.DB.prepare("INSERT OR IGNORE INTO sid_comm_rep2(comment_id,user_id,w) VALUES(?,?,?)").bind(m[1], uid, w).run();
      const n = await env.DB.prepare("SELECT COALESCE(SUM(w),0) AS n FROM sid_comm_rep2 WHERE comment_id=?").bind(m[1]).first();
      if (n && n.n >= 3) await env.DB.prepare("UPDATE sid_comments SET hidden=1 WHERE id=?").bind(m[1]).run();
      return J({ ok: true });
    }
  }
  return err("Non trovato", 404);
}


// ───────── Amministrazione (chiave ADMIN_KEY): elenco dediche, pulizia spam per IP/utente, ban ─────────
async function adminRoutes(req, env, path, url) {
  const k = req.headers.get("x-admin-key") || "";
  if (!env.ADMIN_KEY || env.ADMIN_KEY.length < 16 || !sameStr(k, env.ADMIN_KEY)) return err("Non trovato", 404);
  if (req.method === "GET" && path === "/v1/admin/ded") {
    const lim = Math.min(200, parseInt(url.searchParams.get("limit")) || 50);
    const rows = await env.DB.prepare(
      "SELECT d.id,d.user_id,d.from_name,d.to_name,d.msg,d.title,d.ts,d.hidden,m.ip_hash FROM sid_ded d LEFT JOIN sid_ded_meta m ON m.ded_id=d.id ORDER BY d.ts DESC LIMIT ?"
    ).bind(lim).all();
    return J({ items: rows.results.map((r) => ({ id: r.id, user: r.user_id, ip: (r.ip_hash || "").slice(0, 10), from: r.from_name, to: r.to_name, msg: r.msg, title: r.title, ts: r.ts, hidden: r.hidden })) });
  }
  if (req.method === "POST" && path === "/v1/admin/purge") {
    const b = await req.json();
    const ids = new Set(), users = new Set(), ips = new Set();
    if (typeof b.ded === "string") {
      const r = await env.DB.prepare("SELECT d.id,d.user_id,m.ip_hash FROM sid_ded d LEFT JOIN sid_ded_meta m ON m.ded_id=d.id WHERE d.id=?").bind(b.ded).all();
      for (const x of r.results) { ids.add(x.id); users.add(x.user_id); if (x.ip_hash) ips.add(x.ip_hash); }
    }
    if (typeof b.user === "string") {
      users.add(b.user);
      const r = await env.DB.prepare("SELECT d.id,m.ip_hash FROM sid_ded d LEFT JOIN sid_ded_meta m ON m.ded_id=d.id WHERE d.user_id=?").bind(b.user).all();
      for (const x of r.results) { ids.add(x.id); if (x.ip_hash) ips.add(x.ip_hash); }
    }
    if (typeof b.ip === "string" && /^[a-f0-9]{6,64}$/.test(b.ip)) {
      const r = await env.DB.prepare("SELECT ded_id,user_id,ip_hash FROM sid_ded_meta WHERE ip_hash LIKE ?").bind(b.ip + "%").all();
      for (const x of r.results) { ids.add(x.ded_id); users.add(x.user_id); ips.add(x.ip_hash); }
    }
    const list = [...ids];
    for (let i = 0; i < list.length; i += 40) {
      const part = list.slice(i, i + 40);
      const q = part.map(() => "?").join(",");
      await env.DB.batch([
        env.DB.prepare(`DELETE FROM sid_ded WHERE id IN (${q})`).bind(...part),
        env.DB.prepare(`DELETE FROM sid_ded_meta WHERE ded_id IN (${q})`).bind(...part),
        env.DB.prepare(`DELETE FROM sid_ded_reports WHERE ded_id IN (${q})`).bind(...part),
      ]);
    }
    let banned = 0;
    if (b.ban === true) {
      const keys = [...[...users].map((u) => "user:" + u), ...[...ips].map((i) => "ip:" + i)];
      for (const key of keys) { await env.DB.prepare("INSERT OR IGNORE INTO sid_ban(k,ts) VALUES(?,?)").bind(key, Date.now()).run(); banned++; }
    }
    return J({ deleted: list.length, banned });
  }
  if (req.method === "GET" && path === "/v1/admin/users") {
    const lim = Math.min(200, parseInt(url.searchParams.get("limit")) || 60);
    const q = (url.searchParams.get("q") || "").replace(/[^\w-]/g, "").toLowerCase().replace(/_/g, "").replace(/^sid/, "");
    const rows = await env.DB.prepare(
      `SELECT u.user_id, u.created, m.verified,
        (SELECT COUNT(*) FROM sid_comments c WHERE c.user_id=u.user_id) AS comments,
        (SELECT COUNT(*) FROM sid_ded d WHERE d.user_id=u.user_id) AS deds,
        (SELECT name FROM sid_comments c WHERE c.user_id=u.user_id ORDER BY ts DESC LIMIT 1) AS cname,
        (SELECT from_name FROM sid_ded d WHERE d.user_id=u.user_id ORDER BY ts DESC LIMIT 1) AS dname,
        (SELECT 1 FROM sid_ban b WHERE b.k='user:' || u.user_id) AS banned,
        (SELECT until FROM sid_susp s WHERE s.user_id=u.user_id) AS until,
        (SELECT since FROM sid_mod x WHERE x.user_id=u.user_id) AS msince
       FROM sid_users u LEFT JOIN sid_mail m ON m.user_id=u.user_id
       WHERE u.user_id LIKE ? ORDER BY u.created DESC LIMIT ?`
    ).bind(q ? "sid_" + q + "%" : "%", lim).all();
    return J({ items: rows.results.map((r) => ({
      id: r.user_id, created: r.created, verified: !!r.verified, comments: r.comments, deds: r.deds,
      name: r.cname || r.dname || "", banned: !!r.banned, mod: r.msince || 0, admin: isAdminUid(r.user_id), until: r.until && r.until > Date.now() ? r.until : 0,
    })) });
  }
  if (req.method === "GET" && path === "/v1/admin/comments") {
    const lim = Math.min(200, parseInt(url.searchParams.get("limit")) || 60);
    const rows = await env.DB.prepare(
      "SELECT c.id,c.track_id,c.user_id,c.name,c.text,c.ts,c.hidden,(SELECT COALESCE(SUM(w),0) FROM sid_comm_rep2 r WHERE r.comment_id=c.id) AS reports FROM sid_comments c ORDER BY c.ts DESC LIMIT ?"
    ).bind(lim).all();
    return J({ items: rows.results.map((r) => ({ id: r.id, track: r.track_id, user: r.user_id, name: r.name, text: r.text, ts: r.ts, hidden: r.hidden, reports: r.reports })) });
  }
  if (req.method === "POST" && path === "/v1/admin/comment-rm") {
    const b = await req.json();
    if (typeof b.id !== "string") return err("Manca id");
    await env.DB.batch([
      env.DB.prepare("DELETE FROM sid_comments WHERE id=?").bind(b.id),
      env.DB.prepare("DELETE FROM sid_comm_rep2 WHERE comment_id=?").bind(b.id),
    ]);
    return J({ ok: true });
  }
  if (req.method === "POST" && path === "/v1/admin/user") {
    const b = await req.json();
    const uid = typeof b.user === "string" && /^[\w-]{6,80}$/.test(b.user) ? b.user : null;
    if (!uid) return err("Utente non valido");
    if (isAdminUid(uid) && ["ban", "suspend", "mod", "unmod"].includes(b.action)) return err("Questa azione non vale per l'admin");
    if (b.action === "mod") { await env.DB.prepare("INSERT OR IGNORE INTO sid_mod(user_id,since) VALUES(?,?)").bind(uid, Date.now()).run(); return J({ ok: true }); }
    if (b.action === "unmod") { await env.DB.prepare("DELETE FROM sid_mod WHERE user_id=?").bind(uid).run(); return J({ ok: true }); }
    return await userAction(env, uid, b.action, { days: b.days, text: b.text, from: "Sonora" });
  }
  if (req.method === "GET" && path === "/v1/admin/mods") {
    const rows = await env.DB.prepare("SELECT user_id,since FROM sid_mod ORDER BY since ASC").all();
    return J({ items: rows.results.map((r) => ({ id: r.user_id, since: r.since })) });
  }
  if (req.method === "GET" && path === "/v1/admin/reports") {
    const rows = await env.DB.prepare("SELECT id,reporter,target,comment_id,comment_text,text,ts FROM sid_modreport WHERE status=0 ORDER BY ts DESC LIMIT 100").all();
    return J({ items: rows.results.map((r) => ({ id: r.id, reporter: r.reporter, target: r.target, comment: r.comment_id, commentText: r.comment_text, text: r.text, ts: r.ts })) });
  }
  if (req.method === "POST" && path === "/v1/admin/report-resolve") {
    const b = await req.json();
    const r = await env.DB.prepare("SELECT comment_id FROM sid_modreport WHERE id=?").bind(String(b.id)).first();
    if (!r) return err("Segnalazione non trovata", 404);
    if (b.removeComment && r.comment_id) await env.DB.batch([
      env.DB.prepare("DELETE FROM sid_comments WHERE id=?").bind(r.comment_id),
      env.DB.prepare("DELETE FROM sid_comm_rep2 WHERE comment_id=?").bind(r.comment_id),
    ]);
    await env.DB.prepare("UPDATE sid_modreport SET status=1 WHERE id=?").bind(String(b.id)).run();
    return J({ ok: true });
  }
  if (req.method === "GET" && path === "/v1/admin/tickets") {
    const rows = await env.DB.prepare(
      "SELECT t.id,t.user_id,t.subject,t.status,t.updated,t.unread_admin,(SELECT text FROM sid_tmsg m WHERE m.ticket_id=t.id ORDER BY ts DESC LIMIT 1) AS last FROM sid_ticket t ORDER BY (t.status='open') DESC, t.updated DESC LIMIT 100"
    ).all();
    return J({ items: rows.results.map((r) => ({ id: r.id, user: r.user_id, subject: r.subject, status: r.status, updated: r.updated, unread: !!r.unread_admin, last: r.last || "" })) });
  }
  const tk = path.match(/^\/v1\/admin\/tickets\/([a-f0-9]{16})(\/msg|\/close)?$/);
  if (tk) {
    const t = await env.DB.prepare("SELECT id,user_id,subject,status FROM sid_ticket WHERE id=?").bind(tk[1]).first();
    if (!t) return err("Ticket non trovato", 404);
    if (req.method === "GET" && !tk[2]) {
      const rows = await env.DB.prepare("SELECT side,text,ts FROM sid_tmsg WHERE ticket_id=? ORDER BY ts ASC LIMIT 300").bind(t.id).all();
      await env.DB.prepare("UPDATE sid_ticket SET unread_admin=0 WHERE id=?").bind(t.id).run();
      return J({ id: t.id, user: t.user_id, subject: t.subject, status: t.status, messages: rows.results });
    }
    if (req.method === "POST" && tk[2] === "/msg") {
      const b = await req.json();
      const text = clean(b.text, 1000);
      if (text.length < 1) return err("Scrivi un messaggio");
      const now = Date.now();
      await env.DB.batch([
        env.DB.prepare("INSERT INTO sid_tmsg(id,ticket_id,side,text,ts) VALUES(?,?,?,?,?)").bind(rnd(8), t.id, "admin", text, now),
        env.DB.prepare("UPDATE sid_ticket SET updated=?, unread_admin=0 WHERE id=?").bind(now, t.id),
      ]);
      await notify(env, t.user_id, "ticket", "Nuova risposta al ticket «" + t.subject + "»");
      return J({ ok: true });
    }
    if (req.method === "POST" && tk[2] === "/close") {
      await env.DB.prepare("UPDATE sid_ticket SET status='closed', updated=? WHERE id=?").bind(Date.now(), t.id).run();
      await notify(env, t.user_id, "info", "Il ticket «" + t.subject + "» è stato chiuso.");
      return J({ ok: true });
    }
  }
  if (req.method === "POST" && path === "/v1/admin/upcoming") {
    const b = await req.json();
    if (typeof b.remove === "string") { await env.DB.prepare("DELETE FROM sid_upcoming WHERE id=?").bind(b.remove).run(); return J({ ok: true }); }
    const artist = clean(b.artist, 80), album = clean(b.album, 100), cover = clean(b.cover, 300), release = Number(b.release);
    if (!artist || !album || !Number.isFinite(release)) return err("Servono artista, album e data");
    const id = rnd(6);
    await env.DB.prepare("INSERT INTO sid_upcoming(id,artist,album,cover,release_ts) VALUES(?,?,?,?,?)").bind(id, artist, album, cover, release).run();
    return J({ ok: true, id });
  }
  if (req.method === "POST" && path === "/v1/admin/unban") {
    const b = await req.json();
    if (typeof b.user === "string") await env.DB.prepare("DELETE FROM sid_ban WHERE k=?").bind("user:" + b.user).run();
    if (typeof b.ip === "string" && /^[a-f0-9]{6,64}$/.test(b.ip)) await env.DB.prepare("DELETE FROM sid_ban WHERE k LIKE ?").bind("ip:" + b.ip + "%").run();
    return J({ ok: true });
  }
  return err("Non trovato", 404);
}

// ───────── Sonora Web: ricerca e audio per il player web separato (cartella web/) ─────────
function ytWalk(o, out) {
  if (!o || typeof o !== "object") return;
  if (o.musicResponsiveListItemRenderer) out.push(o.musicResponsiveListItemRenderer);
  for (const k in o) ytWalk(o[k], out);
}
async function webSearch(req, env, url) {
  const q = (url.searchParams.get("q") || "").trim().slice(0, 100);
  if (q.length < 2) return J({ items: [] });
  const ip = (await sha(req.headers.get("cf-connecting-ip") || "x")).slice(0, 24);
  if (await tooMany(env, "ws:" + ip, 120)) return err("Troppe ricerche", 429);
  const r = await fetch("https://music.youtube.com/youtubei/v1/search?prettyPrint=false", {
    method: "POST",
    headers: { "content-type": "application/json", "user-agent": "Mozilla/5.0", origin: "https://music.youtube.com" },
    body: JSON.stringify({
      context: { client: { clientName: "WEB_REMIX", clientVersion: "1.20241111.01.00", hl: "it", gl: "IT" } },
      query: q, params: "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D",
    }),
  });
  if (!r.ok) return err("Ricerca non disponibile", 502);
  const found = [];
  ytWalk(await r.json(), found);
  const items = [], seen = new Set();
  for (const it of found) {
    const id = it.playlistItemData && it.playlistItemData.videoId;
    if (!id || seen.has(id)) continue;
    seen.add(id);
    const cols = it.flexColumns || [];
    const title = (((cols[0] || {}).musicResponsiveListItemFlexColumnRenderer || {}).text || {}).runs;
    const sub = (((cols[1] || {}).musicResponsiveListItemFlexColumnRenderer || {}).text || {}).runs || [];
    const parts = [[]];
    for (const run of sub) { if (run.text === " • ") parts.push([]); else parts[parts.length - 1].push(run.text); }
    const artist = (parts.length > 1 ? parts[1] : parts[0]).join("").slice(0, 120);
    const th = ((it.thumbnail || {}).musicThumbnailRenderer || {}).thumbnail;
    const thumb = th && th.thumbnails && th.thumbnails.length ? th.thumbnails[th.thumbnails.length - 1].url : "";
    items.push({ id, title: title && title[0] ? title[0].text : "", artist, thumb });
    if (items.length >= 20) break;
  }
  return J({ items });
}

async function askAi(env, system, user, max = 700) {
  const r = await env.AI.run(AI_MODEL, {
    messages: [{ role: "system", content: system }, { role: "user", content: user }],
    max_tokens: max,
    temperature: 0.4,
  });
  const text = String(r.response || "");
  const m = text.match(/\{[\s\S]*\}/);
  if (!m) throw new Error("risposta AI non valida");
  return JSON.parse(m[0]);
}
const cleanList = (a, n, len) => (Array.isArray(a) ? a : []).slice(0, n).map((x) => String(x).slice(0, len));
async function aiRoutes(req, env, path) {
  if (!env.AI) return err("AI non disponibile", 503);
  const ip = (await sha(req.headers.get("cf-connecting-ip") || "x")).slice(0, 24);
  if (req.method !== "POST") return err("Non trovato", 404);
  // Limiti: più larghi con un Sonora ID, stretti senza; in più un tetto per tutti, per contenere i costi.
  const uid = await sidFrom(req, env);
  if (await tooMany(env, "ai:all", 600)) return err("L'AI è molto richiesta, riprova più tardi", 429);
  if (uid ? await tooMany(env, "aiu:" + uid, 60) : await tooMany(env, "ai:" + ip, 12)) return err("Troppe richieste, riprova più tardi", 429);
  const b = await req.json();
  const lang = { it: "italiano", en: "inglese", es: "spagnolo", de: "tedesco", tr: "turco", sq: "albanese", fr: "francese" }[b.lang] || "italiano";
  try {
    if (path === "/v1/ai/rate") {
      const isAlbum = b.kind === "album";
      const what = isAlbum ? `l'album "${String(b.name).slice(0, 120)}" di ${String(b.artist || "").slice(0, 120)}` : `l'artista ${String(b.name).slice(0, 120)}`;
      const list = cleanList(b.tracks, 25, 100);
      const n = list.length;
      const numbered = list.map((t, i) => `${i}. ${t}`).join("\n");
      const shape = isAlbum
        ? `{"voto": 1-10 con un decimale, "significato": 1-10, "melodia": 1-10, "flow": 1-10, "sintesi": frase di massimo 18 parole, "brani": [{"n": numero del brano, "voto": 1-10 con un decimale}] con TUTTI i ${n} brani}`
        : `{"voto": 1-10 con un decimale, "significato": 1-10, "melodia": 1-10, "flow": 1-10, "sintesi": frase di massimo 18 parole}`;
      const o = await askAi(env,
        "Sei un critico musicale esperto e onesto. Giudichi il significato dei testi, la melodia e il flow. Se non conosci bene l'opera, dai un voto prudente. Rispondi SOLO con un oggetto JSON.",
        `Valuta ${what}.${n ? ` Brani:\n${numbered}` : ""}\nRispondi in ${lang} con JSON: ${shape}`, 1400);
      const clamp = (x) => Math.round(Math.min(10, Math.max(1, Number(x) || 0)) * 10) / 10;
      const out = { score: clamp(o.voto), meaning: clamp(o.significato || o.voto), melody: clamp(o.melodia || o.voto), flow: clamp(o.flow || o.voto), verdict: String(o.sintesi || "").slice(0, 200) };
      if (isAlbum) {
        const per = new Array(n).fill(0);
        for (const x of Array.isArray(o.brani) ? o.brani : []) {
          const i = Number(x && x.n);
          if (Number.isInteger(i) && i >= 0 && i < n && Number(x.voto) > 0) per[i] = clamp(x.voto);
        }
        out.tracks = per;
      }
      return J(out);
    }
    if (path === "/v1/ai/picks") {
      const hist = cleanList(b.history, 40, 120).join("\n");
      const o = await askAi(env,
        "Sei un consulente musicale. Proponi brani reali e famosi che esistono davvero. Rispondi SOLO con un oggetto JSON.",
        `Ascolti recenti dell'utente:\n${hist}\n\nSuggerisci 10 brani che potrebbero piacergli, per lo più diversi da quelli elencati, ma coerenti con i suoi gusti.\nJSON: {"brani":[{"artista":"...","titolo":"..."}]}`);
      const picks = (Array.isArray(o.brani) ? o.brani : []).slice(0, 10)
        .map((x) => ({ artist: String(x.artista || "").slice(0, 100), title: String(x.titolo || "").slice(0, 100) }))
        .filter((x) => x.artist && x.title);
      return J({ picks });
    }
    if (path === "/v1/ai/mix") {
      const list = cleanList(b.tracks, 60, 120);
      const n = list.length;
      const o = await askAi(env,
        "Sei un DJ. Ordini i brani per un flusso fluido: energia e tempo che salgono e scendono gradualmente, tonalità e mood vicini tra un brano e il successivo. Rispondi SOLO con un oggetto JSON.",
        `Brani numerati da 0 a ${n - 1}:\n${list.map((t, i) => `${i}. ${t}`).join("\n")}\n\nRispondi con JSON: {"ordine":[tutti i numeri da 0 a ${n - 1}, ciascuno una sola volta]}`);
      let ord = (Array.isArray(o.ordine) ? o.ordine : []).map(Number).filter((x, i, a) => Number.isInteger(x) && x >= 0 && x < n && a.indexOf(x) === i);
      for (let i = 0; i < n; i++) if (!ord.includes(i)) ord.push(i);
      return J({ order: ord });
    }
  } catch (e) {
    return err("L'AI non ha risposto, riprova", 502);
  }
  return err("Non trovato", 404);
}

async function telegramUpdate(env, u) {
  const m = u.message;
  if (!m || !m.chat || m.chat.type !== "private") return;
  const chat = m.chat.id;
  const say = (text, extra = {}) => tgApi(env, "sendMessage", { chat_id: chat, text, ...extra });
  const start = (m.text || "").match(/^\/start\s+([A-Za-z0-9_-]{16,64})$/);
  if (start) {
    const sh = await sha(start[1]);
    const row = await env.DB.prepare("SELECT exp FROM tg_sessions WHERE sid_hash=?").bind(sh).first();
    if (!row || row.exp < Date.now()) return say("Richiesta scaduta. Torna su Sonora e riprova.");
    await env.DB.prepare("UPDATE tg_sessions SET user_id=? WHERE sid_hash=?").bind("pending:" + chat, sh).run();
    return say("Per verificare che sei tu, condividi il tuo numero di telefono con il pulsante qui sotto. Viene salvato solo come impronta (hash), mai in chiaro.", {
      reply_markup: { keyboard: [[{ text: "Condividi il mio numero", request_contact: true }]], resize_keyboard: true, one_time_keyboard: true },
    });
  }
  if (m.contact) {
    if (m.contact.user_id !== m.from.id) return say("Condividi il TUO numero con il pulsante, non un altro contatto.");
    const sess = await env.DB.prepare("SELECT sid_hash FROM tg_sessions WHERE user_id=? AND exp>?").bind("pending:" + chat, Date.now()).first();
    if (!sess) return say("Nessuna richiesta attiva. Apri Sonora e scegli \"Verifica con Telegram\".");
    const digits = String(m.contact.phone_number).replace(/\D/g, "");
    const uid = await wid(env, "tel:", digits);
    if (keyReady(env)) await moveWrappedId(env, await sha("tel:" + digits), uid);
    const token = await newToken(env, uid);
    await env.DB.prepare("UPDATE tg_sessions SET user_id=?, token=? WHERE sid_hash=?").bind(uid, token, sess.sid_hash).run();
    return say("Fatto! Torna su Sonora.", { reply_markup: { remove_keyboard: true } });
  }
  return say("Ciao! Per attivare il Wrapped apri Sonora → Impostazioni → Wrapped e tracciamento.");
}

async function userFrom(req, env) {
  const m = (req.headers.get("authorization") || "").match(/^Bearer (.+)$/);
  if (!m) return null;
  const r = await env.DB.prepare("SELECT user_id FROM tokens WHERE token_hash=?").bind(await sha(m[1])).first();
  return r ? r.user_id : null;
}


// ───────── Tempo reale: Sonora Connect e Ascolto insieme via WebSocket (Durable Object) ─────────
async function liveSocket(req, env, url) {
  if (req.headers.get("Upgrade") !== "websocket") return err("Serve una connessione WebSocket", 426);
  if (!env.HUB) return err("Tempo reale non disponibile", 503);
  const uid = await sidFrom(req, env);
  if (!uid) return err("Accedi con Sonora ID", 401);
  const did = clean(url.searchParams.get("did"), 40);
  if (!/^[\w-]{6,40}$/.test(did)) return err("Dispositivo non valido");
  const name = clean(url.searchParams.get("name"), 40) || "Dispositivo";
  let id, role = "guest", kind = "u", code = "", roomState = null;
  if (url.searchParams.get("k") === "r") {
    code = clean(url.searchParams.get("code"), 8).toUpperCase();
    const r = await env.DB.prepare("SELECT host,state FROM sid_room WHERE code=?").bind(code).first();
    if (!r) return err("Stanza non trovata o chiusa", 404);
    // Host = stesso utente che ha creato la stanza (il did può cambiare tra richieste).
    const hostUid = String(r.host || "").split(":")[0];
    role = (r.host === uid + ":" + did || hostUid === uid) ? "host" : "guest";
    try { roomState = r.state ? JSON.parse(r.state) : null; } catch (e) { roomState = null; }
    id = env.HUB.idFromName("r:" + code);
    kind = "r";
  } else if (url.searchParams.get("k") === "s") {
    // Aggiornamenti live per moderatori e admin
    if ((await roleOf(env, uid)).role === "user") return err("Non sei un moderatore", 403);
    id = env.HUB.idFromName("staff");
    kind = "s";
  } else {
    id = env.HUB.idFromName("u:" + uid);
  }
  const u = new URL(req.url);
  u.search = "";
  u.searchParams.set("did", did); u.searchParams.set("name", name); u.searchParams.set("role", role);
  u.searchParams.set("kind", kind); u.searchParams.set("code", code);
  const init = new Request(u.toString(), req);
  // Passa lo stato iniziale della stanza al DO (così chi entra vede subito il brano dell'host).
  if (kind === "r" && roomState) {
    const h = new Headers(init.headers);
    h.set("x-room-state", JSON.stringify(roomState));
    return env.HUB.get(id).fetch(new Request(init, { headers: h }));
  }
  return env.HUB.get(id).fetch(init);
}

/** Invia un evento a tutti i moderatori e admin connessi (nuovo ticket, segnalazione, commento...). */
async function staffPush(env, ev) {
  try {
    if (!env.HUB) return;
    await env.HUB.get(env.HUB.idFromName("staff")).fetch("https://hub/push", { method: "POST", body: JSON.stringify(ev) });
  } catch (e) { /* il tempo reale è un extra: mai bloccare la richiesta */ }
}

export class Hub {
  constructor(ctx, env) { this.ctx = ctx; this.env = env; }

  async fetch(req) {
    const u = new URL(req.url);
    if (u.pathname === "/push") {
      const msg = await req.text();
      for (const w of this.ctx.getWebSockets()) { try { w.send(msg); } catch (e) { /* chiuso */ } }
      return new Response("ok");
    }
    const att = { did: u.searchParams.get("did"), name: u.searchParams.get("name"), role: u.searchParams.get("role"), kind: u.searchParams.get("kind"), code: u.searchParams.get("code"), state: null };
    const pair = new WebSocketPair();
    for (const w of this.ctx.getWebSockets()) {
      const a = w.deserializeAttachment();
      if (a && a.did === att.did) { try { w.close(1000, "replaced"); } catch (e) { /* già chiuso */ } }
    }
    this.ctx.acceptWebSocket(pair[1]);
    pair[1].serializeAttachment(att);
    if (att.kind === "r") {
      let last = await this.ctx.storage.get("last");
      if (!last) {
        try {
          const h = req.headers.get("x-room-state");
          if (h) { last = JSON.parse(h); await this.ctx.storage.put("last", last); }
        } catch (e) { /* ignora */ }
      }
      pair[1].send(JSON.stringify({ t: "hello", role: att.role, st: last || null, now: Date.now() }));
      this.count();
    } else if (att.kind === "u") {
      const list = this.ctx.getWebSockets().filter((w) => w !== pair[1]).map((w) => w.deserializeAttachment()).filter(Boolean)
        .map((a) => ({ did: a.did, name: a.name, state: a.state }));
      pair[1].send(JSON.stringify({ t: "devs", list }));
      this.others(pair[1], { t: "dev", did: att.did, name: att.name, state: null });
    } else {
      pair[1].send(JSON.stringify({ t: "hello" }));
    }
    return new Response(null, { status: 101, webSocket: pair[0] });
  }

  others(ws, obj) {
    const m = JSON.stringify(obj);
    for (const w of this.ctx.getWebSockets()) if (w !== ws) { try { w.send(m); } catch (e) { /* chiuso */ } }
  }

  count() {
    const n = this.ctx.getWebSockets().length;
    const m = JSON.stringify({ t: "n", n });
    for (const w of this.ctx.getWebSockets()) { try { w.send(m); } catch (e) { /* chiuso */ } }
  }

  async webSocketMessage(ws, raw) {
    let m;
    try { m = JSON.parse(typeof raw === "string" ? raw : new TextDecoder().decode(raw)); } catch (e) { return; }
    const att = ws.deserializeAttachment();
    if (!att || !m || typeof m.t !== "string") return;
    if (att.kind === "u") {
      if (m.t === "state") {
        att.state = cleanState(m.state); if (att.state) att.state.at = Date.now();
        ws.serializeAttachment(att);
        this.others(ws, { t: "dev", did: att.did, name: att.name, state: att.state });
      } else if (m.t === "cmd") {
        const cmd = String(m.cmd || "").slice(0, 12), to = String(m.to || "");
        if (!CONN_CMDS.has(cmd)) return;
        let sent = false;
        for (const w of this.ctx.getWebSockets()) {
          const a = w.deserializeAttachment();
          if (a && a.did === to) { try { w.send(JSON.stringify({ t: "cmd", cmd, arg: String(m.arg || "").slice(0, 20), from: att.name })); sent = true; } catch (e) { /* chiuso */ } }
        }
        if (!sent) ws.send(JSON.stringify({ t: "err", m: "Dispositivo non raggiungibile" }));
      }
    } else if (att.kind === "r") {
      if (m.t === "ready" && att.role !== "host") {
        this.others(ws, { t: "ready", did: att.did, name: att.name });
        return;
      }
      if (m.t === "sync" && att.role !== "host") {
        this.others(ws, { t: "sync", startAt: Math.max(0, +m.startAt || 0), did: att.did });
        return;
      }
      if (att.role !== "host") return;
      if (m.t === "state") {
        const st = cleanState(m.state);
        if (!st) return;
        st.syncAt = Math.max(0, +m.syncAt || 0);
        const last = { ...st, at: Date.now() };
        await this.ctx.storage.put("last", last);
        this.others(ws, { t: "st", st: last, now: Date.now() });
        try { await this.env.DB.prepare("UPDATE sid_room SET updated=? WHERE code=?").bind(Date.now(), att.code).run(); } catch (e) { /* non critico */ }
      } else if (m.t === "close") {
        try { await this.env.DB.prepare("DELETE FROM sid_room WHERE code=?").bind(att.code).run(); } catch (e) { /* non critico */ }
        this.others(ws, { t: "closed" });
        for (const w of this.ctx.getWebSockets()) { try { w.close(1000, "closed"); } catch (e) { /* chiuso */ } }
        await this.ctx.storage.deleteAll();
      }
    }
  }

  async webSocketClose(ws, code) {
    const att = ws.deserializeAttachment();
    try { ws.close(code && code !== 1005 ? code : 1000); } catch (e) { /* già chiuso */ }
    if (!att) return;
    if (att.kind === "u") this.others(ws, { t: "gone", did: att.did });
    else if (att.kind === "r") this.count();
  }

  async webSocketError(ws) { await this.webSocketClose(ws, 1011); }
}

export default {
  // CORS aperto: l'API è usata anche dal player web separato (cartella web/). L'autenticazione è nel token, non nei cookie.
  async fetch(req, env) {
    const cors = { "access-control-allow-origin": "*", "access-control-allow-headers": "authorization,content-type,range,x-admin-key", "access-control-expose-headers": "content-range,content-length,accept-ranges", "access-control-allow-methods": "GET,POST,DELETE,OPTIONS" };
    if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
    const r = await this.handle(req, env);
    const h = new Headers(r.headers);
    for (const k in cors) h.set(k, cors[k]);
    return new Response(r.body, { status: r.status, headers: h });
  },
  async handle(req, env) {
    const url = new URL(req.url);
    const path = url.pathname;
    try {
      if (req.method === "POST" && path === "/v1/code") {
        const { email: raw } = await req.json();
        if (!validEmail(raw)) return err("Email non valida");
        const email = raw.trim().toLowerCase();
        const eh = await wid(env, "wr:", email);
        const now = Date.now();
        const cip = (await sha(req.headers.get("cf-connecting-ip") || "x")).slice(0, 24);
        if (await tooMany(env, "code:" + cip, 8)) return err("Troppe richieste, riprova più tardi", 429);
        const old = await env.DB.prepare("SELECT last_sent FROM codes WHERE email_hash=?").bind(eh).first();
        if (old && now - old.last_sent < 60000) return err("Aspetta un minuto prima di chiedere un altro codice", 429);
        const code = String(100000 + (crypto.getRandomValues(new Uint32Array(1))[0] % 900000));
        await env.DB.prepare(
          "INSERT INTO codes(email_hash,code_hash,exp,attempts,last_sent) VALUES(?,?,?,0,?) ON CONFLICT(email_hash) DO UPDATE SET code_hash=excluded.code_hash,exp=excluded.exp,attempts=0,last_sent=excluded.last_sent"
        ).bind(eh, await sha(eh + code), now + 10 * 60000, now).run();
        const r = await fetch("https://api.brevo.com/v3/smtp/email", {
          method: "POST",
          headers: { "api-key": env.BREVO_KEY, "content-type": "application/json" },
          body: JSON.stringify({
            sender: { name: "Sonora", email: env.SENDER_EMAIL },
            to: [{ email }],
            subject: "Il tuo codice Sonora",
            textContent: `Il tuo codice di verifica Sonora è ${code}. Vale 10 minuti. Se non l'hai richiesto, ignora questa email.`,
          }),
        });
        if (!r.ok) return err("Invio email non riuscito", 502);
        return J({ ok: true });
      }

      if (req.method === "POST" && path === "/v1/verify") {
        const { email: raw, code } = await req.json();
        if (!validEmail(raw) || !/^\d{6}$/.test(String(code))) return err("Dati non validi");
        const mail = raw.trim().toLowerCase();
        const eh = await wid(env, "wr:", mail);
        const row = await env.DB.prepare("SELECT * FROM codes WHERE email_hash=?").bind(eh).first();
        if (!row || row.exp < Date.now() || row.attempts >= 5) return err("Codice scaduto: chiedine uno nuovo", 400);
        if (row.code_hash !== (await sha(eh + String(code)))) {
          await env.DB.prepare("UPDATE codes SET attempts=attempts+1 WHERE email_hash=?").bind(eh).run();
          return err("Codice errato");
        }
        await env.DB.prepare("DELETE FROM codes WHERE email_hash=?").bind(eh).run();
        if (keyReady(env)) await moveWrappedId(env, await sha(mail), eh);
        await env.DB.prepare("INSERT OR IGNORE INTO users(id,created) VALUES(?,?)").bind(eh, Date.now()).run();
        const token = rnd(32);
        await env.DB.prepare("INSERT INTO tokens(token_hash,user_id) VALUES(?,?)").bind(await sha(token), eh).run();
        return J({ token });
      }

      if (req.method === "POST" && path === "/setup") {
        if (!env.TELEGRAM_BOT_TOKEN || req.headers.get("authorization") !== "Bearer " + env.TELEGRAM_BOT_TOKEN) return err("Non autorizzato", 401);
        const r = await tgApi(env, "setWebhook", { url: url.origin + "/tg", secret_token: (await sha(env.TELEGRAM_BOT_TOKEN)).slice(0, 32), allowed_updates: ["message"] });
        return J(await r.json());
      }

      if (req.method === "POST" && path === "/tg") {
        if (req.headers.get("x-telegram-bot-api-secret-token") !== (await sha(env.TELEGRAM_BOT_TOKEN || "")).slice(0, 32)) return err("Non autorizzato", 401);
        await telegramUpdate(env, await req.json());
        return J({ ok: true });
      }

      if (req.method === "POST" && path === "/v1/tg/start") {
        const sid = rnd(16);
        await env.DB.prepare("DELETE FROM tg_sessions WHERE exp<?").bind(Date.now()).run();
        await env.DB.prepare("INSERT INTO tg_sessions(sid_hash,exp) VALUES(?,?)").bind(await sha(sid), Date.now() + 10 * 60000).run();
        return J({ sid });
      }

      if (req.method === "POST" && path === "/v1/tg/poll") {
        const { sid } = await req.json();
        if (typeof sid !== "string" || sid.length > 64) return err("Dati non validi");
        const sh = await sha(sid);
        const row = await env.DB.prepare("SELECT token,exp FROM tg_sessions WHERE sid_hash=?").bind(sh).first();
        if (!row || row.exp < Date.now()) return err("Richiesta scaduta", 410);
        if (!row.token) return J({ pending: true });
        await env.DB.prepare("DELETE FROM tg_sessions WHERE sid_hash=?").bind(sh).run();
        return J({ token: row.token });
      }

      if (req.method === "GET" && path === "/v1/web/search") return await webSearch(req, env, url);
      if (path.startsWith("/v1/admin/")) return await adminRoutes(req, env, path, url);
      if (req.method === "GET" && path === "/v1/upcoming") {
        const rows = await env.DB.prepare("SELECT id,artist,album,cover,release_ts FROM sid_upcoming WHERE release_ts>? ORDER BY release_ts ASC LIMIT 30").bind(Date.now()).all();
        return J({ items: rows.results.map((r) => ({ id: r.id, artist: r.artist, album: r.album, cover: r.cover, release: r.release_ts })) });
      }
      if (req.method === "GET" && path === "/v1/id/notices") {
        const uid = await sidFrom(req, env);
        if (!uid) return err("Accedi con Sonora ID", 401);
        const rows = await env.DB.prepare("SELECT id,kind,text,ts FROM sid_inbox WHERE user_id=? AND popup=1 ORDER BY ts ASC LIMIT 5").bind(uid).all();
        if (rows.results.length) await env.DB.prepare("UPDATE sid_inbox SET popup=0 WHERE user_id=? AND popup=1").bind(uid).run();
        const un = await env.DB.prepare("SELECT COUNT(*) AS n FROM sid_inbox WHERE user_id=? AND read=0").bind(uid).first();
        const me = await roleOf(env, uid);
        return J({ items: rows.results, suspended: await suspendedUntil(env, uid), unread: un ? un.n : 0, role: me.role, since: me.since });
      }
      if (path.startsWith("/v1/id/inbox")) return await inboxRoutes(req, env, path);
      if (path.startsWith("/v1/id/tickets")) return await ticketRoutes(req, env, path);
      if (path.startsWith("/v1/id/mod/")) return await modRoutes(req, env, path);
      if (path.startsWith("/v1/id/support/") || path.startsWith("/v1/id/staff/") || path === "/v1/id/avatar") return await supportRoutes(req, env, path);
      if (path.startsWith("/v1/avatar/c/")) {
        const mm = path.match(/^\/v1\/avatar\/c\/([a-f0-9]{16})$/);
        if (!mm) return err("Non trovato", 404);
        const a = await env.DB.prepare("SELECT a.data FROM sid_comments c JOIN sid_avatar a ON a.user_id=c.user_id WHERE c.id=?").bind(mm[1]).first();
        if (!a) return err("Nessuna foto", 404);
        return new Response(Uint8Array.from(atob(a.data), (ch) => ch.charCodeAt(0)), { headers: { "content-type": "image/jpeg", "cache-control": "public, max-age=3600" } });
      }
      if (path === "/v1/live/ws") return await liveSocket(req, env, url);
      if (path.startsWith("/v1/live/") || path.startsWith("/v1/community/") || path.startsWith("/v1/id/community/")) return await liveRoutes(req, env, path, url);
      if (path === "/v1/comments" || path.startsWith("/v1/id/comments")) return await commentRoutes(req, env, path, url);
      if (path.startsWith("/v1/id/ded")) return await dedRoutes(req, env, path);
      if (path.startsWith("/v1/id")) return await sonoraId(req, env, path);
      if (path.startsWith("/v1/ai/")) return await aiRoutes(req, env, path);

      const uid = await userFrom(req, env);
      if (!uid) return err("Non autorizzato", 401);

      if (req.method === "POST" && path === "/v1/events") {
        const { events } = await req.json();
        if (!Array.isArray(events) || events.length > 200) return err("Troppi eventi");
        const st = env.DB.prepare("INSERT OR IGNORE INTO events(user_id,ts,track_id,title,artist,thumb,ms) VALUES(?,?,?,?,?,?,?)");
        const batch = events
          .filter((e) => e && Number.isFinite(e.ts) && typeof e.id === "string")
          .map((e) => st.bind(uid, e.ts, e.id.slice(0, 40), String(e.title || "").slice(0, 200), String(e.artist || "").slice(0, 200), String(e.thumb || "").slice(0, 400), Math.max(0, Math.min(+e.ms || 0, 36000000))));
        if (batch.length) await env.DB.batch(batch);
        return J({ ok: true, saved: batch.length });
      }

      if (req.method === "GET" && path === "/v1/wrapped") {
        const year = parseInt(url.searchParams.get("year")) || new Date().getUTCFullYear();
        const from = Date.UTC(year, 0, 1), to = Date.UTC(year + 1, 0, 1);
        const rows = (await env.DB.prepare("SELECT ts,track_id,title,artist,thumb,ms FROM events WHERE user_id=? AND ts>=? AND ts<? LIMIT 100000").bind(uid, from, to).all()).results;
        const byTrack = new Map(), byArtist = new Map(), months = {}, hours = {};
        let ms = 0;
        for (const r of rows) {
          ms += r.ms;
          const t = byTrack.get(r.track_id) || { id: r.track_id, title: r.title, artist: r.artist, thumb: r.thumb, plays: 0 };
          t.plays++; byTrack.set(r.track_id, t);
          const an = (r.artist || "").split(/,| & /)[0].trim();
          if (an) { const a = byArtist.get(an) || { name: an, ms: 0, plays: 0 }; a.ms += r.ms; a.plays++; byArtist.set(an, a); }
          const d = new Date(r.ts);
          months[d.getUTCMonth() + 1] = (months[d.getUTCMonth() + 1] || 0) + 1;
          hours[d.getUTCHours()] = (hours[d.getUTCHours()] || 0) + 1;
        }
        const top = (o) => Object.entries(o).sort((a, b) => b[1] - a[1])[0];
        return J({
          year, minutes: Math.floor(ms / 60000), plays: rows.length, distinctTracks: byTrack.size,
          topTracks: [...byTrack.values()].sort((a, b) => b.plays - a.plays).slice(0, 5),
          topArtists: [...byArtist.values()].sort((a, b) => b.ms - a.ms).slice(0, 5).map((a) => ({ name: a.name, minutes: Math.floor(a.ms / 60000), plays: a.plays })),
          topMonth: top(months) ? +top(months)[0] : 0,
          topHour: top(hours) ? +top(hours)[0] : -1,
        });
      }

      if (req.method === "DELETE" && path === "/v1/me") {
        await env.DB.batch([
          env.DB.prepare("DELETE FROM events WHERE user_id=?").bind(uid),
          env.DB.prepare("DELETE FROM tokens WHERE user_id=?").bind(uid),
          env.DB.prepare("DELETE FROM users WHERE id=?").bind(uid),
        ]);
        return J({ ok: true });
      }
      return err("Non trovato", 404);
    } catch (e) {
      return err("Errore del server", 500);
    }
  },
};
