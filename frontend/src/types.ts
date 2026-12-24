export type RoleName = 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN';

export type OrderStatus =
  | 'PLACED'
  | 'ACCEPTED'
  | 'READY'
  | 'PICKED_UP'
  | 'DELIVERED'
  | 'CANCELLED';

export type PaymentStatus = 'PENDING' | 'PAID' | 'FAILED' | 'REFUNDED';

export interface AuthSession {
  token: string;
  user_id: string;
  actor_id: string;
  role: RoleName;
  email: string;
}

export interface Restaurant {
  id: string;
  name: string;
  address: string | null;
  lat: number;
  lng: number;
  is_open: boolean;
}

export interface MenuItem {
  id: string;
  restaurant_id: string;
  name: string;
  description: string;
  price: number;
  available: boolean;
  created_at: string;
  updated_at: string;
}

export interface OrderItem {
  id: string;
  menu_item_id: string;
  name: string;
  quantity: number;
  unit_price: number;
  line_total: number;
}

export interface Order {
  id: string;
  status: OrderStatus;
  subtotal: number;
  tax_amount: number;
  delivery_fee: number;
  total: number;
  payment_status: PaymentStatus;
  customer_id: string;
  restaurant_id: string;
  assigned_rider_id: string | null;
  delivery_lat: number;
  delivery_lng: number;
  delivery_address: string | null;
  items: OrderItem[];
  created_at: string;
  paid_at: string | null;
  accepted_at: string | null;
  ready_at: string | null;
  picked_up_at: string | null;
  delivered_at: string | null;
  cancelled_at: string | null;
}

export interface PageResponse<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

export interface RiderOffer {
  offer_id: string;
  order_id: string;
  expires_at: string;
  distance_km: number | null;
}

export interface OfferActionResult {
  offer_id: string;
  order_id: string;
  rider_id: string;
  status: string;
  assigned_at: string;
}

export interface LocationUpdateResult {
  rider_id: string;
  lat: number;
  lng: number;
  online: boolean;
  last_seen_at: string;
}

export interface DelayClassification {
  category: string;
  confidence: number;
  summary: string;
  evidence: Record<string, unknown>;
}

export interface SupportAskResponse {
  order_id: string | null;
  answer: string;
  source: string;
  llm_used: boolean;
  model_used: string | null;
  tools_called: string[];
  order_status: string | null;
  eta_minutes: number | null;
  delay_classification: DelayClassification | null;
  data: Record<string, unknown>;
}

export interface OpsMetrics {
  active_orders: number;
  ready_orders: number;
  available_online_riders: number;
  demand_to_rider_ratio: number;
  surge_active: boolean;
  timestamp: string;
}

export interface OpsRider {
  id: string;
  name: string;
  online: boolean;
  capacity: number;
  active_order_count: number;
  last_seen_at: string | null;
  current_lat: number | null;
  current_lng: number | null;
}

export interface TrackingInitialState {
  order_id: string;
  status: OrderStatus;
  payment_status: PaymentStatus;
  eta_minutes: number | null;
  rider_id: string | null;
  rider_location?: {
    lat: number;
    lng: number;
    timestamp: string;
  };
  timestamp: string;
}
