import { useCallback, useEffect, useRef, useState } from "react";
import type { ReactNode } from "react";
import { api, money, SIGNED_OUT, weekdays } from "../api";
import "@fontsource-variable/caveat";
import "../owner.css";
import { Rights } from "../Rights";

type Me = { email: string; name: string; business: { name: string; slug: string; timeZone: string } };
type Booking = { id: string; code: string; serviceName: string; staffName: string; startsAt: string; clientName: string; clientEmail: string; status: string; localTime: string };
type Approval = { id: string; kind: string; amountCents: number; reason: string; status: string; bookingCode: string; clientName: string; clientEmail: string; decidedNote: string; createdAt: string };
type Entry = { id: string; serviceName: string; date: string; clientName: string; clientEmail: string; status: string; position: number };
type Audit = { id: string; actor: string; action: string; detail: string; outcome: string; at: string };
type Mail = { id: string; to: string; subject: string; body: string; status: string; createdAt: string };
type Summary = { date: string; bookings: number; bookedToday: number; cancelledToday: number; rescheduledToday: number; pendingApprovals: number; waiting: number; firstAppointment: string; text: string };
type Service = { id: string; name: string; durationMinutes: number; priceCents: number; staffIds: string[]; active: boolean };
type Hours = { weekday: number; opens: string; closes: string };
type Settings = { services: { services: Service[] }; staff: { staff: { id: string; name: string }[] }; hours: { hours: Hours[] } };

const tabs = ["Today", "Bookings", "Approvals", "Waitlist", "Activity", "Emails", "Settings"] as const;
type Tab = (typeof tabs)[number];

