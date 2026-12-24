import { FormEvent, useState } from 'react';
import { ApiClientError, api } from '../lib/api';
import type { AuthSession, RoleName } from '../types';

interface AuthPanelProps {
  onAuthenticated: (session: AuthSession) => void;
}

export function AuthPanel({ onAuthenticated }: AuthPanelProps) {
  const [mode, setMode] = useState<'login' | 'register'>('login');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [name, setName] = useState('');
  const [role, setRole] = useState<Exclude<RoleName, 'ADMIN'>>('CUSTOMER');
  const [phone, setPhone] = useState('');
  const [address, setAddress] = useState('Indiranagar, Bengaluru');
  const [lat, setLat] = useState('12.9716');
  const [lng, setLng] = useState('77.5946');
  const [capacity, setCapacity] = useState('2');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      const session =
        mode === 'login'
          ? await api.login(email.trim(), password)
          : await api.register({
              email: email.trim(),
              password,
              name: name.trim(),
              role,
              phone: phone.trim() || undefined,
              address: role === 'RESTAURANT' ? address.trim() : undefined,
              lat: role === 'RESTAURANT' || role === 'CUSTOMER' ? Number(lat) : undefined,
              lng: role === 'RESTAURANT' || role === 'CUSTOMER' ? Number(lng) : undefined,
              capacity: role === 'RIDER' ? Number(capacity) : undefined,
            });
      onAuthenticated(session);
    } catch (err) {
      if (err instanceof ApiClientError) {
        setError(`${err.code}: ${err.message}`);
      } else {
        setError(err instanceof Error ? err.message : 'Authentication failed.');
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="auth-card">
      <div className="tab-switch">
        <button
          type="button"
          className={mode === 'login' ? 'tab active' : 'tab'}
          onClick={() => {
            setMode('login');
            setError(null);
          }}
        >
          Sign In
        </button>
        <button
          type="button"
          className={mode === 'register' ? 'tab active' : 'tab'}
          onClick={() => {
            setMode('register');
            setError(null);
          }}
        >
          Create Account
        </button>
      </div>

      <form className="stack" onSubmit={handleSubmit}>
        {mode === 'register' && (
          <>
            <label className="field">
              <span>Account Role</span>
              <select
                value={role}
                onChange={(e) => setRole(e.target.value as Exclude<RoleName, 'ADMIN'>)}
              >
                <option value="CUSTOMER">Customer — Order &amp; Track Live</option>
                <option value="RESTAURANT">Restaurant — Manage Menu &amp; Kitchen</option>
                <option value="RIDER">Rider — Receive Offers &amp; Deliver</option>
              </select>
              <small className="muted">Admin accounts are provisioned server-side only.</small>
            </label>

            <label className="field">
              <span>Full / Business Name</span>
              <input
                type="text"
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
                placeholder={role === 'RESTAURANT' ? 'Spice Garden Kitchen' : 'Aarav Sharma'}
              />
            </label>
          </>
        )}

        <label className="field">
          <span>Email</span>
          <input
            type="email"
            required
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            placeholder="user@tomatolive.dev"
          />
        </label>

        <label className="field">
          <span>Password</span>
          <input
            type="password"
            required
            minLength={6}
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            placeholder="Minimum 6 characters"
          />
        </label>

        {mode === 'register' && (
          <>
            <label className="field">
              <span>Phone (optional)</span>
              <input
                type="tel"
                value={phone}
                onChange={(e) => setPhone(e.target.value)}
                placeholder="+91 98765 43210"
              />
            </label>

            {role === 'RESTAURANT' && (
              <label className="field">
                <span>Restaurant Address</span>
                <input
                  type="text"
                  required
                  value={address}
                  onChange={(e) => setAddress(e.target.value)}
                />
              </label>
            )}

            {(role === 'RESTAURANT' || role === 'CUSTOMER') && (
              <div className="row-2">
                <label className="field">
                  <span>Latitude</span>
                  <input
                    type="number"
                    step="0.0001"
                    required={role === 'RESTAURANT'}
                    value={lat}
                    onChange={(e) => setLat(e.target.value)}
                  />
                </label>
                <label className="field">
                  <span>Longitude</span>
                  <input
                    type="number"
                    step="0.0001"
                    required={role === 'RESTAURANT'}
                    value={lng}
                    onChange={(e) => setLng(e.target.value)}
                  />
                </label>
              </div>
            )}

            {role === 'RIDER' && (
              <label className="field">
                <span>Concurrent Order Capacity (1–10)</span>
                <input
                  type="number"
                  min={1}
                  max={10}
                  required
                  value={capacity}
                  onChange={(e) => setCapacity(e.target.value)}
                />
              </label>
            )}
          </>
        )}

        {error && <div className="alert error">{error}</div>}

        <button className="btn primary" type="submit" disabled={busy}>
          {busy ? 'Submitting...' : mode === 'login' ? 'Sign In' : `Register as ${role}`}
        </button>
      </form>
    </section>
  );
}
