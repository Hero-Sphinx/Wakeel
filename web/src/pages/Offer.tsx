import { useEffect, useState } from "react";
import { api } from "../api";

type OfferView = {
  status: "open" | "claimed" | "expired" | "taken";
  service: string;
  when: string;
  expiresAt: string;
  booking: { code: string; when: string; with: string } | null;
};

export function Offer({ slug, token }: { slug: string; token: string }) {
  const [offer, setOffer] = useState<OfferView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const base = `/api/offers/${encodeURIComponent(slug)}/${encodeURIComponent(token)}`;

  useEffect(() => {
    api<OfferView>(base).then((r) => (r.ok ? setOffer(r.data) : setError(r.error)));
  }, [base]);

  async function claim() {
    setBusy(true);
    setError(null);
    const r = await api<OfferView>(`${base}/claim`, { method: "POST" });
    setBusy(false);
    if (r.ok) setOffer(r.data);
    else setError(r.error);
  }

  const expires = offer ? new Date(offer.expiresAt).toLocaleString(undefined, { weekday: "short", hour: "2-digit", minute: "2-digit" }) : "";

  return (
    <main className="center">
      <div className="card stack">
        {!offer && !error && <p className="muted">Loading your offer…</p>}
        {offer?.status === "open" && (
          <>
            <h1>A slot opened up</h1>
            <p>
              <strong>{offer.service}</strong> on <strong>{offer.when}</strong>.
            </p>
            <p className="muted small">It's yours if you take it before {expires}. Until then, anyone can still book it.</p>
            <button className="primary" onClick={claim} disabled={busy}>{busy ? "Booking…" : "Book this slot"}</button>
          </>
        )}
        {offer?.status === "claimed" && offer.booking && (
          <>
            <h1>You're booked</h1>
            <p>{offer.service} with {offer.booking.with} on <strong>{offer.booking.when}</strong>.</p>
            <p>Booking code <span className="code">{offer.booking.code}</span>. A confirmation email is on its way.</p>
          </>
        )}
        {offer?.status === "expired" && (
          <>
            <h1>This offer has expired</h1>
            <p className="muted">The slot went to the next person waiting. You can still book another time in the chat.</p>
            <a href={`/b/${slug}`}>Open the chat</a>
          </>
        )}
        {offer?.status === "taken" && (
          <>
            <h1>Someone else booked it first</h1>
            <p className="muted">You're still on the waitlist, and we'll email you if another slot opens.</p>
          </>
        )}
        {error && <p className="error" role="alert">{error}</p>}
      </div>
    </main>
  );
}