const when = (iso: string) => (iso ? new Date(iso).toLocaleString(undefined, { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" }) : "");

/** Loads a list for a tab and gives a way to reload it after a change. */
function useLoad<T>(path: string) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(() => {
    api<T>(path).then((r) => {
      if (r.ok) { setData(r.data); setError(null); } else setError(r.error);
    });
  }, [path]);
  useEffect(load, [load]);
  return { data, error, reload: load };
}

function Shell({ children, error }: { children: ReactNode; error: string | null }) {
  return (
    <div className="stack">
      {error && <p className="error" role="alert">{error}</p>}
      {children}
    </div>
  );
}

function Empty({ text }: { text: string }) {
  return <div className="list"><div className="item muted">{text}</div></div>;
}

/** The next booked appointments, written on a page of the appointment book. */
function NextUp({ onOpen }: { onOpen: (t: Tab) => void }) {
  const { data } = useLoad<{ bookings: Booking[] }>("/api/owner/bookings?days=14");
  if (!data) return null;
  const next = data.bookings.filter((b) => b.status === "booked").slice(0, 6);
  return (
    <section className="dash-leaf">
      <div className="dash-leaf-head">
        <h2>Next up</h2>
        {next.length > 0 && <button className="dash-link" onClick={() => onOpen("Bookings")}>All bookings</button>}
      </div>
      {next.length === 0 && <p className="dash-leaf-empty">Nothing booked in the next two weeks. When a customer books in the chat, it's written in here.</p>}
      {next.map((b) => (
        <div className="dash-row" key={b.id}>
          <span className="dash-time">{b.localTime.split(", ")[0]}<strong>{b.localTime.split(", ")[1]}</strong></span>
          <span className="dash-who">
            <span className="dash-hand">{b.clientName}</span>
            <span className="dash-what">{b.serviceName} with {b.staffName}</span>
          </span>
          <span className="dash-code">{b.code}</span>
        </div>
      ))}
    </section>
  );
}

function Today({ onOpen }: { onOpen: (t: Tab) => void }) {
  const { data, error } = useLoad<Summary>("/api/owner/summary");
  return (
    <Shell error={error}>
      {data && (
        <section className="summary">
          <p>{data.text}</p>
          <div className="counts">
            <div><strong>{data.bookings}</strong><span>appointments today</span></div>
            <div><strong>{data.bookedToday}</strong><span>new in the last day</span></div>
            <div><strong>{data.cancelledToday}</strong><span>cancelled</span></div>
            <div><strong>{data.waiting}</strong><span>on the waitlist</span></div>
          </div>
        </section>
      )}
      {data && data.pendingApprovals > 0 && (
        <div className="notice row">
          <span>{data.pendingApprovals} {data.pendingApprovals === 1 ? "decision is" : "decisions are"} waiting for you.</span>
          <button className="quiet" onClick={() => onOpen("Approvals")}>Review</button>
        </div>
      )}
      <NextUp onOpen={onOpen} />
    </Shell>
  );
}

function Bookings() {
  const { data, error, reload } = useLoad<{ bookings: Booking[] }>("/api/owner/bookings?days=14");
  const [actionError, setActionError] = useState<string | null>(null);
  async function cancel(b: Booking) {
    if (!window.confirm(`Cancel ${b.clientName}'s ${b.serviceName} on ${b.localTime}? They'll get an email.`)) return;
    const r = await api(`/api/owner/bookings/${b.id}/cancel`, { method: "POST", body: { reason: "Cancelled by the business" } });
    if (!r.ok) setActionError(r.error);
    reload();
  }
  const list = (data?.bookings ?? []).filter((b) => b.status === "booked");
  const byDay = list.reduce<Record<string, Booking[]>>((acc, b) => {
    const day = b.localTime.split(",")[0];
    (acc[day] ??= []).push(b);
    return acc;
  }, {});
  return (
    <Shell error={error ?? actionError}>
      {data && list.length === 0 && <Empty text="No appointments in the next two weeks." />}
      {Object.entries(byDay).map(([day, items]) => (
        <section className="dash-leaf" key={day}>
          <div className="dash-leaf-head"><h2>{day}</h2><span className="muted small">{items.length} booked</span></div>
          {items.map((b) => (
            <div className="dash-row" key={b.id}>
              <span className="dash-time"><strong>{b.localTime.split(", ")[1]}</strong></span>
              <span className="dash-who">
                <span className="dash-hand">{b.clientName}</span>
                <span className="dash-what">{b.serviceName} with {b.staffName}</span>
                <span className="dash-email">{b.clientEmail}</span>
              </span>
              <span className="dash-code">{b.code}</span>
              <button className="dash-cancel" onClick={() => cancel(b)}>Cancel</button>
            </div>
          ))}
        </section>
      ))}
    </Shell>
  );
}

function ApprovalRow({ a, onDone }: { a: Approval; onDone: () => void }) {
  const [amount, setAmount] = useState((a.amountCents / 100).toFixed(2));
  const [note, setNote] = useState("");
  const [error, setError] = useState<string | null>(null);
  async function decide(approve: boolean) {
    const cents = Math.round(parseFloat(amount || "0") * 100);
    if (!Number.isFinite(cents) || cents < 0) return setError("Enter an amount like 15.00");
    const r = await api(`/api/owner/approvals/${a.id}/decide`, { method: "POST", body: { approve, note, amountCents: cents } });
    if (r.ok) onDone(); else setError(r.error);
  }
  return (
    <div className="item">
      <div className="head">
        <h3>{a.kind === "fee" ? "Late-cancellation fee" : a.kind === "refund" ? "Refund request" : "Deposit"}</h3>
        <span className={`status ${a.status}`}>{a.status}</span>
      </div>
      <p className="small">{a.clientName} ({a.clientEmail}), booking <span className="code">{a.bookingCode}</span>, {when(a.createdAt)}</p>
      {a.reason && <p className="small muted">“{a.reason}”</p>}
      {a.status === "pending" ? (
        <div className="stack">
          <div className="grid2">
            <label>Amount ($)<input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} /></label>
            <label>Note for your records<input value={note} maxLength={300} onChange={(e) => setNote(e.target.value)} /></label>
          </div>
          <div className="row">
            <button className="primary" onClick={() => decide(true)}>Approve</button>
            <button className="quiet" onClick={() => decide(false)}>Decline</button>
          </div>
          <p className="muted small">Wakeel records your decision. Money moves through your own payment system.</p>
          {error && <p className="error">{error}</p>}
        </div>
      ) : (
        <p className="small muted">{money(a.amountCents)}{a.decidedNote ? `: ${a.decidedNote}` : ""}</p>
      )}
    </div>
  );
}

function Approvals() {
  const { data, error, reload } = useLoad<{ approvals: Approval[] }>("/api/owner/approvals");
  return (
    <Shell error={error}>
      {data && data.approvals.length === 0 && <Empty text="Nothing waiting for a decision." />}
      {data && data.approvals.length > 0 && (
        <div className="list">{data.approvals.map((a) => <ApprovalRow key={a.id} a={a} onDone={reload} />)}</div>
      )}
    </Shell>
  );
}

function Waitlist() {
  const { data, error, reload } = useLoad<{ entries: Entry[] }>("/api/owner/waitlist");
  async function remove(e: Entry) {
    if (window.confirm(`Take ${e.clientName} off the waitlist?`)) { await api(`/api/owner/waitlist/${e.id}/remove`, { method: "POST" }); reload(); }
  }
  return (
    <Shell error={error}>
      {data && data.entries.length === 0 && <Empty text="Nobody is waiting." />}
      {data && data.entries.length > 0 && (
        <div className="list">
          {data.entries.map((e) => (
            <div className="item" key={e.id}>
              <div className="head">
                <h3>{e.serviceName}, {e.date}</h3>
                <span className={`status ${e.status}`}>{e.status === "waiting" ? `number ${e.position} in line` : e.status}</span>
              </div>
              <p className="small">{e.clientName} <span className="muted">({e.clientEmail})</span></p>
              <div><button className="quiet small" onClick={() => remove(e)}>Remove</button></div>
            </div>
          ))}
        </div>
      )}
    </Shell>
  );
}

function Activity() {
  const { data, error } = useLoad<{ entries: Audit[] }>("/api/owner/activity");
  return (
    <Shell error={error}>
      <p className="muted small">Every change, and every call the agent made, with what it asked and what it got back.</p>
      {data && data.entries.length === 0 && <Empty text="No activity yet." />}
      {data && data.entries.length > 0 && (
        <div className="list">
          {data.entries.map((e) => (
            <details className="item" key={e.id}>
              <summary className="head">
                <span>{e.action.replace(/^wakeel\./, "")} <span className="muted small">by {e.actor}</span></span>
                <span className="row small"><span className={`status ${e.outcome}`}>{e.outcome}</span>{when(e.at)}</span>
              </summary>
              <pre className="detail">{e.detail}</pre>
            </details>
          ))}
        </div>
      )}
    </Shell>
  );
}

function Emails() {
  const { data, error } = useLoad<{ notifications: Mail[] }>("/api/owner/notifications");
  return (
    <Shell error={error}>
      {data && data.notifications.length === 0 && <Empty text="No emails sent yet." />}
      {data && data.notifications.length > 0 && (
        <div className="list">
          {data.notifications.map((n) => (
            <details className="item" key={n.id}>
              <summary className="head">
                <span>{n.subject} <span className="muted small">to {n.to}</span></span>
                <span className="row small"><span className={`status ${n.status}`}>{n.status}</span>{when(n.createdAt)}</span>
              </summary>
              <pre className="detail">{n.body}</pre>
            </details>
          ))}
        </div>
      )}
    </Shell>
  );
}

function ServiceForm({ s, staff, onSaved }: { s: Service | null; staff: { id: string; name: string }[]; onSaved: () => void }) {
  const [name, setName] = useState(s?.name ?? "");
  const [minutes, setMinutes] = useState(String(s?.durationMinutes ?? 30));
  const [price, setPrice] = useState(((s?.priceCents ?? 0) / 100).toFixed(2));
  const [who, setWho] = useState<string[]>(s?.staffIds ?? []);
  const [active, setActive] = useState(s?.active ?? true);
  const [error, setError] = useState<string | null>(null);
  async function save() {
    const r = await api("/api/owner/services", {
      method: "POST",
      body: { id: s?.id, name, durationMinutes: parseInt(minutes, 10), priceCents: Math.round(parseFloat(price) * 100), staffIds: who, active },
    });
    if (r.ok) { setError(null); onSaved(); if (!s) { setName(""); setWho([]); } } else setError(r.error);
  }
  return (
    <div className="item stack">
      <div className="grid2">
        <label>Name<input value={name} maxLength={80} onChange={(e) => setName(e.target.value)} /></label>
        <label>Minutes<input inputMode="numeric" value={minutes} onChange={(e) => setMinutes(e.target.value)} /></label>
        <label>Price ($)<input inputMode="decimal" value={price} onChange={(e) => setPrice(e.target.value)} /></label>
        <label>Offered<select value={active ? "yes" : "no"} onChange={(e) => setActive(e.target.value === "yes")}><option value="yes">Yes</option><option value="no">No, hidden</option></select></label>
      </div>
      <div className="row small">
        {staff.map((p) => (
          <label key={p.id} className="row" style={{ display: "flex" }}>
            <input type="checkbox" style={{ width: "auto", minHeight: 0 }} checked={who.includes(p.id)}
              onChange={(e) => setWho(e.target.checked ? [...who, p.id] : who.filter((x) => x !== p.id))} />
            {p.name}
          </label>
        ))}
      </div>
      <div><button className="primary" onClick={save}>{s ? "Save" : "Add service"}</button></div>
      {error && <p className="error">{error}</p>}
    </div>
  );
}

function HoursEditor({ initial }: { initial: Hours[] }) {
  const [rows, setRows] = useState<Hours[]>(initial);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);
  const update = (i: number, patch: Partial<Hours>) => setRows(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  async function save() {
    const r = await api<{ hours: Hours[] }>("/api/owner/hours", { method: "PUT", body: { hours: rows } });
    setMessage(r.ok ? { ok: true, text: "Opening hours saved." } : { ok: false, text: r.error });
    if (r.ok) setRows(r.data.hours);
  }
  return (
    <div className="list">
      {rows.map((h, i) => (
        <div className="item" key={i}>
          <div className="grid2">
            <label>Day<select value={h.weekday} onChange={(e) => update(i, { weekday: parseInt(e.target.value, 10) })}>{weekdays.map((d, k) => <option key={d} value={k + 1}>{d}</option>)}</select></label>
            <div className="grid2">
              <label>Opens<input type="time" value={h.opens} onChange={(e) => update(i, { opens: e.target.value })} /></label>
              <label>Closes<input type="time" value={h.closes} onChange={(e) => update(i, { closes: e.target.value })} /></label>
            </div>
          </div>
          <div><button className="quiet small" onClick={() => setRows(rows.filter((_, j) => j !== i))}>Remove</button></div>
        </div>
      ))}
      <div className="item row">
        <button className="quiet" onClick={() => setRows([...rows, { weekday: 1, opens: "09:00", closes: "17:00" }])}>Add opening time</button>
        <button className="primary" onClick={save}>Save hours</button>
      </div>
      {message && <div className="item"><p className={message.ok ? "notice" : "error"}>{message.text}</p></div>}
    </div>
  );
}

function SettingsTab() {
  const { data, error, reload } = useLoad<Settings>("/api/owner/settings");
  return (
    <Shell error={error}>
      {data && (
        <>
          <h2>Services</h2>
          <div className="list">
            {data.services.services.map((s) => <ServiceForm key={s.id} s={s} staff={data.staff.staff} onSaved={reload} />)}
            <ServiceForm key={`new-${data.services.services.length}`} s={null} staff={data.staff.staff} onSaved={reload} />
          </div>
          <h2>Opening hours</h2>
          <p className="muted small">Times are in the business's own time zone. Add two rows for a day with a break.</p>
          <HoursEditor initial={data.hours.hours} />
        </>
      )}
    </Shell>
  );
}

function Login({ onIn, notice }: { onIn: () => void; notice?: string | null }) {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [demo, setDemo] = useState<{ ownerEmail: string; password: string } | null>(null);
  useEffect(() => {
    api<{ ownerEmail: string; password: string }>("/api/public/demo").then((r) => r.ok && setDemo(r.data));
  }, []);
  async function signIn(username: string, pass: string) {
    setBusy(true);
    const r = await api("/api/login", { method: "POST", body: { username, password: pass } });
    setBusy(false);
    if (r.ok) onIn();
    else setError(r.status === 401 ? "That email and password don't match." : r.error);
  }
  function submit(e: React.FormEvent) {
    e.preventDefault();
    void signIn(email, password);
  }
  return (
    <main className="center auth">
      <div className="auth-wrap">
      <a className="auth-brand" href="/">Wakeel</a>
      <form className="card stack" onSubmit={submit}>
        <h1>Owner sign in</h1>
        {notice && !error && <p className="notice">{notice}</p>}
        <label>Email<input type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} /></label>
        <label>Password<input type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} /></label>
        {error && <p className="error" role="alert">{error}</p>}
        <button className="primary" type="submit" disabled={busy}>{busy ? "Signing in…" : "Sign in"}</button>
        {demo && (
          <div className="notice stack">
            <p>Just looking? Sign in as the owner of the demo salon, Noor Hair Studio.</p>
            <button type="button" className="quiet" disabled={busy} onClick={() => signIn(demo.ownerEmail, demo.password)}>Use the demo account</button>
          </div>
        )}
        <a className="small" href="/">Back to Wakeel</a>
      </form>
      <Rights />
      </div>
    </main>
  );
}

