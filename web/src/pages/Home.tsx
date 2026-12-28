import { useEffect, useRef, useState, type CSSProperties } from "react";
import "@fontsource-variable/caveat";
import "../landing.css";

/**
 * The landing page. Its one big moment is the desk: an appointment book lying open, and a phone
 * standing in front of it. The phone plays a made-up chat with the demo salon, and the book shows
 * what the booking system did at each step: open slots light up, then the booking lands as a slip.
 */

type Message = { from: "customer" | "agent"; text: string; code?: string; at: number };

// Stages: 1 first message, 2 typing, 3 reply (slots light up), 4 second message, 5 typing,
// 6 the slip lands on the page, 7 confirmation (reminder ribbon appears).
const LAST_STAGE = 7;
const messages: Message[] = [
  { from: "customer", text: "Salaam! Any haircut tomorrow after 5?", at: 1 },
  { from: "agent", text: "Wa alaykum salaam! I have 17:00 with Amina or 17:15 with Yusuf. Which suits you?", at: 3 },
  { from: "customer", text: "17:00 with Amina please. I'm Zara, zara@example.com", at: 4 },
  { from: "agent", text: "Done. You're in with Amina on Tuesday at 17:00. Your booking code is", code: "K7Q2MD", at: 7 },
];
const typingAt = [2, 5, 6];

const captions: Record<number, string> = {
  0: "A customer is about to message the salon.",
  1: "Reading the message.",
  2: "Checking both pages for open times after 17:00.",
  3: "Found two open times. Only free slots are offered.",
  4: "Zara picked Amina at 17:00.",
  5: "Asking the booking system to hold 17:00.",
  6: "Written in. The booking system confirmed the slot was still free.",
  7: "Confirmation emailed, and a reminder set for Monday.",
};

const pause: Record<number, number> = { 0: 1100, 1: 900, 2: 1300, 3: 1700, 4: 900, 5: 900, 6: 1200 };

const reducedMotion = () => typeof window !== "undefined" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

function usePlayback() {
  const [stage, setStage] = useState(() => (reducedMotion() ? LAST_STAGE : 0));
  useEffect(() => {
    if (stage >= LAST_STAGE) return;
    const t = setTimeout(() => setStage((s) => s + 1), pause[stage]);
    return () => clearTimeout(t);
  }, [stage]);
  return { stage, replay: () => setStage(0) };
}

const clamp = (n: number) => Math.max(-1, Math.min(1, n));

/** Tilts the desk: with the mouse on desktop, with the phone's motion sensor on Android, otherwise with scrolling. */
function useTilt<T extends HTMLElement>() {
  const ref = useRef<T>(null);
  useEffect(() => {
    const el = ref.current;
    if (!el || reducedMotion()) return;
    let tx = 0, ty = 0, x = 0, y = 0, raf = 0, sensor = false;
    const step = () => {
      x += (tx - x) * 0.09;
      y += (ty - y) * 0.09;
      el.style.setProperty("--tx", x.toFixed(4));
      el.style.setProperty("--ty", y.toFixed(4));
      raf = Math.abs(tx - x) + Math.abs(ty - y) > 0.002 ? requestAnimationFrame(step) : 0;
    };
    const kick = () => { if (!raf) raf = requestAnimationFrame(step); };
    const onPointer = (e: PointerEvent) => {
      if (e.pointerType !== "mouse") return;
      const r = el.getBoundingClientRect();
      tx = clamp(((e.clientX - r.left) / r.width) * 2 - 1);
      ty = clamp(((e.clientY - r.top) / r.height) * 2 - 1);
      kick();
    };
    const onLeave = () => { tx = 0; ty = 0; kick(); };
    const onScroll = () => {
      if (sensor) return;
      const r = el.getBoundingClientRect();
      ty = clamp((-r.top / Math.max(r.height, 1)) * 2.2 - 0.2);
      tx = ty * 0.35;
      kick();
    };
    const onOrient = (e: DeviceOrientationEvent) => {
      if (e.gamma == null || e.beta == null) return;
      sensor = true;
      tx = clamp(e.gamma / 22);
      ty = clamp((e.beta - 45) / 22);
      kick();
    };
    const needsPermission = typeof (DeviceOrientationEvent as unknown as { requestPermission?: unknown }).requestPermission === "function";
    el.addEventListener("pointermove", onPointer);
    el.addEventListener("pointerleave", onLeave);
    window.addEventListener("scroll", onScroll, { passive: true });
    if (!needsPermission && window.matchMedia("(pointer: coarse)").matches) window.addEventListener("deviceorientation", onOrient);
    return () => {
      cancelAnimationFrame(raf);
      el.removeEventListener("pointermove", onPointer);
      el.removeEventListener("pointerleave", onLeave);
      window.removeEventListener("scroll", onScroll);
      window.removeEventListener("deviceorientation", onOrient);
    };
  }, []);
  return ref;
}

