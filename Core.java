package app.golos;

import android.content.Context;
import android.content.SharedPreferences;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.net.ssl.*;
import okhttp3.*;
import org.json.*;

/** Вся работа с Яндексом, колонкой и нейросетью. */
final class Core {
    private static final OkHttpClient WEB = new OkHttpClient.Builder().readTimeout(40, TimeUnit.SECONDS).build();
    private static final String PID = "c0ebe342af7d48fbbbfcf2d2eedb8f9e", PSEC = "ad0a908f0aa341a182a37ecd75bc319e";
    private static final JSONArray history = new JSONArray();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("golos", 0); }
    static String get(Context c, String k) {
        String d = k.equals("name") ? "Джарвис" : k.equals("base") ? "https://api.groq.com/openai/v1" : "";
        return prefs(c).getString(k, d);
    }
    static void put(Context c, String k, String v) { prefs(c).edit().putString(k, v).apply(); }

    private static JSONObject send(Request.Builder b) throws Exception {
        try (Response r = WEB.newCall(b.build()).execute()) {
            String s = r.body().string();
            if (s.startsWith("{")) {
                JSONObject j = new JSONObject(s);
                if (r.isSuccessful() || j.has("error")) return j;
            }
            throw new Exception("сервер ответил " + r.code());
        }
    }

    /** Шаг 1 входа: получить код для пользователя. */
    static JSONObject loginStart() throws Exception {
        return send(new Request.Builder().url("https://oauth.yandex.ru/device/code")
            .post(new FormBody.Builder().add("client_id", PID).build()));
    }
    /** Шаг 2: ждать подтверждения и получить музыкальный токен. */
    static void loginWait(Context c, JSONObject code) throws Exception {
        long end = System.currentTimeMillis() + code.getInt("expires_in") * 1000L;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(Math.max(5, code.optInt("interval", 5)) * 1000L);
            JSONObject t = send(new Request.Builder().url("https://oauth.yandex.ru/token").post(new FormBody.Builder()
                .add("grant_type", "device_code").add("code", code.getString("device_code"))
                .add("client_id", PID).add("client_secret", PSEC).build()));
            if (!t.has("access_token")) continue;
            JSONObject m = send(new Request.Builder().url("https://oauth.mobile.yandex.net/1/token").post(new FormBody.Builder()
                .add("grant_type", "x-token").add("access_token", t.getString("access_token"))
                .add("client_id", "23cabbbdc6cd418abb4b39c32c41195d")
                .add("client_secret", "53bc75238f0c4d08a118e51fe9203300").build()));
            put(c, "token", m.getString("access_token"));
            return;
        }
        throw new Exception("код устарел");
    }

    static JSONObject quasar(Context c, String path) throws Exception {
        if (get(c, "token").isEmpty()) throw new Exception("сначала войди в Яндекс");
        return send(new Request.Builder().url("https://quasar.yandex.net/glagol/" + path)
            .header("Authorization", "OAuth " + get(c, "token")));
    }

    private static OkHttpClient localClient() throws Exception {
        X509TrustManager all = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] a, String s) {}
            public void checkServerTrusted(X509Certificate[] a, String s) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{all}, new SecureRandom());
        return WEB.newBuilder().sslSocketFactory(ssl.getSocketFactory(), all).hostnameVerifier((h, s) -> true).build();
    }

    static void station(Context c, JSONObject payload) throws Exception {
        String ip = get(c, "ip"), id = get(c, "device_id");
        if (ip.isEmpty() || id.isEmpty()) throw new Exception("выбери колонку");
        if (!ip.matches("[0-9.]+") || !InetAddress.getByName(ip).isSiteLocalAddress())
            throw new Exception("IP должен быть из домашней сети");
        String token = quasar(c, "token?device_id=" + id + "&platform=" + get(c, "platform")).getString("token");
        String msgId = UUID.randomUUID().toString();
        String msg = new JSONObject().put("conversationToken", token).put("id", msgId)
            .put("payload", payload).put("sentTime", System.currentTimeMillis()).toString();
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        WebSocket ws = localClient().newWebSocket(new Request.Builder().url("https://" + ip + ":1961/").build(),
            new WebSocketListener() {
                @Override public void onOpen(WebSocket w, Response r) { w.send(msg); }
                @Override public void onMessage(WebSocket w, String text) { if (text.contains(msgId)) done.complete(true); }
                @Override public void onFailure(WebSocket w, Throwable t, Response r) { done.completeExceptionally(t); }
                @Override public void onClosed(WebSocket w, int code, String why) { done.completeExceptionally(new Exception(why)); }
            });
        try { done.get(8, TimeUnit.SECONDS); }
        catch (Exception e) { throw new Exception("колонка не ответила"); }
        finally { ws.close(1000, null); }
    }

    static void say(Context c, String text) throws Exception {
        JSONObject slot = new JSONObject().put("type", "string").put("name", "phrase_to_repeat")
            .put("value", text.substring(0, Math.min(500, text.length())));
        JSONObject form = new JSONObject().put("name", "personal_assistant.scenarios.quasar.iot.repeat_phrase")
            .put("slots", new JSONArray().put(slot));
        station(c, new JSONObject().put("command", "serverAction").put("serverActionEventPayload",
            new JSONObject().put("type", "server_action").put("name", "update_form")
                .put("payload", new JSONObject().put("form_update", form).put("resubmit", true))));
    }

    static JSONObject llm(Context c, String path, JSONObject body) throws Exception {
        String base = get(c, "base"), key = get(c, "key");
        if (!base.startsWith("https://")) throw new Exception("адрес API должен начинаться с https://");
        if (key.isEmpty()) throw new Exception("впиши API-ключ");
        Request.Builder b = new Request.Builder().url(base.replaceAll("/+$", "") + path).header("Authorization", "Bearer " + key);
        if (body != null) b.post(RequestBody.create(body.toString(), MediaType.get("application/json")));
        JSONObject r = send(b);
        if (r.has("error")) throw new Exception("нейросеть отклонила запрос");
        return r;
    }

    /** Вопрос к нейросети, ответ произносит колонка. */
    static synchronized String ask(Context c, String q) throws Exception {
        String system = "Ты голосовой ассистент по имени " + get(c, "name") + ". Отвечай по-русски, без разметки, до 450 символов. "
            + "О пользователе: " + get(c, "about") + ". Любимые песни: " + get(c, "songs") + ". Ты помнишь: " + get(c, "memory")
            + ". Новый долговременный факт о пользователе добавляй как [MEMO: факт]; пароли и номера карт не запоминай. "
            + "Для музыки, таймера или умного дома добавь [ALICE: короткая команда].";
        JSONArray msgs = new JSONArray().put(new JSONObject().put("role", "system").put("content", system));
        for (int i = 0; i < history.length(); i++) msgs.put(history.get(i));
        JSONObject user = new JSONObject().put("role", "user").put("content", q);
        msgs.put(user);
        String out = llm(c, "/chat/completions", new JSONObject().put("model", get(c, "model")).put("messages", msgs))
            .getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            .replaceAll("(?s)<think>.*?</think>", "");
        Matcher m = Pattern.compile("\\[(MEMO|ALICE):\\s*([^\\]]+)\\]").matcher(out);
        String command = null;
        while (m.find()) {
            if (m.group(1).equals("ALICE")) command = m.group(2);
            else if (!get(c, "memory").contains(m.group(2))) {
                String all = (get(c, "memory") + "\n" + m.group(2)).trim();
                put(c, "memory", all.substring(Math.max(0, all.length() - 3000)));
            }
        }
        String text = m.replaceAll("").replaceAll("[*#`]", "").trim();
        history.put(user).put(new JSONObject().put("role", "assistant").put("content", text));
        while (history.length() > 12) history.remove(0);
        if (!text.isEmpty()) say(c, text);
        if (command != null) {
            if (!text.isEmpty()) Thread.sleep(Math.min(30000, 1000 + text.length() * 75L));
            station(c, new JSONObject().put("command", "sendText").put("text", command));
        }
        return text.isEmpty() ? "Выполняю." : text;
    }
}
