export function Home() {
  return (
    <main className="page stack">
      <h1>Wakeel</h1>
      <p>
        An AI front desk for appointment businesses. Customers chat to book, move or cancel. The agent works only through the
        business's own scheduling services, so it can't double-book, see another business's clients, or give away refunds.
      </p>
      <div className="list">
        <div className="item">
          <div className="head">
            <h3>Try the demo chat</h3>
            <a href="/b/noor-hair">Noor Hair Studio</a>
          </div>
          <p className="muted small">A made-up salon in Toronto, with two stylists and a Friday break for Jumu'ah.</p>
        </div>
        <div className="item">
          <div className="head">
            <h3>Owner dashboard</h3>
            <a href="/owner">Sign in</a>
          </div>
          <p className="muted small">Today's summary, bookings, decisions waiting on the owner, the waitlist and everything the agent did.</p>
        </div>
      </div>
    </main>
  );
}
