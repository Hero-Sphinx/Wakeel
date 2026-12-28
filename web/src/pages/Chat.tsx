import { useEffect, useRef, useState } from "react";
import { api, money, newId, weekdays } from "../api";
import "@fontsource-variable/caveat";
import "../chat.css";
import { Rights } from "../Rights";

type Business = {
  name: string;
  slug: string;
  timeZone: string;
  services: { name: string; minutes: number; priceCents: number }[];
  hours: { weekday: number; opens: string; closes: string }[];
};
type Message = { id: string; role: "customer" | "agent"; text: string; failed?: boolean };

const suggestions = ["Book a haircut", "What times are free tomorrow?", "Move my booking", "Cancel my booking"];

/** Booking codes (six letters and digits, with at least one digit) stand out in replies. */
function Codes({ text }: { text: string }) {
  const parts = text.split(/\b([A-Z0-9]{6})\b/g);
  return (
    <>
      {parts.map((p, i) => (i % 2 === 1 && /\d/.test(p) && /[A-Z]/.test(p) ? <span key={i} className="slipcode">{p}</span> : p))}
    </>
  );
}

/** The model is told to write plain text; if it still uses **bold**, show it as bold rather than as stars. */
function Rich({ text }: { text: string }) {
  const parts = text.split(/\*\*(.+?)\*\*/g);
  return (
    <>
      {parts.map((p, i) => {
        const clean = p.replace(/\*\*/g, "");
        return i % 2 === 1 ? <strong key={i}><Codes text={clean} /></strong> : <Codes key={i} text={clean} />;
      })}
    </>
  );
}

