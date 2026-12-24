import type {
  AuthSession,
  LocationUpdateResult,
  MenuItem,
  OfferActionResult,
  OpsMetrics,
  OpsRider,
  Order,
  OrderStatus,
  PageResponse,
  Restaurant,
  RiderOffer,
  RoleName,
  SupportAskResponse,
} from '../types';

const DEFAULT_DEV_API_BASE = 'http://localhost:8080';

export function resolveApiBaseUrl(configured: string | undefined, isDev: boolean): string | null {
  const trimmed = configured?.trim().replace(/\/+$/, '') ?? '';
  if (!trimmed) {
    return isDev ? DEFAULT_DEV_API_BASE : null;
  }
  if (!isDev) {
    try {
      const parsed = new URL(trimmed);
      const host = parsed.hostname.toLowerCase();
      if (
        host === 'localhost' ||
        host === '127.0.0.1' ||
        host === '0.0.0.0' ||
        host.endsWith('.invalid')
      ) {
        return null;
      }
    } catch {
      return null;
    }
  }
  return trimmed;
}

export function getApiBaseUrl(): string | null {
  return resolveApiBaseUrl(import.meta.env.VITE_API_BASE_URL as string | undefined, import.meta.env.DEV);
}

export class ApiClientError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

async function request<T>(
  path: string,
  options: {
    method?: string;
    token?: string | null;
    body?: unknown;
    headers?: Record<string, string>;
  } = {}
): Promise<T> {
  const headers: Record<string, string> = {
    ...(options.headers ?? {}),
  };
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (options.token) {
    headers['Authorization'] = `Bearer ${options.token}`;
  }

  const baseUrl = getApiBaseUrl();
  if (!baseUrl) {
    throw new ApiClientError(
      503,
      'BACKEND_NOT_CONFIGURED',
      'Backend API URL (VITE_API_BASE_URL) is not configured yet. Complete backend cloud deployment to enable API actions.'
    );
  }

  const res = await fetch(`${baseUrl}${path}`, {
    method: options.method ?? 'GET',
    headers,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
  });

  const text = await res.text();
  let parsed: Record<string, unknown> | null = null;
  if (text) {
    try {
      parsed = JSON.parse(text) as Record<string, unknown>;
    } catch {
      parsed = null;
    }
  }

  if (!res.ok) {
    const errObj = parsed?.error as { code?: string; message?: string } | undefined;
    throw new ApiClientError(
      res.status,
      errObj?.code ?? `HTTP_${res.status}`,
      errObj?.message ?? (text || `Request failed with status ${res.status}`)
    );
  }

  return (parsed ?? {}) as T;
}

export interface RegisterPayload {
  email: string;
  password: string;
  name: string;
  role: Exclude<RoleName, 'ADMIN'>;
  phone?: string;
  address?: string;
  lat?: number;
  lng?: number;
  capacity?: number;
}

export const api = {
  register: (payload: RegisterPayload) =>
    request<AuthSession>('/api/auth/register', { method: 'POST', body: payload }),

  login: (email: string, password: string) =>
    request<AuthSession>('/api/auth/login', { method: 'POST', body: { email, password } }),

  listRestaurants: () => request<Restaurant[]>('/api/restaurants'),

  listMenu: (restaurantId: string) => request<MenuItem[]>(`/api/restaurants/${restaurantId}/menu`),

  listMenuManage: (restaurantId: string, token: string) =>
    request<MenuItem[]>(`/api/restaurants/${restaurantId}/menu/manage`, { token }),

  createMenuItem: (
    restaurantId: string,
    payload: { name: string; description: string; price: number; available: boolean },
    token: string
  ) =>
    request<MenuItem>(`/api/restaurants/${restaurantId}/menu`, {
      method: 'POST',
      token,
      body: payload,
    }),

  updateMenuItem: (
    restaurantId: string,
    itemId: string,
    payload: { name: string; description: string; price: number; available: boolean },
    token: string
  ) =>
    request<MenuItem>(`/api/restaurants/${restaurantId}/menu/${itemId}`, {
      method: 'PUT',
      token,
      body: payload,
    }),

  createOrder: (
    payload: {
      restaurant_id: string;
      items: Array<{ menu_item_id: string; quantity: number }>;
      delivery_lat: number;
      delivery_lng: number;
      delivery_address?: string;
    },
    idempotencyKey: string,
    token: string
  ) =>
    request<Order>('/api/orders', {
      method: 'POST',
      token,
      headers: { 'Idempotency-Key': idempotencyKey },
      body: payload,
    }),

  listOrders: (token: string, page = 0, size = 25) =>
    request<PageResponse<Order>>(`/api/orders?page=${page}&size=${size}`, { token }),

  getOrder: (orderId: string, token: string) => request<Order>(`/api/orders/${orderId}`, { token }),

  updateOrderStatus: (orderId: string, status: OrderStatus, token: string, reason?: string) =>
    request<Order>(`/api/orders/${orderId}/status`, {
      method: 'POST',
      token,
      body: reason ? { status, reason } : { status },
    }),

  getRiderOffers: (riderId: string, token: string) =>
    request<{ offers: RiderOffer[] }>(`/api/riders/${riderId}/offers`, { token }),

  acceptOffer: (riderId: string, offerId: string, token: string) =>
    request<OfferActionResult>(`/api/riders/${riderId}/offers/${offerId}/accept`, {
      method: 'POST',
      token,
      body: {},
    }),

  rejectOffer: (riderId: string, offerId: string, token: string) =>
    request<OfferActionResult>(`/api/riders/${riderId}/offers/${offerId}/reject`, {
      method: 'POST',
      token,
      body: {},
    }),

  updateRiderLocation: (riderId: string, lat: number, lng: number, token: string) =>
    request<LocationUpdateResult>(`/api/riders/${riderId}/location`, {
      method: 'POST',
      token,
      body: { lat, lng, timestamp: new Date().toISOString() },
    }),

  askSupport: (orderId: string, question: string, token: string) =>
    request<SupportAskResponse>('/api/support/ask', {
      method: 'POST',
      token,
      body: { order_id: orderId, question },
    }),

  getOpsMetrics: (token: string) => request<OpsMetrics>('/api/ops/metrics', { token }),

  getOpsRiders: (token: string) => request<OpsRider[]>('/api/ops/riders', { token }),

  getHealth: () => request<{ status: string }>('/actuator/health'),
};
