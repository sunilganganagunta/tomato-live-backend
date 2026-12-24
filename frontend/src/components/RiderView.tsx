import { FormEvent, useEffect, useState } from 'react';
import { ApiClientError, api } from '../lib/api';
import type { AuthSession, LocationUpdateResult, Order, RiderOffer } from '../types';

interface RiderViewProps {
  session: AuthSession;
}

export function RiderView({ session }: RiderViewProps) {
  const [lat, setLat] = useState('12.9716');
  const [lng, setLng] = useState('77.5946');
  const [autoPing, setAutoPing] = useState(false);
  const [lastLoc, setLastLoc] = useState<LocationUpdateResult | null>(null);
  const [offers, setOffers] = useState<RiderOffer[]>([]);
  const [assignedOrders, setAssignedOrders] = useState<Order[]>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const refreshRiderState = async () => {
    try {
      const [offersResp, assignedPage] = await Promise.all([
        api.getRiderOffers(session.actor_id, session.token),
        api.listOrders(session.token, 0, 25),
      ]);
      setOffers(offersResp.offers);
      setAssignedOrders(assignedPage.content);
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Failed to load rider state.');
    }
  };

  useEffect(() => {
    void refreshRiderState();
    const poll = window.setInterval(() => void refreshRiderState(), 3000);
    return () => window.clearInterval(poll);
  }, [session.token, session.actor_id]);

  const sendPing = async (nextLat: number, nextLng: number) => {
    try {
      const res = await api.updateRiderLocation(session.actor_id, nextLat, nextLng, session.token);
      setLastLoc(res);
      setError(null);
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Location ping failed.');
    }
  };

  useEffect(() => {
    if (!autoPing) return;
    const interval = window.setInterval(() => {
      const jitterLat = Number(lat) + 0.0002;
      const jitterLng = Number(lng) + 0.0002;
      setLat(jitterLat.toFixed(5));
      setLng(jitterLng.toFixed(5));
      void sendPing(jitterLat, jitterLng);
    }, 5000);
    return () => window.clearInterval(interval);
  }, [autoPing, lat, lng, session.actor_id, session.token]);

  const handleManualPing = async (e: FormEvent) => {
    e.preventDefault();
    await sendPing(Number(lat), Number(lng));
    setNotice('GPS coordinates stored in Redis GEO (online TTL refreshed for 60s).');
  };

  const handleAccept = async (offerId: string) => {
    setError(null);
    setNotice(null);
    try {
      const res = await api.acceptOffer(session.actor_id, offerId, session.token);
      setNotice(`Accepted offer for order #${res.order_id.slice(0, 8)}!`);
      await refreshRiderState();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Offer acceptance failed.');
      await refreshRiderState();
    }
  };

  const handleReject = async (offerId: string) => {
    setError(null);
    try {
      await api.rejectOffer(session.actor_id, offerId, session.token);
      setNotice('Offer rejected — dispatch worker will offer to next eligible rider.');
      await refreshRiderState();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Offer rejection failed.');
    }
  };

  const handleDeliveryStatus = async (orderId: string, status: 'PICKED_UP' | 'DELIVERED') => {
    setError(null);
    try {
      const updated = await api.updateOrderStatus(orderId, status, session.token);
      setNotice(`Order #${updated.id.slice(0, 8)} transitioned to ${updated.status}.`);
      await refreshRiderState();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Status update failed.');
    }
  };

  return (
    <div className="dashboard-grid">
      <section className="panel">
        <h2>GPS Location &amp; Online Presence</h2>
        <form className="stack" onSubmit={handleManualPing}>
          <div className="row-2">
            <label className="field">
              <span>Latitude</span>
              <input type="number" step="0.0001" required value={lat} onChange={(e) => setLat(e.target.value)} />
            </label>
            <label className="field">
              <span>Longitude</span>
              <input type="number" step="0.0001" required value={lng} onChange={(e) => setLng(e.target.value)} />
            </label>
          </div>
          <div className="action-row">
            <button type="submit" className="btn primary">Send Location Ping</button>
            <button
              type="button"
              className={autoPing ? 'btn danger' : 'btn'}
              onClick={() => setAutoPing((v) => !v)}
            >
              {autoPing ? 'Stop 5s Auto-Ping' : 'Start 5s Auto-Ping'}
            </button>
          </div>
        </form>
        {lastLoc && (
          <div className="telemetry-box">
            <strong>Status:</strong> {lastLoc.online ? 'ONLINE' : 'OFFLINE'} |{' '}
            <strong>Last Seen:</strong> {new Date(lastLoc.last_seen_at).toLocaleTimeString()}
          </div>
        )}
        {notice && <div className="alert success">{notice}</div>}
        {error && <div className="alert error">{error}</div>}
      </section>

      <section className="panel">
        <div className="panel-head">
          <h2>Available Delivery Offers (30s TTL)</h2>
          <button type="button" className="btn ghost" onClick={() => void refreshRiderState()}>
            Poll Offers
          </button>
        </div>

        <div className="stack">
          {offers.length === 0 && <p className="muted">No pending delivery offers. Stay online with recent GPS pings to receive dispatches.</p>}
          {offers.map((offer) => (
            <div key={offer.offer_id} className="order-card">
              <div className="summary-row">
                <strong>Order #{offer.order_id.slice(0, 8)}</strong>
                <span className="badge">
                  {offer.distance_km !== null ? `${offer.distance_km.toFixed(2)} km` : 'Nearby'}
                </span>
              </div>
              <div className="small-text muted">
                Expires at: {new Date(offer.expires_at).toLocaleTimeString()}
              </div>
              <div className="action-row">
                <button type="button" className="btn small primary" onClick={() => void handleAccept(offer.offer_id)}>
                  Accept Offer
                </button>
                <button type="button" className="btn small ghost" onClick={() => void handleReject(offer.offer_id)}>
                  Reject
                </button>
              </div>
            </div>
          ))}
        </div>
      </section>

      <section className="panel full-span">
        <h2>Assigned Deliveries</h2>
        <div className="stack">
          {assignedOrders.length === 0 && <p className="muted">No active or past assigned deliveries.</p>}
          {assignedOrders.map((order) => (
            <div key={order.id} className="order-card">
              <div className="summary-row">
                <strong>Order #{order.id.slice(0, 8)}</strong>
                <span className={`badge status-${order.status.toLowerCase()}`}>{order.status}</span>
              </div>
              <div className="small-text muted">
                Dropoff: {order.delivery_address || `${order.delivery_lat.toFixed(4)}, ${order.delivery_lng.toFixed(4)}`} | Total: ₹{order.total}
              </div>
              <div className="action-row">
                {order.status === 'READY' && (
                  <button
                    type="button"
                    className="btn small primary"
                    onClick={() => void handleDeliveryStatus(order.id, 'PICKED_UP')}
                  >
                    Mark PICKED_UP
                  </button>
                )}
                {order.status === 'PICKED_UP' && (
                  <button
                    type="button"
                    className="btn small primary"
                    onClick={() => void handleDeliveryStatus(order.id, 'DELIVERED')}
                  >
                    Mark DELIVERED
                  </button>
                )}
              </div>
            </div>
          ))}
        </div>
      </section>
    </div>
  );
}
