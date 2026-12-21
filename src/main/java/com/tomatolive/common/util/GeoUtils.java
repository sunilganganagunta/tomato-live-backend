package com.tomatolive.common.util;

import com.tomatolive.common.exception.ApiException;
import org.springframework.http.HttpStatus;

public final class GeoUtils {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private GeoUtils() {}

    public static void validateCoordinates(Double lat, Double lng) {
        if (lat == null || lng == null || Double.isNaN(lat) || Double.isNaN(lng)
                || Double.isInfinite(lat) || Double.isInfinite(lng)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDINATES", "Latitude and longitude must be valid numbers.");
        }
        if (lat < -90.0 || lat > 90.0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LATITUDE", "Latitude must be between -90 and 90.");
        }
        if (lng < -180.0 || lng > 180.0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LONGITUDE", "Longitude must be between -180 and 180.");
        }
    }

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_KM * c;
    }
}
