package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

@Configuration
@ConfigurationProperties(prefix = "tomatolive")
public class TomatoLiveProperties {

    private Security security = new Security();
    private Payment payment = new Payment();
    private Eval eval = new Eval();
    private Dispatch dispatch = new Dispatch();
    private Tracking tracking = new Tracking();
    private Ai ai = new Ai();
    private RateLimit rateLimit = new RateLimit();
    private Pricing pricing = new Pricing();

    public Security getSecurity() { return security; }
    public void setSecurity(Security security) { this.security = security; }
    public Payment getPayment() { return payment; }
    public void setPayment(Payment payment) { this.payment = payment; }
    public Eval getEval() { return eval; }
    public void setEval(Eval eval) { this.eval = eval; }
    public Dispatch getDispatch() { return dispatch; }
    public void setDispatch(Dispatch dispatch) { this.dispatch = dispatch; }
    public Tracking getTracking() { return tracking; }
    public void setTracking(Tracking tracking) { this.tracking = tracking; }
    public Ai getAi() { return ai; }
    public void setAi(Ai ai) { this.ai = ai; }
    public RateLimit getRateLimit() { return rateLimit; }
    public void setRateLimit(RateLimit rateLimit) { this.rateLimit = rateLimit; }
    public Pricing getPricing() { return pricing; }
    public void setPricing(Pricing pricing) { this.pricing = pricing; }

    public static class Pricing {
        private BigDecimal taxRatePercent = BigDecimal.ZERO;
        private BigDecimal deliveryFee = BigDecimal.ZERO;

        public BigDecimal getTaxRatePercent() { return taxRatePercent; }
        public void setTaxRatePercent(BigDecimal taxRatePercent) { this.taxRatePercent = taxRatePercent; }
        public BigDecimal getDeliveryFee() { return deliveryFee; }
        public void setDeliveryFee(BigDecimal deliveryFee) { this.deliveryFee = deliveryFee; }
    }

    public static class Security {
        private String jwtSecret;
        private long jwtExpirationMs = 86400000L;

        public String getJwtSecret() { return jwtSecret; }
        public void setJwtSecret(String jwtSecret) { this.jwtSecret = jwtSecret; }
        public long getJwtExpirationMs() { return jwtExpirationMs; }
        public void setJwtExpirationMs(long jwtExpirationMs) { this.jwtExpirationMs = jwtExpirationMs; }
    }

    public static class Payment {
        private String webhookSecret = "whsec_aiopen_r2_test";
        private long webhookToleranceSeconds = 300L;

        public String getWebhookSecret() { return webhookSecret; }
        public void setWebhookSecret(String webhookSecret) { this.webhookSecret = webhookSecret; }
        public long getWebhookToleranceSeconds() { return webhookToleranceSeconds; }
        public void setWebhookToleranceSeconds(long webhookToleranceSeconds) { this.webhookToleranceSeconds = webhookToleranceSeconds; }
    }

    public static class Eval {
        private boolean actorsEnabled = false;
        private String actorsSecret = "";

        public boolean isActorsEnabled() { return actorsEnabled; }
        public void setActorsEnabled(boolean actorsEnabled) { this.actorsEnabled = actorsEnabled; }
        public String getActorsSecret() { return actorsSecret; }
        public void setActorsSecret(String actorsSecret) { this.actorsSecret = actorsSecret; }
    }

    public static class Dispatch {
        private int offerTtlSeconds = 30;
        private double searchRadiusKm = 10.0;
        private int riderOfflineThresholdSeconds = 60;
        private String streamKey = "tomatolive:dispatch:orders";
        private String consumerGroup = "dispatch-workers";
        private String dlqStreamKey = "tomatolive:dispatch:dlq";
        private int maxRetries = 5;
        private boolean workerEnabled = true;
        private double batchCompatibleMaxDistanceKm = 2.0;
        private double surgeDemandRatioThreshold = 1.5;

        public int getOfferTtlSeconds() { return offerTtlSeconds; }
        public void setOfferTtlSeconds(int offerTtlSeconds) { this.offerTtlSeconds = offerTtlSeconds; }
        public double getSearchRadiusKm() { return searchRadiusKm; }
        public void setSearchRadiusKm(double searchRadiusKm) { this.searchRadiusKm = searchRadiusKm; }
        public int getRiderOfflineThresholdSeconds() { return riderOfflineThresholdSeconds; }
        public void setRiderOfflineThresholdSeconds(int riderOfflineThresholdSeconds) { this.riderOfflineThresholdSeconds = riderOfflineThresholdSeconds; }
        public String getStreamKey() { return streamKey; }
        public void setStreamKey(String streamKey) { this.streamKey = streamKey; }
        public String getConsumerGroup() { return consumerGroup; }
        public void setConsumerGroup(String consumerGroup) { this.consumerGroup = consumerGroup; }
        public String getDlqStreamKey() { return dlqStreamKey; }
        public void setDlqStreamKey(String dlqStreamKey) { this.dlqStreamKey = dlqStreamKey; }
        public int getMaxRetries() { return maxRetries; }
        public void setMaxRetries(int maxRetries) { this.maxRetries = maxRetries; }
        public boolean isWorkerEnabled() { return workerEnabled; }
        public void setWorkerEnabled(boolean workerEnabled) { this.workerEnabled = workerEnabled; }
        public double getBatchCompatibleMaxDistanceKm() { return batchCompatibleMaxDistanceKm; }
        public void setBatchCompatibleMaxDistanceKm(double batchCompatibleMaxDistanceKm) { this.batchCompatibleMaxDistanceKm = batchCompatibleMaxDistanceKm; }
        public double getSurgeDemandRatioThreshold() { return surgeDemandRatioThreshold; }
        public void setSurgeDemandRatioThreshold(double surgeDemandRatioThreshold) { this.surgeDemandRatioThreshold = surgeDemandRatioThreshold; }
    }

    public static class Tracking {
        private double avgSpeedKmh = 25.0;
        private long sseTimeoutMs = 1800000L;
        private long sessionTokenExpirationMs = 120000L;
        private boolean secureCookie;

        public double getAvgSpeedKmh() { return avgSpeedKmh; }
        public void setAvgSpeedKmh(double avgSpeedKmh) { this.avgSpeedKmh = avgSpeedKmh; }
        public long getSseTimeoutMs() { return sseTimeoutMs; }
        public void setSseTimeoutMs(long sseTimeoutMs) { this.sseTimeoutMs = sseTimeoutMs; }
        public long getSessionTokenExpirationMs() { return sessionTokenExpirationMs; }
        public void setSessionTokenExpirationMs(long sessionTokenExpirationMs) {
            this.sessionTokenExpirationMs = sessionTokenExpirationMs;
        }
        public boolean isSecureCookie() { return secureCookie; }
        public void setSecureCookie(boolean secureCookie) { this.secureCookie = secureCookie; }
    }

    public static class Ai {
        private String provider = "openai";
        private String apiKey = "";
        private String model = "gpt-4o-mini";
        private String baseUrl = "https://api.openai.com/v1";
        private int timeoutMs = 8000;

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
    }

    public static class RateLimit {
        private boolean enabled = true;
        private String trustedProxies = "";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getTrustedProxies() { return trustedProxies; }
        public void setTrustedProxies(String trustedProxies) { this.trustedProxies = trustedProxies; }
    }
}
