import { useEffect, useState } from 'react';
import { ApiClientError, api, getApiBaseUrl } from '../lib/api';
import { subscribeOrderTrackingStream } from '../lib/sse';
import type {
  AuthSession,
  MenuItem,
  Order,
  Restaurant,
  SupportAskResponse,
  TrackingInitialState,
} from '../types';

interface CustomerViewProps {
  session: AuthSession;
}

interface CartLine {
  item: MenuItem;
  quantity: number;
}

interface LiveTrackingState {
  connection: 'idle' | 'connecting' | 'connected' | 'reconnecting' | 'closed';
  status: string;
  etaMinutes: number | null;
  riderId: string | null;
  riderLat: number | null;
  riderLng: number | null;
  lastUpdate: string | null;
  logs: string[];
}

export function CustomerView({ session }: CustomerViewProps) {
  const [restaurants, setRestaurants] = useState<Restaurant[]>([]);
  const [selectedRestaurant, setSelectedRestaurant] = useState<Restaurant | null>(null);
  const [menu, setMenu] = useState<MenuItem[]>([]);
  const [cart, setCart] = useState<Record<string, CartLine>>({});
  const [deliveryAddress, setDeliveryAddress] = useState('100 Feet Rd, Indiranagar, Bengaluru');
  const [deliveryLat, setDeliveryLat] = useState('12.9760');
  const [deliveryLng, setDeliveryLng] = useState('77.6010');

  const [orders, setOrders] = useState<Order[]>([]);
  const [activeOrder, setActiveOrder] = useState<Order | null>(null);
  const [tracking, setTracking] = useState<LiveTrackingState>({
    connection: 'idle',
    status: '',
    etaMinutes: null,
    riderId: null,
    riderLat: null,
    riderLng: null,
    lastUpdate: null,
    logs: [],
  });

  const [supportQuestion, setSupportQuestion] = useState('Where is my order and why might it be late?');
  const [supportReply, setSupportReply] = useState<SupportAskResponse | null>(null);
  const [supportBusy, setSupportBusy] = useState(false);

  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const refreshOrders = async () => {
    try {
      const page = await api.listOrders(session.token, 0, 25);
      setOrders(page.content);
      if (activeOrder) {
        const updated = page.content.find((o) => o.id === activeOrder.id);
        if (updated) setActiveOrder(updated);
      } else if (page.content.length > 0) {
        setActiveOrder(page.content[0]);
      }
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : 'Failed to load orders.');
    }
  };

  useEffect(() => {
    void (async () => {
      try {
        const list = await api.listRestaurants();
        setRestaurants(list);
        if (list.length > 0) {
          setSelectedRestaurant(list[0]);
        }
      } catch (err) {
        setError(err instanceof ApiClientError ? err.message : 'Failed to load restaurants.');
      }
    })();
    void refreshOrders();
  }, [session.token]);

  useEffect(() => {
    if (!selectedRestaurant) {
      setMenu([]);
      return;
    }
    setCart({});
    void (async () => {
      try {
        const items = await api.listMenu(selectedRestaurant.id);
        setMenu(items);
      } catch (err) {
        setError(err instanceof ApiClientError ? err.message : 'Failed to load menu.');
      }
    })();
  }, [selectedRestaurant?.id]);

  // Live SSE tracking subscription for the selected activeOrder
  useEffect(() => {
    const baseUrl = getApiBaseUrl();
    if (!activeOrder || !baseUrl) return;
    const orderId = activeOrder.id;
    setTracking({
      connection: 'connecting',
      status: activeOrder.status,
      etaMinutes: null,
      riderId: activeOrder.assigned_rider_id,
      riderLat: null,
      riderLng: null,
      lastUpdate: null,
      logs: [`Subscribed to /api/orders/${orderId}/track`],
    });

    const sub = subscribeOrderTrackingStream(
      `${baseUrl}/api/orders/${orderId}/track`,
      session.token,
      (evt) => {
        try {
          const payload = JSON.parse(evt.data) as Record<string, unknown>;
          setTracking((prev) => {
            const next = { ...prev };
            if (evt.event === 'initial_state') {
              const init = payload as unknown as TrackingInitialState;
              next.status = init.status;
              next.etaMinutes = init.eta_minutes;
              next.riderId = init.rider_id;
              if (init.rider_location) {
                next.riderLat = init.rider_location.lat;
                next.riderLng = init.rider_location.lng;
              }
              next.lastUpdate = init.timestamp;
            } else if (evt.event === 'order_status') {
              if (typeof payload.status === 'string') next.status = payload.status;
              if (typeof payload.timestamp === 'string') next.lastUpdate = payload.timestamp;
              void refreshOrders();
            } else if (evt.event === 'rider_location') {
              if (typeof payload.lat === 'number') next.riderLat = payload.lat;
              if (typeof payload.lng === 'number') next.riderLng = payload.lng;
              if (typeof payload.timestamp === 'string') next.lastUpdate = payload.timestamp;
            } else if (evt.event === 'eta_update') {
              if (typeof payload.eta_minutes === 'number') next.etaMinutes = payload.eta_minutes;
              if (typeof payload.timestamp === 'string') next.lastUpdate = payload.timestamp;
            }
            next.logs = [`[${evt.event}] ${evt.data}`, ...prev.logs].slice(0, 12);
            return next;
          });
        } catch {
          // Ignore malformed event payloads
        }
      },
      (connection) => {
        setTracking((prev) => ({ ...prev, connection }));
      }
    );

    return () => sub.close();
  }, [activeOrder?.id, session.token]);

  const addToCart = (item: MenuItem, delta: number) => {
    setCart((prev) => {
      const existing = prev[item.id];
      const nextQty = (existing?.quantity ?? 0) + delta;
      if (nextQty <= 0) {
        const copy = { ...prev };
        delete copy[item.id];
        return copy;
      }
      return { ...prev, [item.id]: { item, quantity: Math.min(100, nextQty) } };
    });
  };

  const cartLines = Object.values(cart);
  const cartSubtotal = cartLines.reduce((acc, line) => acc + line.item.price * line.quantity, 0);

  const placeOrder = async () => {
    if (!selectedRestaurant || cartLines.length === 0) return;
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const idemKey = `ui-${crypto.randomUUID()}`;
      const order = await api.createOrder(
        {
          restaurant_id: selectedRestaurant.id,
          items: cartLines.map((line) => ({ menu_item_id: line.item.id, quantity: line.quantity })),
          delivery_lat: Number(deliveryLat),
          delivery_lng: Number(deliveryLng),
          delivery_address: deliveryAddress.trim(),
        },
        idemKey,
        session.token
      );
      setCart({});
      setActiveOrder(order);
      setNotice(
        `Order ${order.id.slice(0, 8)} placed (total: ₹${order.total}). Complete signed payment webhook to unlock restaurant acceptance.`
      );
      await refreshOrders();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Failed to create order.');
    } finally {
      setBusy(false);
    }
  };

  const cancelOrder = async (orderId: string) => {
    setError(null);
    try {
      const updated = await api.updateOrderStatus(orderId, 'CANCELLED', session.token, 'Cancelled by customer');
      setActiveOrder(updated);
      await refreshOrders();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Unable to cancel order.');
    }
  };

  const askSupport = async () => {
    if (!activeOrder || !supportQuestion.trim()) return;
    setSupportBusy(true);
    setError(null);
    try {
      const reply = await api.askSupport(activeOrder.id, supportQuestion.trim(), session.token);
      setSupportReply(reply);
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'AI Support failed.');
    } finally {
      setSupportBusy(false);
    }
  };

  return (
    <div className="dashboard-grid">
      <section className="panel">
        <div className="panel-head">
          <h2>1. Browse Restaurants &amp; Menu</h2>
          <button className="btn ghost" type="button" onClick={() => void api.listRestaurants().then(setRestaurants)}>
            Refresh
          </button>
        </div>

        <div className="chip-row">
          {restaurants.length === 0 && <p className="muted">No open restaurants registered yet.</p>}
          {restaurants.map((r) => (
            <button
              key={r.id}
              type="button"
              className={selectedRestaurant?.id === r.id ? 'rest-chip active' : 'rest-chip'}
              onClick={() => setSelectedRestaurant(r)}
            >
              <strong>{r.name}</strong>
              <span>{r.address || `${r.lat.toFixed(3)}, ${r.lng.toFixed(3)}`}</span>
            </button>
          ))}
        </div>

        {selectedRestaurant && (
          <div className="menu-list">
            {menu.length === 0 && (
              <p className="muted">This restaurant has no available menu items yet.</p>
            )}
            {menu.map((item) => {
              const qty = cart[item.id]?.quantity ?? 0;
              return (
                <div key={item.id} className="menu-row">
                  <div>
                    <strong>{item.name}</strong>
                    {item.description && <p className="muted">{item.description}</p>}
                    <span className="price">₹{item.price.toFixed(2)}</span>
                  </div>
                  <div className="qty-controls">
                    <button type="button" className="btn small" onClick={() => addToCart(item, -1)} disabled={qty === 0}>
                      -
                    </button>
                    <span>{qty}</span>
                    <button type="button" className="btn small primary" onClick={() => addToCart(item, 1)}>
                      +
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      <section className="panel">
        <h2>2. Checkout &amp; Cart</h2>
        {cartLines.length === 0 ? (
          <p className="muted">Add items from a restaurant menu to calculate authoritative server pricing at checkout.</p>
        ) : (
          <div className="stack">
            {cartLines.map((line) => (
              <div key={line.item.id} className="summary-row">
                <span>
                  {line.item.name} x {line.quantity}
                </span>
                <strong>₹{(line.item.price * line.quantity).toFixed(2)}</strong>
              </div>
            ))}
            <div className="summary-row total">
              <span>Estimated Subtotal (verified server-side)</span>
              <strong>₹{cartSubtotal.toFixed(2)}</strong>
            </div>

            <label className="field">
              <span>Delivery Address</span>
              <input value={deliveryAddress} onChange={(e) => setDeliveryAddress(e.target.value)} />
            </label>
            <div className="row-2">
              <label className="field">
                <span>Delivery Lat</span>
                <input type="number" step="0.0001" value={deliveryLat} onChange={(e) => setDeliveryLat(e.target.value)} />
              </label>
              <label className="field">
                <span>Delivery Lng</span>
                <input type="number" step="0.0001" value={deliveryLng} onChange={(e) => setDeliveryLng(e.target.value)} />
              </label>
            </div>
            <button type="button" className="btn primary" disabled={busy} onClick={() => void placeOrder()}>
              {busy ? 'Placing Order...' : 'Place Idempotent Order'}
            </button>
          </div>
        )}

        {notice && <div className="alert success">{notice}</div>}
        {error && <div className="alert error">{error}</div>}
      </section>

      <section className="panel">
        <div className="panel-head">
          <h2>3. Order History</h2>
          <button className="btn ghost" type="button" onClick={() => void refreshOrders()}>
            Sync Orders
          </button>
        </div>

        <div className="order-list">
          {orders.length === 0 && <p className="muted">No orders yet.</p>}
          {orders.map((o) => (
            <div
              key={o.id}
              className={activeOrder?.id === o.id ? 'order-card active' : 'order-card'}
              onClick={() => setActiveOrder(o)}
              role="button"
              tabIndex={0}
              onKeyDown={(e) => e.key === 'Enter' && setActiveOrder(o)}
            >
              <div className="summary-row">
                <strong>#{o.id.slice(0, 8)}</strong>
                <span className={`badge status-${o.status.toLowerCase()}`}>{o.status}</span>
              </div>
              <div className="summary-row muted small-text">
                <span>Payment: {o.payment_status}</span>
                <strong>₹{o.total}</strong>
              </div>
            </div>
          ))}
        </div>
      </section>

      <section className="panel">
        <div className="panel-head">
          <h2>4. Live SSE Tracking &amp; AI Support</h2>
          {activeOrder && <span className={`badge sse-${tracking.connection}`}>SSE: {tracking.connection}</span>}
        </div>

        {!activeOrder ? (
          <p className="muted">Select or place an order to inspect live SSE telemetry, ETA, and AI support.</p>
        ) : (
          <div className="stack">
            <div className="kpi-row">
              <div className="kpi">
                <span>Order Status</span>
                <strong>{tracking.status || activeOrder.status}</strong>
              </div>
              <div className="kpi">
                <span>Payment</span>
                <strong>{activeOrder.payment_status}</strong>
              </div>
              <div className="kpi">
                <span>Live ETA</span>
                <strong>{tracking.etaMinutes !== null ? `${tracking.etaMinutes} min` : 'Pending rider'}</strong>
              </div>
            </div>

            <div className="telemetry-box">
              <div>
                <strong>Assigned Rider:</strong> {tracking.riderId ?? activeOrder.assigned_rider_id ?? 'Not assigned yet'}
              </div>
              <div>
                <strong>Live Coordinates:</strong>{' '}
                {tracking.riderLat !== null && tracking.riderLng !== null
                  ? `${tracking.riderLat.toFixed(5)}, ${tracking.riderLng.toFixed(5)}`
                  : 'Waiting for rider GPS ping'}
              </div>
              <div>
                <strong>Dropoff Coordinates:</strong> {activeOrder.delivery_lat.toFixed(4)}, {activeOrder.delivery_lng.toFixed(4)}
              </div>
            </div>

            {(activeOrder.status === 'PLACED' || activeOrder.status === 'ACCEPTED') && (
              <button type="button" className="btn danger" onClick={() => void cancelOrder(activeOrder.id)}>
                Cancel Order
              </button>
            )}

            <div className="sse-feed">
              <strong>Live Event Stream</strong>
              {tracking.logs.map((line, i) => (
                <code key={i}>{line}</code>
              ))}
            </div>

            <div className="support-box">
              <h3>AI Order Support (Grounded)</h3>
              <div className="row-inline">
                <input
                  value={supportQuestion}
                  onChange={(e) => setSupportQuestion(e.target.value)}
                  placeholder="Where is my order? Why is it delayed?"
                />
                <button type="button" className="btn primary" disabled={supportBusy} onClick={() => void askSupport()}>
                  {supportBusy ? 'Asking...' : 'Ask'}
                </button>
              </div>
              {supportReply && (
                <div className="support-reply">
                  <div className="summary-row small-text">
                    <span className="badge">{supportReply.source}</span>
                    {supportReply.delay_classification && (
                      <span className="badge">{supportReply.delay_classification.category}</span>
                    )}
                  </div>
                  <p>{supportReply.answer}</p>
                  <small className="muted">Tools called: {supportReply.tools_called.join(', ')}</small>
                </div>
              )}
            </div>
          </div>
        )}
      </section>
    </div>
  );
}
