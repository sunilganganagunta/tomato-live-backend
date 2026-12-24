#!/usr/bin/env python3
"""
Tomato Live — Load & Concurrent Dispatch Simulator (G2)
Exercises real HTTP APIs only (never touches the database directly).

Usage:
  python scripts/simulate-load.py --base-url http://localhost:8080 --orders 200 --riders 100
  python scripts/simulate-load.py --base-url http://localhost:8080 --stress
"""

import argparse
import concurrent.futures
import hashlib
import hmac
import json
import os
import random
import statistics
import time
import urllib.error
import urllib.request
import uuid
from threading import Lock


def http_json(url, method="GET", body=None, headers=None, timeout=15):
    req_headers = {"Content-Type": "application/json"}
    if headers:
        req_headers.update(headers)
    raw = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=raw, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            text = resp.read().decode("utf-8")
            return resp.status, (json.loads(text) if text else {})
    except urllib.error.HTTPError as err:
        text = err.read().decode("utf-8")
        try:
            parsed = json.loads(text) if text else {}
        except Exception:
            parsed = {"raw": text}
        return err.code, parsed


def sign_webhook(secret, raw_body_str):
    ts = int(time.time())
    signed = f"{ts}.{raw_body_str}".encode("utf-8")
    sig = hmac.new(secret.encode("utf-8"), signed, hashlib.sha256).hexdigest()
    return f"t={ts},v1={sig}"


