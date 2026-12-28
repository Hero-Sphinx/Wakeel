import { useEffect, useState } from "react";

type Line =
  | { kind: "customer" | "agent"; text: string }
  | { kind: "slip"; service: string; when: string; code: string };

/** A made-up conversation with the demo salon, paired with what the system did at each step. */
const script: { line: Line; step?: string }[] = [
  { line: { kind: "customer", text: "Salaam! Any haircut tomorrow after 5?" } },
  { line: { kind: "agent", text: "Wa alaykum salaam! Tomorrow after 5 I have 17:00 with Amina or 17:15 with Yusuf. Which suits you?" }, step: "Checked open times for Haircut, Tue after 17:00" },
  { line: { kind: "customer", text: "17:00 with Amina. I'm Zara, zara@example.com" } },
  { line: { kind: "slip", service: "Haircut with Amina", when: "Tue 12 Jan, 17:00", code: "K7Q2MD" }, step: "Booked the slot. The calendar confirmed it was still free" },
  { line: { kind: "agent", text: "You're booked. A confirmation email is on its way." }, step: "Queued the confirmation email and a reminder for the day before" },
];

function usePlayback(length: number) {
  const reduce = typeof window !== "undefined" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const [shown, setShown] = useState(reduce ? length : 0);
  useEffect(() => {
    if (reduce || shown >= length) return;
    const t = setTimeout(() => setShown((n) => n + 1), shown === 0 ? 600 : 1500);
    return () => clearTimeout(t);
  }, [shown, length, reduce]);
  return { shown, replay: () => setShown(0), done: shown >= length };
}

function Phone({ shown }: { shown: number }) {
  return (
    <div className="phone" aria-label="Example conversation with Noor Hair Studio">
      <div className="phone-top">
        <strong>Noor Hair Studio</strong>
        <span><span className="dot open" aria-hidden="true" /> Open now</span>
      </div>
      <div className="phone-log">
        {script.slice(0, shown).map(({ line }, i) =>
          line.kind === "slip" ? (
            <div className="slip" key={i}>
              <span className="slip-title">Booked</span>
              <span>{line.service}</span>
              <strong>{line.when}</strong>
              <span className="slip-code">{line.code}</span>
            </div>
          ) : (
            <div key={i} className={`bubble ${line.kind}`}>{line.text}</div>
          ),
        )}
      </div>
    </div>
  );
}

export function Home() {
  const { shown, replay, done } = usePlayback(script.length);
  const steps = script.filter((s) => s.step);
  const reached = script.slice(0, shown).filter((s) => s.step).length;

  return (
    <div className="landing">
      <header className="land-nav">
        <a className="wordmark" href="/">Wakeel</a>
        <nav className="row">
          <a href="/owner">Owner sign in</a>
          <a className="button primary" href="/b/noor-hair">Try the demo</a>
        </nav>
      </header>

      <section className="hero">
        <div className="hero-copy">
          <h1>The front desk that answers every message.</h1>
          <p className="lede">
            Wakeel books, moves and cancels appointments for salons, clinics and studios. It chats like your best receptionist,
            and it can only do what your calendar allows.
          </p>
          <div className="row">
            <a className="button primary big" href="/b/noor-hair">Try the demo</a>
            <a className="button quiet big" href="/owner">See the owner dashboard</a>
          </div>
          <p className="muted small">The demo is a made-up salon in Toronto. Book, move or cancel anything; nobody gets charged.</p>
        </div>

        <div className="hero-demo">
          <Phone shown={shown} />
          <div className="ledger" aria-live="polite">
            <h2>Behind the scenes</h2>
            <ul>
              {steps.map((s, i) => (
                <li key={s.step} className={i < reached ? "done" : ""}>
                  <span className="tick" aria-hidden="true" />
                  {s.step}
                </li>
              ))}
            </ul>
            {done && <button className="quiet small" onClick={replay}>Play it again</button>}
          </div>
        </div>
      </section>

      <section className="promises">
        <h2>It helps your customers. You stay in charge.</h2>
        <div className="promise-list">
          <div>
            <h3>Only real open times</h3>
            <p>Hours, service lengths, breaks and notice periods are checked by the booking system, not left to the AI. Two people can't get the same slot.</p>
          </div>
          <div>
            <h3>Money waits for you</h3>
            <p>Refunds, late fees and deposits go to your approval list. Wakeel never gives money away or charges anyone on its own.</p>
          </div>
          <div>
            <h3>Cancellations get filled</h3>
            <p>When someone cancels, the next person on the waitlist gets an email with a link to take the slot.</p>
          </div>
          <div>
            <h3>Everything it did, written down</h3>
            <p>Every booking, change and refusal is logged with what was asked and what happened, so you can check any conversation.</p>
          </div>
        </div>
      </section>

      <section className="owner-peek">
        <div>
          <h2>Your morning, in one line</h2>
          <p>Open the dashboard and see today's appointments, what changed overnight and what needs your decision.</p>
          <a className="button quiet" href="/owner">See the owner dashboard</a>
        </div>
        <div className="summary peek" aria-hidden="true">
          <p>6 appointments on Tuesday, first at 09:00. In the last day: 3 new, 1 cancelled, 1 moved. One fee is waiting for your decision.</p>
          <div className="counts">
            <div><strong>6</strong><span>today</span></div>
            <div><strong>3</strong><span>new</span></div>
            <div><strong>1</strong><span>to decide</span></div>
          </div>
        </div>
      </section>

      <section className="closing">
        <h2>See it handle a real conversation.</h2>
        <p>Ask for a time, change your mind, ask for a refund. Try to trick it.</p>
        <a className="button gold big" href="/b/noor-hair">Try the demo</a>
      </section>

      <footer className="land-foot muted small">
        <span>Wakeel is open source.</span>
        <a href="https://github.com/Hero-Sphinx/Wakeel">Read the code on GitHub</a>
      </footer>
    </div>
  );
}
