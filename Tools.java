package app.golos;

import android.content.Context;
import java.net.URLEncoder;
import java.util.concurrent.*;
import java.util.regex.*;
import okhttp3.*;
import org.json.*;

/** Интернет и полезные функции. */
final class Tools {
    private static final OkHttpClient WEB = new OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build();
    private static final ScheduledExecutorService TIMERS = Executors.newSingleThreadScheduledExecutor();
    private static volatile String last = "";

    private static String get(String url) throws Exception {
        try (Response r = WEB.newCall(new Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 golos").build()).execute()) {
            if (!r.isSuccessful()) throw new Exception("сайт ответил " + r.code());
            return r.body().string();
        }
    }
    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    static String weather(String city) throws Exception {
        if (city.trim().isEmpty()) return "Укажите город на вкладке «Обо мне».";
        JSONArray found = new JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?count=1&language=ru&name=" + enc(city.trim()))).optJSONArray("results");
        if (found == null) return "Не нашёл такой город.";
        JSONObject p = found.getJSONObject(0);
        JSONObject w = new JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=" + p.getDouble("latitude")
            + "&longitude=" + p.getDouble("longitude") + "&current=temperature_2m&timezone=auto"
            + "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"));
        JSONObject d = w.getJSONObject("daily");
        String[] day = {"Сегодня", "Завтра"};
        StringBuilder out = new StringBuilder(p.getString("name") + ": сейчас " + Math.round(w.getJSONObject("current").getDouble("temperature_2m")) + " градусов.");
        for (int i = 0; i < 2; i++)
            out.append(" ").append(day[i]).append(" от ").append(Math.round(d.getJSONArray("temperature_2m_min").getDouble(i)))
               .append(" до ").append(Math.round(d.getJSONArray("temperature_2m_max").getDouble(i)))
               .append(", осадки ").append(d.getJSONArray("precipitation_probability_max").optInt(i)).append(" процентов.");
        return out.toString();
    }

    private static String titles(String url, int max) throws Exception {
        Matcher m = Pattern.compile("(?s)<item><title>(.*?)</title>").matcher(get(url));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < max && m.find(); i++)
            out.append(m.group(1).replace("&quot;", "\"").replace("&amp;", "&").replace("&#39;", "'")).append(". ");
        return out.toString();
    }
    /** Поиск: новости, Википедия и поисковик. Что ответит, то и берём. */
    static String search(String q) {
        StringBuilder out = new StringBuilder();
        try { out.append(titles("https://news.google.com/rss/search?hl=ru&gl=RU&ceid=RU:ru&q=" + enc(q), 5)); } catch (Exception ignored) {}
        try {
            JSONObject pages = new JSONObject(get("https://ru.wikipedia.org/w/api.php?action=query&format=json&generator=search&gsrlimit=2"
                + "&prop=extracts&exintro=1&explaintext=1&exlimit=2&gsrsearch=" + enc(q))).getJSONObject("query").getJSONObject("pages");
            for (java.util.Iterator<String> i = pages.keys(); i.hasNext();) {
                String e = pages.getJSONObject(i.next()).optString("extract");
                out.append("\n").append(e, 0, Math.min(700, e.length()));
            }
        } catch (Exception ignored) {}
        try {
            Matcher m = Pattern.compile("(?s)class=\"result__snippet\"[^>]*>(.*?)</a>").matcher(get("https://html.duckduckgo.com/html/?q=" + enc(q)));
            for (int i = 0; i < 4 && m.find(); i++) out.append("\n").append(m.group(1).replaceAll("<[^>]+>", ""));
        } catch (Exception ignored) {}
        return out.toString();
    }

    /** Напоминание произнесёт колонка. */
    static void remind(Context c, long minutes, String text) {
        Context app = c.getApplicationContext();
        TIMERS.schedule(() -> { try { Core.say(app, "Напоминаю: " + text); } catch (Exception ignored) {} }, minutes, TimeUnit.MINUTES);
    }

    /** Проверяет, какие источники доступны с этого телефона. */
    static String check() {
        String[][] sites = {{"Новости", "https://news.google.com/rss?hl=ru&gl=RU&ceid=RU:ru"},
            {"Википедия", "https://ru.wikipedia.org/w/api.php?action=query&format=json&meta=siteinfo"},
            {"Поисковик", "https://html.duckduckgo.com/html/?q=test"},
            {"Погода", "https://geocoding-api.open-meteo.com/v1/search?count=1&name=Paris"}};
        StringBuilder out = new StringBuilder();
        for (String[] x : sites) {
            try { get(x[1]); out.append(x[0]).append(": работает. "); }
            catch (Exception e) { out.append(x[0]).append(": нет. "); }
        }
        return out.toString();
    }
}
