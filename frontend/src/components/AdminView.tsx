import { useEffect, useState } from 'react';
import { ApiClientError, api } from '../lib/api';
import type { AuthSession, OpsMetrics, OpsRider, Order, Restaurant } from '../types';

interface AdminViewProps {
  session: AuthSession;
}

export function AdminView({ session }: AdminViewProps) {
  const [metrics, setMetrics] = useState<OpsMetrics | null>(null);
  const [orders, setOrders] = useState<Order[]>([]);
  const [riders, setRiders] = useState<OpsRider[]>([]);
  const [restaurants, setRestaurants] = useState<Restaurant[]>([]);
  const [error, setError] = useState<string | null>(null);

  const loadAll = async () => {
    try {
      const [m, o, r, rest] = await Promise.all([
        api.getOpsMetrics(session.token),
        api.listOrders(session.token, 0, 50),
        api.getOpsRiders(session.token),
        api.listRestaurants(),
      ]);
      setMetrics(m);
      setOrders(o.content);
      setRiders(r);
      setRestaurants(rest);
      setError(null);
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Failed to load admin metrics.');
    }
  };

  useEffect(() => {
    void loadAll();
    const timer = window.setInterval(() => void loadAll(), 5000);
    return () => window.clearInterval(timer);
  }, [session.token]);

  const adminCancel = async (orderId: string) => {
    try {
      await api.updateOrderStatus(orderId, 'CANCELLED', session.token, 'Cancelled by admin');
      await loadAll();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Cancel failed.');
    }
  };

  return (
    <div className="dashboard-grid">
      <section className="panel full-span">
        <div className="panel-head">
          <h2>Operations &amp; Dispatch Monitor</h2>
          <button type="button" className="btn ghost" onClick={() => void loadAll()}>
            Refresh
          </button>
        </div>

        {error && <div className="alert error">{error}</div>}

        {metrics && (
          <div className="kpi-row">
            <div className="kpi">
              <span>Active Orders</span>
              <strong>{metrics.active_orders}</strong>
            </div>
            <div className="kpi">
              <span>Ready Queue</span>
              <strong>{metrics.ready_orders}</strong>
            </div>
            <div className="kpi">
              <span>Available Online Riders</span>
              <strong>{metrics.available_online_riders}</strong>
            </div>
            <div className="kpi">
              <span>Demand Ratio / Surge</span>
              <strong>
                {metrics.demand_to_rider_ratio} ({metrics.surge_active ? 'SURGE' : 'NORMAL'})
              </strong>
            </div>
          </div>
        )}
      </section>

      <section className="panel">
        <h2>Orders ({orders.length})</h2>
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Order</th>
                <th>Status</th>
                <th>Payment</th>
                <th>Total</th>
                <th>Action</th>
              </tr>
            </thead>
            <tbody>
              {orders.map((o) => (
                <tr key={o.id}>
                  <td><code>{o.id.slice(0, 8)}</code></td>
                  <td>{o.status}</td>
                  <td>{o.payment_status}</td>
                  <td>₹{o.total}</td>
                  <td>
                    {o.status !== 'DELIVERED' && o.status !== 'CANCELLED' && (
                      <button type="button" className="btn small danger" onClick={() => void adminCancel(o.id)}>
                        Cancel
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      <section className="panel">
        <h2>Riders ({riders.length}) &amp; Restaurants ({restaurants.length})</h2>
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Rider</th>
                <th>State</th>
                <th>Capacity</th>
                <th>Coords</th>
              </tr>
            </thead>
            <tbody>
              {riders.map((r) => (
                <tr key={r.id}>
                  <td>{r.name}</td>
                  <td>{r.online ? 'ONLINE' : 'OFFLINE'}</td>
                  <td>
                    {r.active_order_count}/{r.capacity}
                  </td>
                  <td>
                    {r.current_lat !== null && r.current_lng !== null
                      ? `${r.current_lat.toFixed(3)}, ${r.current_lng.toFixed(3)}`
                      : 'N/A'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  );
}