def main():
    parser = argparse.ArgumentParser(description="Tomato Live API Load Simulator")
    parser.add_argument("--base-url", default="http://localhost:8080", help="Backend base URL")
    parser.add_argument("--orders", type=int, default=200, help="Number of orders to simulate")
    parser.add_argument("--riders", type=int, default=100, help="Number of riders to simulate")
    parser.add_argument("--restaurants", type=int, default=10, help="Number of restaurants")
    parser.add_argument("--capacity", type=int, default=2, help="Rider capacity")
    parser.add_argument("--lat", type=float, default=12.9716, help="Center latitude for simulated city")
    parser.add_argument("--lng", type=float, default=77.5946, help="Center longitude for simulated city")
    parser.add_argument("--webhook-secret", default="whsec_aiopen_r2_test", help="Payment webhook HMAC secret")
    parser.add_argument("--eval-secret", default=os.environ.get("EVAL_ACTORS_SECRET", ""), help="X-Eval-Secret header for /api/eval/actors")
    parser.add_argument("--stress", action="store_true", help="Run 300 orders over 120 seconds stress mode")
    args = parser.parse_args()

    if args.stress:
        args.orders = 300
        args.riders = 100
        duration_target = 120.0
    else:
        duration_target = 30.0

    base = args.base_url.rstrip("/")
    print(f"[1/4] Provisioning {args.riders} riders, {args.restaurants} restaurants, {args.orders} customers via /api/eval/actors...")
    eval_headers = {"X-Eval-Secret": args.eval_secret} if args.eval_secret else {}
    status, actors = http_json(f"{base}/api/eval/actors", "POST", {
        "riders": args.riders,
        "restaurants": args.restaurants,
        "customers": min(args.orders, 200),
        "near": {"lat": args.lat, "lng": args.lng},
        "rider_capacity": args.capacity,
    }, eval_headers)
    if status not in (200, 201):
        raise RuntimeError(f"Failed to provision eval actors: {status} {actors}")

    riders = actors["riders"]
    restaurants = actors["restaurants"]
    customers = actors["customers"]
    print(f"      Provisioned {len(riders)} riders, {len(restaurants)} restaurants, {len(customers)} customers.")

    menu_item_by_restaurant = {}
    for restaurant in restaurants:
        menu_status, menu_item = http_json(
            f"{base}/api/restaurants/{restaurant['id']}/menu",
            "POST",
            {"name": "Combo Meal", "description": "Load simulator item", "price": 250, "available": True},
            {"Authorization": f"Bearer {restaurant['token']}"},
        )
        if menu_status != 201:
            raise RuntimeError(f"Failed to create menu item for restaurant {restaurant['id']}: {menu_status} {menu_item}")
        menu_item_by_restaurant[restaurant["id"]] = menu_item["id"]

    metrics_lock = Lock()
    latencies_ms = []
    assigned_orders = set()
    duplicate_assignments = 0
    accept_conflicts = 0
    failed_orders = 0
    rider_active_counts = {r["id"]: 0 for r in riders}
    capacity_violations = 0
    order_ready_ts = {}
    stop_flag = {"stop": False}

    def rider_worker(rider):
        lat = args.lat + random.uniform(-0.01, 0.01)
        lng = args.lng + random.uniform(-0.01, 0.01)
        headers = {"Authorization": f"Bearer {rider['token']}"}
        while not stop_flag["stop"]:
            # 1. Move rider slightly and ping location
            lat += random.uniform(-0.0005, 0.0005)
            lng += random.uniform(-0.0005, 0.0005)
            http_json(f"{base}/api/riders/{rider['id']}/location", "POST", {"lat": lat, "lng": lng}, headers)

            # 2. Poll offers and accept if available
            st, offers_body = http_json(f"{base}/api/riders/{rider['id']}/offers", "GET", None, headers)
            if st == 200:
                for offer in offers_body.get("offers", []):
                    ast, abody = http_json(
                        f"{base}/api/riders/{rider['id']}/offers/{offer['offer_id']}/accept",
                        "POST", {}, headers
                    )
                    if ast == 200:
                        oid = offer["order_id"]
                        now = time.time()
                        with metrics_lock:
                            if oid in assigned_orders:
                                nonlocal duplicate_assignments
                                duplicate_assignments += 1
                            assigned_orders.add(oid)
                            rider_active_counts[rider["id"]] += 1
                            if rider_active_counts[rider["id"]] > rider["capacity"]:
                                nonlocal capacity_violations
                                capacity_violations += 1
                            if oid in order_ready_ts:
                                latencies_ms.append((now - order_ready_ts[oid]) * 1000.0)
                        # Complete delivery shortly after pickup so capacity rotates in stress mode
                        http_json(f"{base}/api/orders/{oid}/status", "POST", {"status": "PICKED_UP"}, headers)
                        time.sleep(0.2)
                        dst, _ = http_json(f"{base}/api/orders/{oid}/status", "POST", {"status": "DELIVERED"}, headers)
                        if dst == 200:
                            with metrics_lock:
                                rider_active_counts[rider["id"]] = max(0, rider_active_counts[rider["id"]] - 1)
                    elif ast == 409:
                        with metrics_lock:
                            nonlocal accept_conflicts
                            accept_conflicts += 1
            time.sleep(0.4)

    def create_and_ready_order(idx):
        cust = customers[idx % len(customers)]
        rest = restaurants[idx % len(restaurants)]
        c_headers = {
            "Authorization": f"Bearer {cust['token']}",
            "Idempotency-Key": f"sim-{uuid.uuid4()}",
        }
        st, obody = http_json(f"{base}/api/orders", "POST", {
            "restaurant_id": rest["id"],
            "items": [{"menu_item_id": menu_item_by_restaurant[rest["id"]], "quantity": 1}],
            "delivery_lat": args.lat + random.uniform(-0.01, 0.01),
            "delivery_lng": args.lng + random.uniform(-0.01, 0.01),
        }, c_headers)
        if st not in (200, 201):
            with metrics_lock:
                nonlocal failed_orders
                failed_orders += 1
            return

        oid = obody["id"]
        pay_payload = json.dumps({
            "id": f"evt_sim_{uuid.uuid4()}",
            "type": "payment.succeeded",
            "data": {"order_id": oid, "amount": obody["total"]},
        })
        sig = sign_webhook(args.webhook_secret, pay_payload)
        req = urllib.request.Request(
            f"{base}/api/payments/webhook",
            data=pay_payload.encode("utf-8"),
            headers={"Content-Type": "application/json", "X-Signature": sig},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                if resp.status != 200:
                    with metrics_lock:
                        failed_orders += 1
                    return
        except Exception:
            with metrics_lock:
                failed_orders += 1
            return

        r_headers = {"Authorization": f"Bearer {rest['token']}"}
        http_json(f"{base}/api/orders/{oid}/status", "POST", {"status": "ACCEPTED"}, r_headers)
        with metrics_lock:
            order_ready_ts[oid] = time.time()
        rst, _ = http_json(f"{base}/api/orders/{oid}/status", "POST", {"status": "READY"}, r_headers)
        if rst != 200:
            with metrics_lock:
                failed_orders += 1

    print(f"[2/4] Starting {len(riders)} rider threads...")
    rider_pool = concurrent.futures.ThreadPoolExecutor(max_workers=min(len(riders), 100))
    rider_futures = [rider_pool.submit(rider_worker, r) for r in riders]

    print(f"[3/4] Creating and dispatching {args.orders} orders (stress={args.stress})...")
    start_time = time.time()
    order_pool = concurrent.futures.ThreadPoolExecutor(max_workers=20)
    interval = (duration_target / args.orders) if args.stress else 0.02
    order_futures = []
    for i in range(args.orders):
        order_futures.append(order_pool.submit(create_and_ready_order, i))
        time.sleep(interval)

    concurrent.futures.wait(order_futures)
    order_pool.shutdown()

    # Allow background workers and rider polls up to 35s to finish remaining offers cleanly
    drain_deadline = time.time() + 35.0
    target_orders = args.orders - failed_orders
    while time.time() < drain_deadline and len(assigned_orders) < target_orders:
        time.sleep(1.0)
    stop_flag["stop"] = True
    concurrent.futures.wait(rider_futures, timeout=15)
    rider_pool.shutdown(wait=False)
    elapsed = time.time() - start_time

    print("\n[4/4] === TOMATO LIVE LOAD SIMULATION REPORT ===")
    print(f"Elapsed time               : {elapsed:.2f} s")
    print(f"Total orders created       : {args.orders - failed_orders}")
    print(f"Orders successfully assigned: {len(assigned_orders)}")
    print(f"Orders still pending       : {max(0, (args.orders - failed_orders) - len(assigned_orders))}")
    print(f"Failed order submissions   : {failed_orders}")
    print(f"Acceptance conflicts (409) : {accept_conflicts}")
    print(f"Duplicate assignments      : {duplicate_assignments}")
    print(f"Rider capacity violations  : {capacity_violations}")
    if latencies_ms:
        sorted_lat = sorted(latencies_ms)
        p95_idx = min(len(sorted_lat) - 1, max(0, int(0.95 * (len(sorted_lat) - 1))))
        print(f"Avg dispatch latency       : {statistics.mean(latencies_ms):.1f} ms")
        print(f"P95 dispatch latency       : {sorted_lat[p95_idx]:.1f} ms")
        print(f"Max dispatch latency       : {max(latencies_ms):.1f} ms")
    else:
        print("Avg dispatch latency       : N/A")


if __name__ == "__main__":
    main()
