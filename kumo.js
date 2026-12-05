// Kumo account on the website: the same Supabase project, tables and data as the app.
// The publishable key is public by design; row-level security keeps each account's data its own.
"use strict";
const KUMO = { url: "https://xaiwuqyudxmypdairyab.supabase.co", key: "sb_publishable_XH_vVGedmDfC0KTNUqpWbA_q35TWZXL" };
const SESSION_KEY = "kumo.session";

function $(sel, root) { return (root || document).querySelector(sel); }
function el(tag, attrs, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (k === "class") e.className = v;
    else if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (v !== null && v !== undefined && v !== false) e.setAttribute(k, v === true ? "" : v);
  }
  for (const kid of kids.flat()) if (kid !== null && kid !== undefined && kid !== false) e.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
  return e;
}

const Account = {
  session() { try { return JSON.parse(localStorage.getItem(SESSION_KEY)); } catch { return null; } },
  keep(o) {
    const s = { access: o.access_token, refresh: o.refresh_token, user: o.user && o.user.id, email: o.user && o.user.email,
      meta: (o.user && o.user.user_metadata) || {}, expires: Date.now() + (o.expires_in || 3600) * 1000 - 60000 };
    localStorage.setItem(SESSION_KEY, JSON.stringify(s));
    return s;
  },
  logout() { localStorage.removeItem(SESSION_KEY); },

  async api(path, opts) {
    opts = opts || {};
    const headers = Object.assign({ apikey: KUMO.key, "Content-Type": "application/json" }, opts.headers || {});
    const r = await fetch(KUMO.url + path, Object.assign({}, opts, { headers }));
    const text = await r.text();
    let body = null; try { body = text ? JSON.parse(text) : null; } catch { body = text; }
    return { ok: r.ok, status: r.status, body };
  },
  errorOf(r, fallback) {
    const b = r.body || {};
    return (typeof b === "object" && (b.msg || b.error_description || b.message || b.error)) || fallback;
  },

  /** A valid access token, refreshed when needed; null when logged out. */
  async token() {
    const s = this.session();
    if (!s) return null;
    if (Date.now() < s.expires) return s.access;
    const r = await this.api("/auth/v1/token?grant_type=refresh_token", { method: "POST", body: JSON.stringify({ refresh_token: s.refresh }) });
    if (!r.ok) { this.logout(); return null; }
    return this.keep(r.body).access;
  },
  async authed(path, opts) {
    const t = await this.token();
    if (!t) throw new Error("Log in again.");
    opts = opts || {};
    opts.headers = Object.assign({ Authorization: "Bearer " + t }, opts.headers || {});
    return this.api(path, opts);
  },

  /** Email or username. A username is turned into its email by the database, only with the right password. */
  async login(who, password) {
    who = who.trim();
    let email = who;
    if (!who.includes("@") || who.startsWith("@")) {
      const r = await this.api("/rest/v1/rpc/login_email", { method: "POST", body: JSON.stringify({ name: who.replace(/^@/, ""), pass: password }) });
      if (!r.ok) throw new Error(/Too many/.test(JSON.stringify(r.body)) ? "Too many tries. Wait 15 minutes." : "Couldn't log in.");
      if (!r.body) throw new Error("Wrong username or password.");
      email = r.body;
    }
    const r = await this.api("/auth/v1/token?grant_type=password", { method: "POST", body: JSON.stringify({ email, password }) });
    if (!r.ok) throw new Error(/confirm/i.test(this.errorOf(r, "")) ? "Confirm your email first: open the link Kumo sent you." : (who.includes("@") ? "Wrong email or password." : "Wrong username or password."));
    this.keep(r.body);
    await this.claimUsername();
  },

  validName(n) { return /^[A-Za-z0-9_]{3,20}$/.test(n); },
  async usernameFree(n) {
    const r = await this.api("/rest/v1/profiles?select=id&limit=1&username=ilike." + encodeURIComponent(n.replace(/_/g, "\\_")));
    return r.ok ? r.body.length === 0 : null;
  },

  /** Returns true when the account is ready, false when a confirmation email was sent first. */
  async signup(email, username, password) {
    email = email.trim(); username = username.trim().replace(/^@/, "");
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) throw new Error("That email doesn't look right.");
    if (!this.validName(username)) throw new Error("Usernames are 3–20 letters, numbers or _.");
    if (password.length < 8) throw new Error("Use a password of at least 8 characters.");
    if (await this.usernameFree(username) === false) throw new Error("@" + username + " is taken. Try another.");
    const back = encodeURIComponent(location.origin + "/account/");
    const r = await this.api("/auth/v1/signup?redirect_to=" + back, { method: "POST", body: JSON.stringify({ email, password, data: { username } }) });
    if (!r.ok) {
      const m = this.errorOf(r, "Couldn't create the account.");
      throw new Error(/already/i.test(m) ? "There's already an account with that email. Log in instead." : /rate/i.test(m) ? "Too many sign-ups just now. Try again in an hour." : m);
    }
    if (!r.body || !r.body.access_token) return false;
    this.keep(r.body);
    await this.claimUsername();
    return true;
  },

  /** After the email link: the session arrives in the page address. */
  fromLink() {
    if (!location.hash.includes("access_token=")) return false;
    const p = new URLSearchParams(location.hash.slice(1));
    history.replaceState(null, "", location.pathname);
    const access = p.get("access_token");
    let user = {};
    try { user = JSON.parse(atob(access.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))); } catch {}
    this.keep({ access_token: access, refresh_token: p.get("refresh_token"), expires_in: Number(p.get("expires_in") || 3600),
      user: { id: user.sub, email: user.email, user_metadata: user.user_metadata || {} } });
    return true;
  },

  async profile() {
    const s = this.session(); if (!s) return null;
    const r = await this.authed("/rest/v1/profiles?select=id,username,avatar&id=eq." + s.user);
    return r.ok ? (r.body[0] || null) : null;
  },
  async saveUsername(name) {
    name = name.trim().replace(/^@/, "");
    if (!this.validName(name)) throw new Error("Usernames are 3–20 letters, numbers or _.");
    const s = this.session();
    const cur = await this.profile();
    const row = { id: s.user, username: name, avatar: cur ? cur.avatar : null };
    const r = await this.authed("/rest/v1/profiles?on_conflict=id", { method: "POST", headers: { Prefer: "resolution=merge-duplicates,return=representation" }, body: JSON.stringify([row]) });
    if (!r.ok) throw new Error(/23505|duplicate/.test(JSON.stringify(r.body)) ? "@" + name + " is taken. Try another." : "Couldn't save the username.");
    return r.body[0];
  },
  /** The username picked at sign-up, saved once the account can log in. */
  async claimUsername() {
    const s = this.session(); if (!s) return;
    const wanted = s.meta && s.meta.username;
    if (!wanted) return;
    try { if (!(await this.profile())) await this.saveUsername(wanted); } catch {}
  },

  // ---- the account's synced data (the same row the app reads) ----
  async data() {
    const s = this.session();
    const r = await this.authed("/rest/v1/user_data?select=watchlist,progress&user_id=eq." + s.user);
    if (!r.ok) throw new Error("Couldn't read your account.");
    const row = r.body[0] || {};
    return { watchlist: row.watchlist || {}, progress: row.progress || {} };
  },
  /** Changes some of the account's settings: change(progress) edits it in place. Checked again after a moment,
   *  in case a device saved at the same instant. */
  async change(change, check) {
    const s = this.session();
    const write = async () => {
      const d = await this.data();
      change(d.progress);
      const row = { user_id: s.user, watchlist: d.watchlist, progress: d.progress, updated_at: new Date().toISOString() };
      const r = await this.authed("/rest/v1/user_data?on_conflict=user_id", { method: "POST", headers: { Prefer: "resolution=merge-duplicates" }, body: JSON.stringify([row]) });
      if (!r.ok) throw new Error("Couldn't save. Try again.");
    };
    await write();
    if (check) setTimeout(async () => { try { const d = await this.data(); if (!check(d.progress)) await write(); } catch {} }, 4000);
  },
};

function navbar(active) {
  const s = Account.session();
  const links = [["/", "Get Kumo"], ["/extensions/", "Extensions"], ["/account/", s ? "Account" : "Log in"]];
  const nav = el("nav", { class: "nav" },
    active === "/" ? el("span") : el("a", { href: "/", class: "brand" }, el("img", { src: "/logo.png", alt: "Kumo", width: 743, height: 280 })),
    el("div", { class: "links" }, links.map(([h, t]) => el("a", { href: h, class: h === active ? "on" : "" }, t)),
      el("a", { href: "https://ko-fi.com/kumo07", class: "support", target: "_blank", rel: "noopener" }, "♥ Support")));
  // The same tip-jar line at the bottom of every page.
  document.addEventListener("DOMContentLoaded", supportFooter);
  if (document.readyState !== "loading") supportFooter();
  return nav;
}
function supportFooter() {
  const main = document.querySelector("main");
  if (!main || document.getElementById("support")) return;
  main.append(el("footer", { id: "support" }, "Kumo is free and made by one person. If you enjoy it, you can ",
    el("a", { href: "https://ko-fi.com/kumo07", target: "_blank", rel: "noopener" }, "leave a tip on Ko-fi"), ". Nothing is locked behind it."));
}