function todayIn(zone: string): { weekday: number; time: string } {
  const f = new Intl.DateTimeFormat("en-GB", { timeZone: zone, weekday: "long", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  const parts = Object.fromEntries(f.formatToParts(new Date()).map((p) => [p.type, p.value]));
  return { weekday: weekdays.indexOf(parts.weekday) + 1, time: `${parts.hour}:${parts.minute}` };
}

function OpenToday({ b }: { b: Business }) {
  const now = todayIn(b.timeZone);
  const today = b.hours.filter((h) => h.weekday === now.weekday);
  const open = today.some((h) => h.opens <= now.time && now.time < h.closes);
  const text = today.length === 0 ? "Closed today" : `${open ? "Open now" : "Today"}: ${today.map((h) => `${h.opens} to ${h.closes}`).join(", ")}`;
  return (
    <p className="room-today">
      <span className={`dot ${open ? "open" : ""}`} aria-hidden="true" />
      {text}
    </p>
  );
}

export function Chat({ slug }: { slug: string }) {
  const storeKey = `wakeel:${slug}`;
  const [business, setBusiness] = useState<Business | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [messages, setMessages] = useState<Message[]>(() => JSON.parse(localStorage.getItem(`${storeKey}:messages`) ?? "[]"));
  const [conversationId, setConversationId] = useState<string | null>(() => localStorage.getItem(`${storeKey}:conversation`));
  const [draft, setDraft] = useState("");
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const logRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    api<Business>(`/api/public/${encodeURIComponent(slug)}`).then((r) => (r.ok ? setBusiness(r.data) : setLoadError(r.error)));
  }, [slug]);

  useEffect(() => {
    localStorage.setItem(`${storeKey}:messages`, JSON.stringify(messages.slice(-60)));
    logRef.current?.scrollTo({ top: logRef.current.scrollHeight });
  }, [messages, storeKey]);

  useEffect(() => {
    if (business) document.title = `${business.name} · Wakeel`;
  }, [business]);

  async function deliver(msg: Message) {
    setBusy(true);
    setNotice(null);
    // A retry reuses the message id, so the server answers it once even if the first try got through.
    const r = await api<{ conversationId: string; reply: string }>(`/api/chat/${encodeURIComponent(slug)}`, {
      method: "POST",
      body: { conversationId, clientMessageId: msg.id, message: msg.text },
    });
    setBusy(false);
    if (r.ok) {
      setConversationId(r.data.conversationId);
      localStorage.setItem(`${storeKey}:conversation`, r.data.conversationId);
      setMessages((m) => [...m.map((x) => (x.id === msg.id ? { ...x, failed: false } : x)), { id: `${msg.id}-reply`, role: "agent", text: r.data.reply }]);
    } else {
      setMessages((m) => m.map((x) => (x.id === msg.id ? { ...x, failed: true } : x)));
      setNotice(r.error);
    }
  }

  function send(text: string) {
    const clean = text.trim();
    if (!clean || busy) return;
    const msg: Message = { id: newId(), role: "customer", text: clean.slice(0, 1000) };
    setMessages((m) => [...m, msg]);
    setDraft("");
    void deliver(msg);
  }

  function startOver() {
    localStorage.removeItem(`${storeKey}:messages`);
    localStorage.removeItem(`${storeKey}:conversation`);
    setMessages([]);
    setConversationId(null);
    setNotice(null);
  }

  if (loadError) {
    return (
      <main className="center">
        <div className="card stack">
          <h1>Not found</h1>
          <p className="muted">{loadError}</p>
        </div>
      </main>
    );
  }

  return (
    <main className="room">
      <header className="room-head">
        <div className="room-bar">
          <a className="room-brand" href="/">Wakeel</a>
          {messages.length > 0 && (
            <button className="room-new" type="button" onClick={startOver} disabled={busy}>New conversation</button>
          )}
        </div>
        <div className="room-id">
          <span className="room-avatar" aria-hidden="true">{business?.name.charAt(0) ?? ""}</span>
          <div>
            <h1>{business?.name ?? "\u00a0"}</h1>
            {business && <OpenToday b={business} />}
          </div>
        </div>
        {business && (
          <details className="room-menu">
            <summary>Services and hours</summary>
            <div className="room-leaf">
              <h2>Services</h2>
              {business.services.map((s) => (
                <div className="room-line" key={s.name}>
                  <span>{s.name} <span className="muted">{s.minutes} min</span></span>
                  <span className="room-price">{money(s.priceCents)}</span>
                </div>
              ))}
              <h2>Hours</h2>
              {weekdays.map((day, i) => {
                const h = business.hours.filter((x) => x.weekday === i + 1);
                return (
                  <div className="room-line" key={day}>
                    <span>{day}</span>
                    <span className={h.length ? "" : "muted"}>{h.length ? h.map((x) => `${x.opens} to ${x.closes}`).join(", ") : "Closed"}</span>
                  </div>
                );
              })}
            </div>
          </details>
        )}
      </header>

      <section className="room-sheet">
        <div className="room-log" ref={logRef} aria-live="polite">
          {messages.length === 0 && (
            <div className="room-welcome">
              <p className="msg agent">
                Assalaamu alaykum! I'm the front desk{business ? ` for ${business.name}` : ""}. I can book, move or cancel an appointment, or answer questions about services and times.
              </p>
              <div className="room-suggest">
                {suggestions.map((s) => (
                  <button key={s} type="button" onClick={() => send(s)} disabled={busy}>{s}</button>
                ))}
              </div>
            </div>
          )}
          {messages.map((m) => (
            <div key={m.id} className={`msg ${m.role}${m.failed ? " failed" : ""}`}>
              <Rich text={m.text} />
              {m.failed && (
                <div className="msg-retry">
                  <span>Not sent.</span>
                  <button type="button" onClick={() => deliver(m)} disabled={busy}>Send again</button>
                </div>
              )}
            </div>
          ))}
          {busy && (
            <p className="msg agent msg-typing" aria-label="Checking"><span /><span /><span /></p>
          )}
          {notice && <p className="room-error" role="alert">{notice}</p>}
        </div>

        <form
          className="room-composer"
          onSubmit={(e) => {
            e.preventDefault();
            send(draft);
          }}
        >
          <textarea
            aria-label="Your message"
            placeholder="Type a message"
            rows={1}
            maxLength={1000}
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !e.shiftKey) {
                e.preventDefault();
                send(draft);
              }
            }}
          />
          <button className="room-send" type="submit" disabled={busy || !draft.trim()} aria-label="Send" />
        </form>
      </section>
      <Rights className="rights room-rights" />
    </main>
  );
}
