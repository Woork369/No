package app.golos;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.nsd.*;
import android.os.*;
import android.webkit.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final String[] FIELDS = {"name", "about", "songs", "base", "model", "memory", "ip", "device_id", "platform", "flash", "city", "style", "shop", "notes"};
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private WebView web;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.addJavascriptInterface(this, "A");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
    }

    private void emit(String event, Object data) {
        runOnUiThread(() -> web.evaluateJavascript("on(" + JSONObject.quote(event) + "," + data + ")", null));
    }

    @JavascriptInterface public String status() {
        return (Core.searching ? "1" : "0") + "\n" + (ListenService.running ? ListenService.status + "\n" + ListenService.heardText : "");
    }

    @JavascriptInterface public void call(String action, String json) {
        pool.execute(() -> {
            try { run(action, new JSONObject(json)); }
            catch (Exception e) { emit("error", JSONObject.quote(String.valueOf(e.getMessage()))); }
        });
    }

    private void run(String action, JSONObject in) throws Exception {
        switch (action) {
            case "save":
                String key = in.optString("key").trim();
                if (in.has("base") && !in.getString("base").equals(Core.get(this, "base"))) Core.put(this, "key", "");
                if (!key.isEmpty()) Core.put(this, "key", key);
                for (String f : FIELDS) if (in.has(f)) Core.put(this, f, in.getString(f).trim());
                break;
            case "login":
                JSONObject code = Core.loginStart();
                emit("code", code);
                runOnUiThread(() -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(code.optString("verification_url")))));
                Core.loginWait(this, code);
                break;
            case "find": emit("devices", find()); return;
            case "test": Core.say(this, "Привет! Всё работает."); emit("note", JSONObject.quote("Отправлено")); return;
            case "ask": String a = Core.ask(this, in.getString("text")); emit("answer", JSONObject.quote(a == null ? "" : a)); return;
            case "models": emit("models", Core.llm(this, "/models", null).getJSONArray("data")); return;
            case "listen": runOnUiThread(this::toggle); return;
            case "play": Core.command(this, "включи " + in.getString("song")); emit("note", JSONObject.quote("Отправил на колонку")); return;
            case "volume": Core.station(this, new JSONObject().put("command", "setVolume").put("volume", in.getInt("v") / 100.0)); return;
            case "like": emit("note", JSONObject.quote(Core.likeCurrent(this))); break;
            case "addsong": emit("note", JSONObject.quote(Core.addSong(this, in.getString("q")))); break;
            case "netcheck": emit("note", JSONObject.quote(Tools.check())); return;
            case "stopmusic": Core.command(this, "стоп"); return;
            case "battery": runOnUiThread(() -> startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))); return;
        }
        state();
    }

    private void state() throws JSONException {
        JSONObject s = new JSONObject();
        for (String f : FIELDS) s.put(f, Core.get(this, f));
        s.put("logged", !Core.get(this, "token").isEmpty()).put("hasKey", !Core.get(this, "key").isEmpty())
            .put("listening", ListenService.running);
        runOnUiThread(() -> web.setKeepScreenOn(ListenService.running));
        emit("state", s);
    }

    private void toggle() {
        Intent service = new Intent(this, ListenService.class);
        if (ListenService.running) stopService(service);
        else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                : new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        } else startForegroundService(service);
        web.postDelayed(() -> call("state", "{}"), 500);
    }

    /** Колонки из аккаунта плюс их адреса в домашней сети. */
    private JSONArray find() throws Exception {
        JSONArray list = Core.quasar(this, "device_list").getJSONArray("devices");
        Map<String, String> ips = new ConcurrentHashMap<>();
        BlockingQueue<NsdServiceInfo> found = new LinkedBlockingQueue<>();
        NsdManager nsd = getSystemService(NsdManager.class);
        NsdManager.DiscoveryListener d = new NsdManager.DiscoveryListener() {
            public void onServiceFound(NsdServiceInfo i) { found.add(i); }
            public void onServiceLost(NsdServiceInfo i) {}
            public void onDiscoveryStarted(String t) {}
            public void onDiscoveryStopped(String t) {}
            public void onStartDiscoveryFailed(String t, int e) {}
            public void onStopDiscoveryFailed(String t, int e) {}
        };
        nsd.discoverServices("_yandexio._tcp.", NsdManager.PROTOCOL_DNS_SD, d);
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end) {
            NsdServiceInfo next = found.poll(300, TimeUnit.MILLISECONDS);
            if (next == null) continue;
            CountDownLatch latch = new CountDownLatch(1);
            nsd.resolveService(next, new NsdManager.ResolveListener() {
                public void onResolveFailed(NsdServiceInfo i, int e) { latch.countDown(); }
                public void onServiceResolved(NsdServiceInfo i) {
                    byte[] id = i.getAttributes().get("deviceId");
                    if (id != null && i.getHost() != null)
                        ips.put(new String(id, StandardCharsets.UTF_8), i.getHost().getHostAddress());
                    latch.countDown();
                }
            });
            latch.await(2, TimeUnit.SECONDS);
        }
        nsd.stopServiceDiscovery(d);
        JSONArray out = new JSONArray();
        for (int i = 0; i < list.length(); i++) {
            JSONObject x = list.getJSONObject(i);
            out.put(new JSONObject().put("id", x.getString("id")).put("platform", x.getString("platform"))
                .put("name", x.optString("name", x.getString("platform"))).put("ip", ips.getOrDefault(x.getString("id"), "")));
        }
        return out;
    }
}