type Row = { time: string; name?: string; service?: string; slot?: "amina" | "yusuf" };
const pages: { staff: string; rows: Row[] }[] = [
  {
    staff: "Amina",
    rows: [
      { time: "09:00", name: "Hana", service: "Colour" },
      { time: "10:30", name: "Sara", service: "Haircut" },
      { time: "12:00" },
      { time: "13:00", name: "Lina", service: "Haircut" },
      { time: "14:30", name: "Mona", service: "Colour" },
      { time: "16:00", name: "Huda", service: "Haircut" },
      { time: "17:00", slot: "amina" },
    ],
  },
  {
    staff: "Yusuf",
    rows: [
      { time: "09:30", name: "Bilal", service: "Beard trim" },
      { time: "11:00", name: "Omar", service: "Haircut" },
      { time: "12:15", name: "Idris", service: "Beard trim" },
      { time: "14:00", name: "Adam", service: "Haircut" },
      { time: "15:30", name: "Musa", service: "Colour" },
      { time: "16:15", name: "Tariq", service: "Haircut" },
      { time: "17:15", slot: "yusuf" },
    ],
  },
];

function Book({ stage }: { stage: number }) {
  const lit = stage >= 2 && stage < 6;
  return (
    <div className="book">
      <div className="book-cover" />
      <div className="book-block" />
      {pages.map((page, p) => (
        <div className={`leaf leaf-${p === 0 ? "left" : "right"}`} key={page.staff}>
          <div className="leaf-head">
            <span className="leaf-staff">{page.staff}</span>
            <span className="leaf-date">Tuesday 12 January</span>
          </div>
          {page.rows.map((row) => (
            <div className={`leaf-row${row.slot ? " slot" : ""}${row.slot && lit ? " lit" : ""}`} key={row.time}>
              <span className="leaf-time">{row.time}</span>
              {row.name && (
                <span className="hand">
                  {row.name} <span className="hand-service">{row.service}</span>
                </span>
              )}
              {row.slot && !(row.slot === "amina" && stage >= 6) && <span className="leaf-open">open</span>}
            </div>
          ))}
        </div>
      ))}
      {stage >= 6 && (
        <div className="book-slip">
          <span className="book-slip-name">Zara, Haircut</span>
          <span className="book-slip-code">K7Q2MD</span>
          <span className="book-stamp">Booked</span>
        </div>
      )}
      {stage >= 7 && <div className="ribbon">Reminder Mon 17:00</div>}
    </div>
  );
}

function Phone({ stage }: { stage: number }) {
  const shown = messages.filter((m) => m.at <= stage);
  return (
    <div className="phone3d" role="img" aria-label="A customer books a haircut with Noor Hair Studio in a chat">
      <div className="phone-screen">
        <div className="pscreen-top">
          <span className="pscreen-avatar" aria-hidden="true">N</span>
          <span>
            <strong>Noor Hair Studio</strong>
            <span className="pscreen-status">Replies right away</span>
          </span>
        </div>
        <div className="pscreen-log">
          {shown.map((m) => (
            <p className={`pb ${m.from}`} key={m.at}>
              {m.text}
              {m.code && <> <span className="pb-code">{m.code}</span></>}
            </p>
          ))}
          {typingAt.includes(stage) && (
            <p className="pb agent pb-typing" aria-hidden="true"><span /><span /><span /></p>
          )}
        </div>
        <div className="pscreen-input" aria-hidden="true">
          <span>Message</span>
          <span className="pscreen-send" />
        </div>
      </div>
    </div>
  );
}