export function Owner() {
  const [me, setMe] = useState<Me | null>(null);
  const [checked, setChecked] = useState(false);
  const [tab, setTab] = useState<Tab>("Today");
  const [pending, setPending] = useState(0);
  const [ended, setEnded] = useState<string | null>(null);
  const signedIn = useRef(false);
  signedIn.current = me !== null;

  const loadMe = useCallback(() => {
    api<Me>("/api/owner/me").then((r) => { setMe(r.ok ? r.data : null); setChecked(true); });
    api<Summary>("/api/owner/summary").then((r) => r.ok && setPending(r.data.pendingApprovals));
  }, []);
  useEffect(loadMe, [loadMe]);
  useEffect(() => {
    const out = () => {
      if (!signedIn.current) return; // a first visit is simply not signed in yet
      signedIn.current = false;
      setMe(null);
      setEnded("Your session ended. Please sign in again.");
    };
    window.addEventListener(SIGNED_OUT, out);
    return () => window.removeEventListener(SIGNED_OUT, out);
  }, []);

  if (!checked) return <main className="center auth"><p className="auth-brand">Wakeel</p></main>;
  if (!me) return <Login onIn={() => { setEnded(null); setTab("Today"); loadMe(); }} notice={checked && ended ? ended : null} />;

  async function logout() {
    await api("/api/logout", { method: "POST" });
    setMe(null);
  }

  return (
    <div className="dash">
      <header className="dash-head">
        <div className="dash-bar">
          <a className="dash-brand" href="/">Wakeel</a>
          <div className="row">
            <a className="dash-chat" href={`/b/${me.business.slug}`}>Customer chat</a>
            <button className="dash-out" onClick={logout}>Sign out</button>
          </div>
        </div>
        <div className="dash-id">
          <span className="dash-avatar" aria-hidden="true">{me.business.name.charAt(0)}</span>
          <div>
            <h1>{me.business.name}</h1>
            <p>Signed in as {me.email}</p>
          </div>
        </div>
        <nav className="dash-tabs" aria-label="Dashboard">
          {tabs.map((t) => (
            <button key={t} aria-current={tab === t ? "page" : undefined} onClick={() => setTab(t)}>
              {t}{t === "Approvals" && pending > 0 && <span className="badge">{pending}</span>}
            </button>
          ))}
        </nav>
      </header>
      <main className="dash-sheet">
        {tab === "Today" && <Today onOpen={setTab} />}
        {tab === "Bookings" && <Bookings />}
        {tab === "Approvals" && <Approvals />}
        {tab === "Waitlist" && <Waitlist />}
        {tab === "Activity" && <Activity />}
        {tab === "Emails" && <Emails />}
        {tab === "Settings" && <SettingsTab />}
      </main>
      <Rights className="rights dash-rights" />
    </div>
  );
}
