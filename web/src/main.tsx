import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import "@fontsource-variable/bricolage-grotesque";
import "./styles.css";
import { Chat } from "./pages/Chat";
import { Offer } from "./pages/Offer";
import { Owner } from "./pages/Owner";
import { Home } from "./pages/Home";

function App() {
  const parts = window.location.pathname.split("/").filter(Boolean);
  if (parts[0] === "b" && parts[1]) return <Chat slug={parts[1]} />;
  if (parts[0] === "offer" && parts[1] && parts[2]) return <Offer slug={parts[1]} token={parts[2]} />;
  if (parts[0] === "owner") return <Owner />;
  return <Home />;
}

// The hosted server sleeps when idle: start waking it the moment any page opens, before the first real call.
void fetch("/health", { method: "HEAD" }).catch(() => undefined);

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