export function Home() {
  const { stage, replay } = usePlayback();
  const tilt = useTilt<HTMLElement>();
  const done = stage >= LAST_STAGE;

  return (
    <div className="landing">
      <section className="hero" ref={tilt} style={{ "--tx": 0, "--ty": 0 } as CSSProperties}>
        <header className="land-nav">
          <a className="wordmark" href="/">Wakeel</a>
          <nav className="row">
            <a className="nav-link" href="/owner">Owner sign in</a>
            <a className="button outline" href="/b/noor-hair">Try the demo</a>
          </nav>
        </header>

        <div className="hero-inner">
          <div className="hero-copy">
            <h1>The front desk that answers every message.</h1>
            <p className="lede">
              Wakeel books, moves and cancels appointments for salons, clinics and studios. It talks like your best receptionist,
              and it can only write in times your calendar really has free.
            </p>
            <div className="row">
              <a className="button gold big" href="/b/noor-hair">Try the demo</a>
              <a className="button outline big" href="/owner">See the owner dashboard</a>
            </div>
            <p className="hero-note">The demo is a made-up salon in Toronto. Book, move or cancel anything. Nobody gets charged.</p>
          </div>

          <div className="hero-stage">
            <div className="tabletop">
              <div className="scene">
                <Book stage={stage} />
                <div className="phone-shadow" />
                <Phone stage={stage} />
              </div>
            </div>
            <div className="caption">
              <p aria-live="polite"><span className={`caption-dot${done ? " done" : ""}`} aria-hidden="true" />{captions[stage]}</p>
              {done && <button className="caption-replay" onClick={replay}>Play it again</button>}
            </div>
          </div>
        </div>
      </section>

      <section className="rules">
        <div className="rules-head">
          <h2>It helps your customers. You stay in charge.</h2>
          <p>The AI only talks. Every booking goes through the same rules your front desk follows.</p>
        </div>
        <dl className="rules-list">
          <div>
            <dt>Only real open times</dt>
            <dd>Hours, service lengths, breaks and notice periods are checked by the booking system, not left to the AI. Two people can't get the same slot.</dd>
          </div>
          <div>
            <dt>Money waits for you</dt>
            <dd>Refunds, late fees and deposits go to your approval list. Wakeel never gives money away or charges anyone on its own.</dd>
          </div>
          <div>
            <dt>Cancellations get filled</dt>
            <dd>When someone cancels, the next person on the waitlist gets an email with a link to take the slot.</dd>
          </div>
          <div>
            <dt>Everything it did, written down</dt>
            <dd>Every booking, change and refusal is logged with what was asked and what happened, so you can check any conversation.</dd>
          </div>
        </dl>
      </section>

      <section className="peek">
        <div className="peek-copy">
          <h2>Your morning, in one line</h2>
          <p>Open the dashboard and see today's appointments, what changed overnight and what needs your decision.</p>
          <a className="button primary" href="/owner">See the owner dashboard</a>
        </div>
        <div className="peek-stage" aria-hidden="true">
          <div className="peek-card">
            <p className="peek-line">6 appointments on Tuesday, first at 09:00. In the last day: 3 new, 1 cancelled, 1 moved. One fee is waiting for your decision.</p>
            <div className="peek-counts">
              <div><strong>6</strong><span>today</span></div>
              <div><strong>3</strong><span>new</span></div>
              <div><strong>1</strong><span>to decide</span></div>
            </div>
            <div className="peek-decide">
              <span>Late fee of $15 for a missed haircut</span>
              <span className="peek-buttons"><span className="peek-yes">Approve</span><span className="peek-no">Decline</span></span>
            </div>
          </div>
        </div>
      </section>

      <section className="closing">
        <h2>See it handle a real conversation.</h2>
        <p>Ask for a time, change your mind, ask for a refund. Try to trick it.</p>
        <a className="button gold big" href="/b/noor-hair">Try the demo</a>
      </section>

      <footer className="land-foot">
        <span>Wakeel is open source.</span>
        <a href="https://github.com/Hero-Sphinx/Wakeel">Read the code on GitHub</a>
        <span className="land-rights">© {new Date().getFullYear()} Abdullahi Salami. All rights reserved.</span>
      </footer>
    </div>
  );
}
