package com.example.gnssviewer;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.location.*;
import android.os.*;
import android.view.WindowManager;
import android.net.Uri;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Collects everything the Android GNSS APIs report and pushes it to assets/index.html. */
public class MainActivity extends Activity {
    private static final double C = 299792458.0;
    private static final long WEEK = 604800L * 1_000_000_000L;
    private static final long DAY = 86400L * 1_000_000_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private LocationManager lm;
    private boolean pageReady, running;

    @Override
    @SuppressLint("SetJavaScriptEnabled")
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.addJavascriptInterface(this, "Android"); // only the bundled page is ever loaded
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                return "tile.openstreetmap.org".equals(u.getHost()) ? tile(u.getPath()) : null;
            }
            @Override public void onPageFinished(WebView v, String url) {
                pageReady = true;
                sendDevice();
            }
        });
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        if (!granted()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
        }
    }

    /** Called by the page when a satellite is first tapped. Sends nothing about the user. */
    @JavascriptInterface
    public void loadCatalog() {
        new Thread(() -> {
            JSONObject o = new JSONObject();
            try {
                put(o, "igs", cached("igs.snx",
                        "https://files.igs.org/pub/station/general/igs_satellite_metadata.snx",
                        "+SATELLITE/PRN"));
            } catch (IOException e) {
                put(o, "error", "Satellite list: " + e.getMessage());
            }
            try {
                put(o, "orbits", cached("orbits.json",
                        "https://celestrak.org/NORAD/elements/gp.php?GROUP=gnss&FORMAT=json",
                        "NORAD_CAT_ID"));
            } catch (IOException e) {
                put(o, "error", "Orbit data: " + e.getMessage());
            }
            runOnUiThread(() -> send("catalog", o));
        }).start();
    }

    /** Downloads at most once a day; falls back to the old copy when offline. */
    private synchronized String cached(String name, String url, String marker) throws IOException {
        File file = new File(getFilesDir(), name);
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < 86_400_000L) {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        }
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "GnssViewer/1.0");
            try {
                if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
                }
                String text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                if (!text.contains(marker)) throw new IOException("unexpected content");
                Files.write(file.toPath(), bytes.toByteArray());
                return text;
            } finally {
                c.disconnect();
            }
        } catch (IOException e) {
            if (file.exists()) return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            throw e;
        }
    }

    /**
     * Map tiles are fetched here to follow the OpenStreetMap tile policy for apps:
     * own User-Agent, no Referer, and tiles kept for 7 days.
     */
    private WebResourceResponse tile(String path) {
        File file = null;
        if (path != null && path.matches("/\\d+/\\d+/\\d+\\.png")) {
            file = new File(getCacheDir(), "tile" + path.replace('/', '_'));
            if (!file.exists() || System.currentTimeMillis() - file.lastModified() > 7 * 86_400_000L) {
                try {
                    HttpURLConnection c = (HttpURLConnection)
                            new URL("https://tile.openstreetmap.org" + path).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(10000);
                    c.setRequestProperty("User-Agent",
                            "GnssViewer/1.0 (+https://github.com/tmonegier/gnss-viewer)");
                    try (InputStream in = c.getInputStream()) {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        byte[] buffer = new byte[8192];
                        for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
                        Files.write(file.toPath(), bytes.toByteArray());
                    } finally {
                        c.disconnect();
                    }
                } catch (IOException ignored) {
                    // Offline: an older copy is used if there is one.
                }
            }
        }
        try {
            if (file != null && file.exists()) {
                return new WebResourceResponse("image/png", null, new FileInputStream(file));
            }
        } catch (IOException ignored) { }
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not found",
                new java.util.HashMap<>(), new ByteArrayInputStream(new byte[0]));
    }

    private boolean granted() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] results) {
        if (granted()) { start(); sendDevice(); }
        else send("error", "Precise location permission is required.");
    }

    @Override protected void onResume() { super.onResume(); start(); }
    @Override protected void onPause() { stop(); super.onPause(); }

    @SuppressLint("MissingPermission")
    private void start() {
        if (running || !granted()) return;
        running = true;
        lm.registerGnssStatusCallback(statusCallback, handler);
        lm.registerGnssMeasurementsCallback(measurementCallback, handler);
        lm.registerGnssNavigationMessageCallback(navCallback, handler);
        lm.addNmeaListener(nmeaListener, handler);
        if (lm.getAllProviders().contains(LocationManager.GPS_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f,
                    locationListener, Looper.getMainLooper());
        }
    }

    private void stop() {
        if (!running) return;
        running = false;
        lm.unregisterGnssStatusCallback(statusCallback);
        lm.unregisterGnssMeasurementsCallback(measurementCallback);
        lm.unregisterGnssNavigationMessageCallback(navCallback);
        lm.removeNmeaListener(nmeaListener);
        lm.removeUpdates(locationListener);
    }

    private void send(String type, Object data) {
        if (!pageReady) return;
        String value = data instanceof String ? JSONObject.quote((String) data) : data.toString();
        web.evaluateJavascript("receive('" + type + "'," + value + ")", null);
    }

    /** org.json rejects NaN and infinity, so skip them. */
    private static void put(JSONObject o, String key, Object value) {
        if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) return;
        }
        try { o.put(key, value); } catch (JSONException ignored) { }
    }

    private void sendDevice() {
        JSONObject o = new JSONObject();
        put(o, "Phone", Build.MANUFACTURER + " " + Build.MODEL);
        put(o, "Android API level", Build.VERSION.SDK_INT);
        put(o, "GPS enabled", lm.isProviderEnabled(LocationManager.GPS_PROVIDER));
        if (Build.VERSION.SDK_INT >= 28) {
            put(o, "GNSS chip", lm.getGnssHardwareModelName());
            put(o, "GNSS hardware year", lm.getGnssYearOfHardware());
        }
        if (Build.VERSION.SDK_INT >= 30) put(o, "Capabilities", String.valueOf(lm.getGnssCapabilities()));
        send("device", o);
    }

    private final GnssStatus.Callback statusCallback = new GnssStatus.Callback() {
        @Override public void onFirstFix(int millis) { send("ttff", millis); }

        @Override public void onSatelliteStatusChanged(GnssStatus s) {
            JSONArray list = new JSONArray();
            for (int i = 0; i < s.getSatelliteCount(); i++) {
                JSONObject o = new JSONObject();
                put(o, "sys", s.getConstellationType(i));
                put(o, "id", s.getSvid(i));
                put(o, "cn0", s.getCn0DbHz(i));
                put(o, "el", s.getElevationDegrees(i));
                put(o, "az", s.getAzimuthDegrees(i));
                put(o, "used", s.usedInFix(i));
                put(o, "eph", s.hasEphemerisData(i));
                put(o, "alm", s.hasAlmanacData(i));
                if (s.hasCarrierFrequencyHz(i)) put(o, "mhz", s.getCarrierFrequencyHz(i) / 1e6);
                if (Build.VERSION.SDK_INT >= 30 && s.hasBasebandCn0DbHz(i))
                    put(o, "bb", s.getBasebandCn0DbHz(i));
                list.put(o);
            }
            send("status", list);
        }
    };

    private final LocationListener locationListener = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            JSONObject o = new JSONObject();
            put(o, "Latitude (°)", l.getLatitude());
            put(o, "Longitude (°)", l.getLongitude());
            if (l.hasAccuracy()) put(o, "Horizontal accuracy (m)", l.getAccuracy());
            if (l.hasAltitude()) put(o, "Altitude, WGS84 ellipsoid (m)", l.getAltitude());
            if (l.hasVerticalAccuracy()) put(o, "Vertical accuracy (m)", l.getVerticalAccuracyMeters());
            if (Build.VERSION.SDK_INT >= 34 && l.hasMslAltitude())
                put(o, "Altitude, sea level (m)", l.getMslAltitudeMeters());
            if (l.hasSpeed()) put(o, "Speed (m/s)", l.getSpeed());
            if (l.hasSpeedAccuracy()) put(o, "Speed accuracy (m/s)", l.getSpeedAccuracyMetersPerSecond());
            if (l.hasBearing()) put(o, "Bearing (°)", l.getBearing());
            if (l.hasBearingAccuracy()) put(o, "Bearing accuracy (°)", l.getBearingAccuracyDegrees());
            put(o, "UTC time", java.time.Instant.ofEpochMilli(l.getTime()).toString());
            Bundle extras = l.getExtras();
            if (extras != null) for (String k : extras.keySet()) put(o, "Extra: " + k, String.valueOf(extras.get(k)));
            send("location", o);
        }
        // Needed on Android 10 and older.
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
        @Override public void onProviderEnabled(String p) { sendDevice(); }
        @Override public void onProviderDisabled(String p) { sendDevice(); }
    };

    private final OnNmeaMessageListener nmeaListener = (message, timestamp) -> send("nmea", message.trim());

    private final GnssMeasurementsEvent.Callback measurementCallback = new GnssMeasurementsEvent.Callback() {
        @Override public void onGnssMeasurementsReceived(GnssMeasurementsEvent event) {
            GnssClock clock = event.getClock();
            JSONObject c = new JSONObject();
            put(c, "Receiver time (ns)", clock.getTimeNanos());
            if (clock.hasFullBiasNanos()) put(c, "Full bias (ns)", clock.getFullBiasNanos());
            if (clock.hasBiasNanos()) put(c, "Sub-ns bias (ns)", clock.getBiasNanos());
            if (clock.hasDriftNanosPerSecond()) put(c, "Clock drift (ns/s)", clock.getDriftNanosPerSecond());
            if (clock.hasLeapSecond()) put(c, "Leap seconds", clock.getLeapSecond());
            put(c, "Clock discontinuities", clock.getHardwareClockDiscontinuityCount());

            JSONArray list = new JSONArray();
            for (GnssMeasurement m : event.getMeasurements()) {
                JSONObject o = new JSONObject();
                put(o, "sys", m.getConstellationType());
                put(o, "id", m.getSvid());
                put(o, "cn0", m.getCn0DbHz());
                put(o, "state", m.getState());
                put(o, "svTimeNs", m.getReceivedSvTimeNanos());
                put(o, "svTimeUncNs", m.getReceivedSvTimeUncertaintyNanos());
                put(o, "rangeRate", m.getPseudorangeRateMetersPerSecond());
                put(o, "rangeRateUnc", m.getPseudorangeRateUncertaintyMetersPerSecond());
                put(o, "adr", m.getAccumulatedDeltaRangeMeters());
                put(o, "adrState", m.getAccumulatedDeltaRangeState());
                put(o, "multipath", m.getMultipathIndicator());
                if (m.hasCarrierFrequencyHz()) put(o, "mhz", m.getCarrierFrequencyHz() / 1e6);
                if (m.hasSnrInDb()) put(o, "snr", m.getSnrInDb());
                if (m.hasAutomaticGainControlLevelDb()) put(o, "agc", m.getAutomaticGainControlLevelDb());
                if (Build.VERSION.SDK_INT >= 29 && m.hasCodeType()) put(o, "code", m.getCodeType());
                put(o, "range", pseudorange(clock, m));
                list.put(o);
            }
            JSONObject out = new JSONObject();
            put(out, "clock", c);
            put(out, "list", list);
            send("raw", out);
        }
    };

    /**
     * Pseudorange = (reception time - transmission time) x speed of light.
     * It still contains the receiver clock error and atmospheric delays.
     * Returns NaN when the satellite time is not yet decoded.
     */
    private static double pseudorange(GnssClock clock, GnssMeasurement m) {
        if (!clock.hasFullBiasNanos()) return Double.NaN;
        long rx = clock.getTimeNanos() - clock.getFullBiasNanos(); // GPS time, ns
        int state = m.getState();
        long period = WEEK;
        if (m.getConstellationType() == GnssStatus.CONSTELLATION_GLONASS) {
            if ((state & (GnssMeasurement.STATE_GLO_TOD_DECODED | (1 << 15))) == 0) return Double.NaN;
            int leap = clock.hasLeapSecond() ? clock.getLeapSecond() : 18;
            rx += (3 * 3600 - leap) * 1_000_000_000L; // GLONASS time of day
            period = DAY;
        } else {
            if ((state & (GnssMeasurement.STATE_TOW_DECODED | (1 << 14))) == 0) return Double.NaN;
            if (m.getConstellationType() == GnssStatus.CONSTELLATION_BEIDOU) rx -= 14_000_000_000L;
        }
        long diff = Math.floorMod(rx - m.getReceivedSvTimeNanos(), period);
        double bias = clock.hasBiasNanos() ? clock.getBiasNanos() : 0;
        double seconds = (diff + m.getTimeOffsetNanos() - bias) * 1e-9;
        return seconds > 0.05 && seconds < 0.5 ? seconds * C : Double.NaN;
    }

    private final GnssNavigationMessage.Callback navCallback = new GnssNavigationMessage.Callback() {
        @Override public void onGnssNavigationMessageReceived(GnssNavigationMessage n) {
            StringBuilder hex = new StringBuilder();
            for (byte b : n.getData()) hex.append(String.format("%02X", b));
            send("nav", "type 0x" + Integer.toHexString(n.getType()) + " sv " + n.getSvid()
                    + " msg " + n.getMessageId() + "." + n.getSubmessageId()
                    + " status " + n.getStatus() + " " + hex);
        }
    };
}
