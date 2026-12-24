import { FormEvent, useEffect, useState } from 'react';
import { ApiClientError, api } from '../lib/api';
import type { AuthSession, MenuItem, Order } from '../types';

interface RestaurantViewProps {
  session: AuthSession;
}

export function RestaurantView({ session }: RestaurantViewProps) {
  const [orders, setOrders] = useState<Order[]>([]);
  const [menuItems, setMenuItems] = useState<MenuItem[]>([]);
  const [itemName, setItemName] = useState('');
  const [itemDesc, setItemDesc] = useState('');
  const [itemPrice, setItemPrice] = useState('250');
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);

  const loadData = async () => {
    try {
      const [ordersPage, menu] = await Promise.all([
        api.listOrders(session.token, 0, 50),
        api.listMenuManage(session.actor_id, session.token),
      ]);
      setOrders(ordersPage.content);
      setMenuItems(menu);
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Failed to load restaurant data.');
    }
  };

  useEffect(() => {
    void loadData();
    const timer = window.setInterval(() => void loadData(), 5000);
    return () => window.clearInterval(timer);
  }, [session.token, session.actor_id]);

  const handleTransition = async (orderId: string, status: 'ACCEPTED' | 'READY' | 'CANCELLED') => {
    setBusyId(orderId);
    setError(null);
    setNotice(null);
    try {
      const updated = await api.updateOrderStatus(
        orderId,
        status,
        session.token,
        status === 'CANCELLED' ? 'Cancelled by restaurant' : undefined
      );
      setNotice(
        status === 'READY'
          ? `Order #${updated.id.slice(0, 8)} marked READY — asynchronous dispatch job published to Redis Streams.`
          : `Order #${updated.id.slice(0, 8)} updated to ${updated.status}.`
      );
      await loadData();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Order status update failed.');
    } finally {
      setBusyId(null);
    }
  };

  const handleCreateItem = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setNotice(null);
    try {
      const created = await api.createMenuItem(
        session.actor_id,
        {
          name: itemName.trim(),
          description: itemDesc.trim(),
          price: Number(itemPrice),
          available: true,
        },
        session.token
      );
      setItemName('');
      setItemDesc('');
      setNotice(`Added menu item "${created.name}" at ₹${created.price}.`);
      await loadData();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Failed to add menu item.');
    }
  };

  const toggleAvailability = async (item: MenuItem) => {
    setError(null);
    try {
      await api.updateMenuItem(
        session.actor_id,
        item.id,
        {
          name: item.name,
          description: item.description,
          price: item.price,
          available: !item.available,
        },
        session.token
      );
      await loadData();
    } catch (err) {
      setError(err instanceof ApiClientError ? `${err.code}: ${err.message}` : 'Failed to update menu item.');
    }
  };

  return (
    <div className="dashboard-grid">
      <section className="panel">
        <div className="panel-head">
          <h2>Incoming &amp; Active Orders</h2>
          <button type="button" className="btn ghost" onClick={() => void loadData()}>
            Refresh
          </button>
        </div>

        {notice && <div className="alert success">{notice}</div>}
        {error && <div className="alert error">{error}</div>}

        <div className="stack">
          {orders.length === 0 && <p className="muted">No orders assigned to your restaurant yet.</p>}
          {orders.map((order) => (
            <div key={order.id} className="order-card">
              <div className="summary-row">
                <strong>Order #{order.id.slice(0, 8)}</strong>
                <span className={`badge status-${order.status.toLowerCase()}`}>{order.status}</span>
              </div>
              <div className="summary-row small-text muted">
                <span>Payment: {order.payment_status}</span>
                <strong>₹{order.total}</strong>
              </div>
              <div className="small-text muted">
                Items: {order.items.map((i) => `${i.name} x${i.quantity}`).join(', ')}
              </div>
              <div className="action-row">
                {order.status === 'PLACED' && (
                  <button
                    type="button"
                    className="btn small primary"
                    disabled={busyId === order.id || order.payment_status !== 'PAID'}
                    title={order.payment_status !== 'PAID' ? 'Payment must be PAID before accepting' : ''}
                    onClick={() => void handleTransition(order.id, 'ACCEPTED')}
                  >
                    {order.payment_status === 'PAID' ? 'Accept Order' : 'Awaiting Payment'}
                  </button>
                )}
                {order.status === 'ACCEPTED' && (
                  <button
                    type="button"
                    className="btn small primary"
                    disabled={busyId === order.id}
                    onClick={() => void handleTransition(order.id, 'READY')}
                  >
                    Mark READY (Dispatch)
                  </button>
                )}
                {(order.status === 'PLACED' || order.status === 'ACCEPTED') && (
                  <button
                    type="button"
                    className="btn small danger"
                    disabled={busyId === order.id}
                    onClick={() => void handleTransition(order.id, 'CANCELLED')}
                  >
                    Cancel
                  </button>
                )}
              </div>
            </div>
          ))}
        </div>
      </section>

      <section className="panel">
        <h2>Menu Management</h2>
        <form className="stack" onSubmit={handleCreateItem}>
          <label className="field">
            <span>Item Name</span>
            <input required value={itemName} onChange={(e) => setItemName(e.target.value)} placeholder="Paneer Tikka Bowl" />
          </label>
          <label className="field">
            <span>Description</span>
            <input value={itemDesc} onChange={(e) => setItemDesc(e.target.value)} placeholder="Freshly grilled with mint chutney" />
          </label>
          <label className="field">
            <span>Price (₹)</span>
            <input type="number" step="0.01" min="0.01" required value={itemPrice} onChange={(e) => setItemPrice(e.target.value)} />
          </label>
          <button type="submit" className="btn primary">Add Menu Item</button>
        </form>

        <div className="menu-list">
          {menuItems.map((item) => (
            <div key={item.id} className="menu-row">
              <div>
                <strong>{item.name}</strong>
                <div className="small-text muted">₹{item.price.toFixed(2)}</div>
              </div>
              <button
                type="button"
                className={item.available ? 'btn small' : 'btn small ghost'}
                onClick={() => void toggleAvailability(item)}
              >
                {item.available ? 'Available (Disable)' : 'Unavailable (Enable)'}
              </button>
            </div>
          ))}
        </div>
      </section>
    </div>
  );
}
