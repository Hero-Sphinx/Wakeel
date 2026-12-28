import { useEffect, useRef, useState } from "react";
import { api, money, newId, weekdays } from "../api";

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
function Rich({ text }: { text: string }) {
  const parts = text.split(/\b([A-Z0-9]{6})\b/g);
  return (
    <>
      {parts.map((p, i) => (i % 2 === 1 && /\d/.test(p) && /[A-Z]/.test(p) ? <span key={i} className="code">{p}</span> : p))}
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
    <p className="today">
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
    <main className="chat">
      <header className="desk">
        <h1>{business?.name ?? " "}</h1>
        {business && <OpenToday b={business} />}
        {business && (
          <details>
            <summary>Services and hours</summary>
            <div className="menu small">
              {business.services.map((s) => (
                <div key={s.name}>
                  <span>{s.name}, {s.minutes} min</span>
                  <span>{money(s.priceCents)}</span>
                </div>
              ))}
              {weekdays.map((day, i) => {
                const h = business.hours.filter((x) => x.weekday === i + 1);
                return (
                  <div key={day}>
                    <span>{day}</span>
                    <span className="muted">{h.length ? h.map((x) => `${x.opens} to ${x.closes}`).join(", ") : "Closed"}</span>
                  </div>
                );
              })}
            </div>
          </details>
        )}
      </header>

      <div className="log" ref={logRef} aria-live="polite">
        {messages.length === 0 && (
          <div className="stack">
            <div className="bubble agent">
              Assalaamu alaykum! I'm the front desk{business ? ` for ${business.name}` : ""}. I can book, move or cancel an appointment, or answer questions about services and times.
            </div>
            <div className="suggestions">
              {suggestions.map((s) => (
                <button key={s} onClick={() => send(s)} disabled={busy}>{s}</button>
              ))}
            </div>
          </div>
        )}
        {messages.map((m) => (
          <div key={m.id} className={`bubble ${m.role} ${m.failed ? "failed" : ""}`}>
            <Rich text={m.text} />
            {m.failed && (
              <div>
                <button className="quiet small" onClick={() => deliver(m)} disabled={busy}>Send again</button>
              </div>
            )}
          </div>
        ))}
        {busy && <p className="typing">Checking…</p>}
        {notice && <p className="error" role="alert">{notice}</p>}
      </div>

      <form
        className="composer"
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
        <button className="primary" type="submit" disabled={busy || !draft.trim()}>Send</button>
        {messages.length > 0 && (
          <button className="quiet" type="button" onClick={startOver} disabled={busy} title="Start a new conversation">New</button>
        )}
      </form>
    </main>
  );
}
