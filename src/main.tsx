import React from "react";
import ReactDOM from "react-dom/client";
import { api } from "./api";
import { setLanguage, tx } from "./i18n";
import "./index.css";

interface ErrorBoundaryState {
  hasError: boolean;
  message: string;
}

class AppErrorBoundary extends React.Component<
  { children: React.ReactNode },
  ErrorBoundaryState
> {
  state: ErrorBoundaryState = { hasError: false, message: "" };

  static getDerivedStateFromError(error: unknown): ErrorBoundaryState {
    return {
      hasError: true,
      message: error instanceof Error ? error.message : String(error),
    };
  }

  render() {
    if (this.state.hasError) {
      return (
        <div className="h-screen w-screen bg-slate-950 text-slate-100 flex flex-col items-center justify-center p-6 text-center gap-4">
          <h1 className="text-lg font-bold text-cyan-300">{tx("TKPlay · Ciel Recovery", "TKPlay · Ciel Kurtarma")}</h1>
          <p className="text-xs text-slate-400 max-w-md">{this.state.message}</p>
          <button
            type="button"
            onClick={() => window.location.reload()}
            className="px-4 py-2 rounded-xl bg-cyan-500 text-slate-950 font-semibold text-xs cursor-pointer"
          >
            {tx("Reload", "Arayüzü Yenile")}
          </button>
        </div>
      );
    }
    return this.props.children;
  }
}

async function start() {
  setLanguage(await api.getLanguage().catch(() => "en"));
  // Loaded after the language is known: some screen texts are built while the module loads.
  const { default: App } = await import("./App");
  ReactDOM.createRoot(document.getElementById("root") as HTMLElement).render(
    <React.StrictMode>
      <AppErrorBoundary>
        <App />
      </AppErrorBoundary>
    </React.StrictMode>
  );
}

void start();
