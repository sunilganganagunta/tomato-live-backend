import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tomato Live - Zero-dependency Java load and stress simulator (G2)
 * Exercises real HTTP APIs only. Run directly with:
 *   java scripts/LoadSimulator.java --base-url http://localhost:8080 --orders 200 --riders 100
 *   java scripts/LoadSimulator.java --base-url http://localhost:8080 --stress
 */
public class LoadSimulator {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public static void main(String[] args) throws Exception {
        String baseUrl = "http://localhost:8080";
        int orders = 200;
        int riders = 100;
        int restaurants = 10;
        int capacity = 2;
        String webhookSecret = "whsec_aiopen_r2_test";
        String evalSecret = System.getenv("EVAL_ACTORS_SECRET");
        boolean stress = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--base-url" -> baseUrl = args[++i].replaceAll("/$", "");
                case "--orders" -> orders = Integer.parseInt(args[++i]);
                case "--riders" -> riders = Integer.parseInt(args[++i]);
                case "--restaurants" -> restaurants = Integer.parseInt(args[++i]);
                case "--capacity" -> capacity = Integer.parseInt(args[++i]);
                case "--webhook-secret" -> webhookSecret = args[++i];
                case "--eval-secret" -> evalSecret = args[++i];
                case "--stress" -> stress = true;
            }
        }
        if (stress) {
            orders = 300;
            riders = 100;
        }
        double durationSec = stress ? 120.0 : 20.0;

        System.out.printf("[1/4] Provisioning %d riders, %d restaurants, %d customers via /api/eval/actors...%n",
                riders, restaurants, Math.min(orders, 200));

        String actorsReq = String.format(Locale.US,
                "{\"riders\":%d,\"restaurants\":%d,\"customers\":%d,\"near\":{\"lat\":12.9716,\"lng\":77.5946},\"rider_capacity\":%d}",
                riders, restaurants, Math.min(orders, 200), capacity);
        Map<String, String> evalHeaders = (evalSecret != null && !evalSecret.isBlank())
                ? Map.of("X-Eval-Secret", evalSecret)
                : Map.of();
        var actorsResp = post(baseUrl + "/api/eval/actors", actorsReq, null, evalHeaders);
        if (actorsResp.statusCode() < 200 || actorsResp.statusCode() >= 300) {
            throw new IllegalStateException("Failed to provision actors: " + actorsResp.statusCode() + " " + actorsResp.body());
        }

        List<Actor> riderList = parseActors(extractArray(actorsResp.body(), "riders"), true);
        List<Actor> restList = parseActors(extractArray(actorsResp.body(), "restaurants"), false);
        List<Actor> custList = parseActors(extractArray(actorsResp.body(), "customers"), false);
        System.out.printf("      Provisioned %d riders, %d restaurants, %d customers.%n",
                riderList.size(), restList.size(), custList.size());
        Map<String, String> menuItemByRestaurant = new ConcurrentHashMap<>();
        for (Actor restaurant : restList) {
            String menuBody = "{\"name\":\"Meal\",\"description\":\"Load simulator item\",\"price\":250,\"available\":true}";
            var menuResp = post(baseUrl + "/api/restaurants/" + restaurant.id() + "/menu",
                    menuBody, restaurant.token(), Map.of());
            if (menuResp.statusCode() != 201) {
                throw new IllegalStateException("Failed to create menu item for restaurant " +
                        restaurant.id() + ": " + menuResp.statusCode() + " " + menuResp.body());
            }
            menuItemByRestaurant.put(restaurant.id(), extractString(menuResp.body(), "id"));
        }

        AtomicBoolean stop = new AtomicBoolean(false);
        Set<String> assignedOrders = ConcurrentHashMap.newKeySet();
        ConcurrentHashMap<String, Long> readyTimestamps = new ConcurrentHashMap<>();
        List<Long> latenciesMs = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger duplicateAssignments = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        AtomicInteger failedOrders = new AtomicInteger();
        ConcurrentHashMap<String, AtomicInteger> activePerRider = new ConcurrentHashMap<>();
        AtomicInteger capacityViolations = new AtomicInteger();

        // Start rider threads
        int riderWorkers = Math.min(riderList.size(), 50);
        ExecutorService riderPool = Executors.newFixedThreadPool(riderWorkers);
        for (int i = 0; i < riderWorkers; i++) {
            Actor rider = riderList.get(i);
            activePerRider.put(rider.id(), new AtomicInteger(0));
            String finalBase = baseUrl;
            riderPool.submit(() -> {
                double lat = 12.9716 + (Math.random() - 0.5) * 0.02;
                double lng = 77.5946 + (Math.random() - 0.5) * 0.02;
                while (!stop.get()) {
                    try {
                        lat += (Math.random() - 0.5) * 0.001;
                        lng += (Math.random() - 0.5) * 0.001;
                        post(finalBase + "/api/riders/" + rider.id() + "/location",
                                String.format(Locale.US, "{\"lat\":%.6f,\"lng\":%.6f}", lat, lng),
                                rider.token(), Map.of());

                        var offersResp = get(finalBase + "/api/riders/" + rider.id() + "/offers", rider.token());
                        if (offersResp.statusCode() == 200) {
                            for (Offer o : parseOffers(offersResp.body())) {
                                var acceptResp = post(finalBase + "/api/riders/" + rider.id() + "/offers/" + o.offerId() + "/accept",
                                        "{}", rider.token(), Map.of());
                                if (acceptResp.statusCode() == 200) {
                                    long nowMs = System.currentTimeMillis();
                                    if (!assignedOrders.add(o.orderId())) {
                                        duplicateAssignments.incrementAndGet();
                                    }
                                    int cur = activePerRider.get(rider.id()).incrementAndGet();
                                    if (cur > rider.capacity()) {
                                        capacityViolations.incrementAndGet();
                                    }
                                    Long rts = readyTimestamps.get(o.orderId());
                                    if (rts != null) {
                                        latenciesMs.add(nowMs - rts);
                                    }
                                    post(finalBase + "/api/orders/" + o.orderId() + "/status",
                                            "{\"status\":\"PICKED_UP\"}", rider.token(), Map.of());
                                    Thread.sleep(150);
                                    var deliv = post(finalBase + "/api/orders/" + o.orderId() + "/status",
                                            "{\"status\":\"DELIVERED\"}", rider.token(), Map.of());
                                    if (deliv.statusCode() == 200) {
                                        activePerRider.get(rider.id()).decrementAndGet();
                                    }
                                } else if (acceptResp.statusCode() == 409) {
                                    conflicts.incrementAndGet();
                                }
                            }
                        }
                        Thread.sleep(350);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        System.out.printf("[2/4] Submitting %d orders concurrently (stress=%s)...%n", orders, stress);
        long startMs = System.currentTimeMillis();
        ExecutorService orderPool = Executors.newFixedThreadPool(20);
        List<Future<?>> orderFutures = new ArrayList<>();
        long sleepBetweenMs = (long) ((durationSec * 1000.0) / orders);
        String finalBase = baseUrl;
        String finalSecret = webhookSecret;

        for (int i = 0; i < orders; i++) {
            final int idx = i;
            orderFutures.add(orderPool.submit(() -> {
                try {
                    Actor cust = custList.get(idx % custList.size());
                    Actor rest = restList.get(idx % restList.size());
                    String orderBody = String.format(Locale.US,
                            "{\"restaurant_id\":\"%s\",\"items\":[{\"menu_item_id\":\"%s\",\"quantity\":1}],\"delivery_lat\":%.6f,\"delivery_lng\":%.6f}",
                            rest.id(), menuItemByRestaurant.get(rest.id()),
                            12.975 + (Math.random() - 0.5) * 0.02, 77.598 + (Math.random() - 0.5) * 0.02);
                    var oResp = post(finalBase + "/api/orders", orderBody, cust.token(),
                            Map.of("Idempotency-Key", "jsim-" + UUID.randomUUID()));
                    if (oResp.statusCode() < 200 || oResp.statusCode() >= 300) {
                        failedOrders.incrementAndGet();
                        return;
                    }
                    String oid = extractString(oResp.body(), "id");
                    String amount = extractDecimal(oResp.body(), "total");
                    if (amount.isEmpty()) {
                        failedOrders.incrementAndGet();
                        return;
                    }
                    String payBody = String.format(Locale.US,
                            "{\"id\":\"evt_jsim_%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":%s}}",
                            UUID.randomUUID(), oid, amount);
                    String sig = sign(finalSecret, payBody);
                    var pResp = post(finalBase + "/api/payments/webhook", payBody, null, Map.of("X-Signature", sig));
                    if (pResp.statusCode() != 200) {
                        failedOrders.incrementAndGet();
                        return;
                    }
                    post(finalBase + "/api/orders/" + oid + "/status", "{\"status\":\"ACCEPTED\"}", rest.token(), Map.of());
                    readyTimestamps.put(oid, System.currentTimeMillis());
                    var rResp = post(finalBase + "/api/orders/" + oid + "/status", "{\"status\":\"READY\"}", rest.token(), Map.of());
                    if (rResp.statusCode() != 200) {
                        failedOrders.incrementAndGet();
                    }
                } catch (Exception ex) {
                    failedOrders.incrementAndGet();
                }
            }));
            if (sleepBetweenMs > 0) {
                Thread.sleep(sleepBetweenMs);
            }
        }

        for (Future<?> f : orderFutures) {
            f.get();
        }
        orderPool.shutdown();
        Thread.sleep(8000);
        stop.set(true);
        riderPool.shutdownNow();

        double elapsed = (System.currentTimeMillis() - startMs) / 1000.0;
        int created = orders - failedOrders.get();
        double avgLat = latenciesMs.stream().mapToLong(Long::longValue).average().orElse(0.0);
        long maxLat = latenciesMs.stream().mapToLong(Long::longValue).max().orElse(0L);

        System.out.println("\n=== TOMATO LIVE LOAD SIMULATION REPORT ===");
        System.out.printf("Elapsed time                : %.2f s%n", elapsed);
        System.out.printf("Total orders created        : %d%n", created);
        System.out.printf("Orders successfully assigned: %d%n", assignedOrders.size());
        System.out.printf("Orders still pending        : %d%n", Math.max(0, created - assignedOrders.size()));
        System.out.printf("Failed order submissions    : %d%n", failedOrders.get());
        System.out.printf("Acceptance conflicts (409)  : %d%n", conflicts.get());
        System.out.printf("Duplicate assignments       : %d%n", duplicateAssignments.get());
        System.out.printf("Rider capacity violations   : %d%n", capacityViolations.get());
        System.out.printf("Avg dispatch latency        : %.1f ms%n", avgLat);
        System.out.printf("Max dispatch latency        : %d ms%n", maxLat);
    }

    private record Actor(String id, String token, int capacity) {}
    private record Offer(String offerId, String orderId) {}

    private static HttpResponse<String> post(String url, String body, String bearer, Map<String, String> extra) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        extra.forEach(b::header);
        return CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String url, String bearer) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        return CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String sign(String secret, String rawBody) throws Exception {
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] raw = mac.doFinal((ts + "." + rawBody).getBytes(StandardCharsets.UTF_8));
        return "t=" + ts + ",v1=" + HexFormat.of().formatHex(raw);
    }

    private static String extractArray(String json, String field) {
        int idx = json.indexOf("\"" + field + "\":[");
        int start = json.indexOf('[', idx);
        int depth = 0;
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '[') depth++;
            else if (c == ']' && --depth == 0) return json.substring(start + 1, i);
        }
        return "";
    }

    private static List<Actor> parseActors(String arrContent, boolean hasCapacity) {
        List<Actor> list = new ArrayList<>();
        Matcher m = Pattern.compile("\\{[^}]+\\}").matcher(arrContent);
        while (m.find()) {
            String obj = m.group();
            String id = extractString(obj, "id");
            String token = extractString(obj, "token");
            int cap = hasCapacity ? Integer.parseInt(extractNumber(obj, "capacity")) : 0;
            list.add(new Actor(id, token, cap));
        }
        return list;
    }

    private static List<Offer> parseOffers(String json) {
        List<Offer> list = new ArrayList<>();
        Matcher m = Pattern.compile("\\{\"offer_id\":\"([^\"]+)\",\"order_id\":\"([^\"]+)\"").matcher(json);
        while (m.find()) {
            list.add(new Offer(m.group(1), m.group(2)));
        }
        return list;
    }

    private static String extractString(String obj, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":\"([^\"]+)\"").matcher(obj);
        return m.find() ? m.group(1) : "";
    }

    private static String extractNumber(String obj, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":(\\d+)").matcher(obj);
        return m.find() ? m.group(1) : "2";
    }

    private static String extractDecimal(String obj, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":(-?\\d+(?:\\.\\d+)?)").matcher(obj);
        return m.find() ? m.group(1) : "";
    }
}
