CREATE TABLE menu_items (
    id            UUID PRIMARY KEY,
    restaurant_id UUID NOT NULL REFERENCES restaurants(id) ON DELETE CASCADE,
    name          VARCHAR(200) NOT NULL,
    description   VARCHAR(500) NOT NULL DEFAULT '',
    price         NUMERIC(12, 2) NOT NULL CHECK (price >= 0.01),
    available     BOOLEAN NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_menu_items_restaurant_available_name
    ON menu_items (restaurant_id, available, name);

ALTER TABLE order_items
    ADD COLUMN menu_item_id UUID REFERENCES menu_items(id) ON DELETE SET NULL;

CREATE INDEX idx_order_items_menu_item_id ON order_items (menu_item_id);

ALTER TABLE orders
    ADD COLUMN subtotal NUMERIC(12, 2),
    ADD COLUMN tax_amount NUMERIC(12, 2) NOT NULL DEFAULT 0,
    ADD COLUMN delivery_fee NUMERIC(12, 2) NOT NULL DEFAULT 0;

UPDATE orders SET subtotal = total WHERE subtotal IS NULL;

ALTER TABLE orders
    ALTER COLUMN subtotal SET NOT NULL,
    ADD CONSTRAINT chk_orders_subtotal_nonnegative CHECK (subtotal >= 0),
    ADD CONSTRAINT chk_orders_tax_nonnegative CHECK (tax_amount >= 0),
    ADD CONSTRAINT chk_orders_delivery_fee_nonnegative CHECK (delivery_fee >= 0);
