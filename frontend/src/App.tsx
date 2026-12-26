import { useEffect, useState } from 'react';
import { api, getApiBaseUrl } from './lib/api';
import { AdminView } from './components/AdminView';
import { AuthPanel } from './components/AuthPanel';
import { CustomerView } from './components/CustomerView';
import { RestaurantView } from './components/RestaurantView';
import { RiderView } from './components/RiderView';
import type { AuthSession } from './types';

const SESSION_STORAGE_KEY = 'tomatolive_session';

export function App() {
  const [session, setSession] = useState<AuthSession | null>(() => {
    try {
      const raw = window.localStorage.getItem(SESSION_STORAGE_KEY);
      return raw ? (JSON.parse(raw) as AuthSession) : null;
    } catch {
      return null;
    }
  });
  const apiBaseUrl = getApiBaseUrl();
  const [backendStatus, setBackendStatus] = useState<'checking' | 'UP' | 'DOWN' | 'UNCONFIGURED'>(() =>
    apiBaseUrl ? 'checking' : 'UNCONFIGURED'
  );

  useEffect(() => {
    if (!apiBaseUrl) {
      setBackendStatus('UNCONFIGURED');
      return;
    }
    void api
      .getHealth()
      .then((h) => setBackendStatus(h.status === 'UP' ? 'UP' : 'DOWN'))
      .catch(() => setBackendStatus('DOWN'));
  }, [apiBaseUrl]);

  const handleAuthenticated = (next: AuthSession) => {
    setSession(next);
    window.localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(next));
  };

  const handleLogout = () => {
    setSession(null);
    window.localStorage.removeItem(SESSION_STORAGE_KEY);
  };

  return (
    <div className="app-shell">
      <header className="topbar">
        <div className="brand">
          <span className="brand-dot" aria-hidden="true" />
          <div>
            <h1>Tomato Live</h1>
            <p className="subtitle">
              Real-Time Dispatch, SSE Tracking &amp; Grounded Support
            </p>
          </div>
        </div>

        <div className="topbar-meta">
          <span className={`badge health-${backendStatus.toLowerCase()}`}>
            {backendStatus === 'UNCONFIGURED'
              ? 'Backend: Not Configured (Pending Cloud Deploy)'
              : `API (${apiBaseUrl}): ${backendStatus}`}
          </span>
          {session && (
            <>
              <span className="badge role-badge">
                {session.role} · {session.email}
              </span>
              <button type="button" className="btn ghost" onClick={handleLogout}>
                Sign Out
              </button>
            </>
          )}
        </div>
      </header>

      <main className="main-content">
        {backendStatus === 'UNCONFIGURED' && (
          <div className="alert warn" style={{ marginBottom: '1rem' }}>
            <strong>Backend Pending Deployment:</strong> Set <code>VITE_API_BASE_URL</code> in Vercel to the
            live HTTPS Render backend URL once deployed. No localhost calls or mocked responses are used in
            production.
          </div>
        )}
        {backendStatus === 'DOWN' && (
          <div className="alert error" style={{ marginBottom: '1rem' }}>
            <strong>Backend Unreachable:</strong> Health check to <code>{apiBaseUrl}</code> failed. Verify the
            backend service is running and allows this frontend origin in <code>CORS_ALLOWED_ORIGINS</code>.
          </div>
        )}
        {!session ? (
          <div className="landing">
            <div className="hero">
              <h2>Event-Driven Dispatch Meets Live Customer Telemetry</h2>
              <p>
                Built on Spring Boot 3, Java 25, PostgreSQL + PostGIS, Redis GEO, and Redis Streams.
                Register as a customer, restaurant, or rider—or sign in with an admin account—to
                exercise the live backend directly.
              </p>
              <div className="pill-row">
                <span>Idempotent Orders</span>
                <span>Atomic Capacity Locks</span>
                <span>30s Offer Expiry</span>
                <span>Live SSE + ETA</span>
                <span>HMAC Webhooks</span>
              </div>
            </div>
            <AuthPanel onAuthenticated={handleAuthenticated} />
          </div>
        ) : (
          <>
            {session.role === 'CUSTOMER' && <CustomerView session={session} />}
            {session.role === 'RESTAURANT' && <RestaurantView session={session} />}
            {session.role === 'RIDER' && <RiderView session={session} />}
            {session.role === 'ADMIN' && <AdminView session={session} />}
          </>
        )}
      </main>
    </div>
  );
}

export default App;
