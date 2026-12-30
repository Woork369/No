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

    static String rates() throws Exception {
        JSONObject r = new JSONObject(get("https://open.er-api.com/v6/latest/USD")).getJSONObject("rates");
        double rub = r.getDouble("RUB");
        return String.format(java.util.Locale.FRANCE, "Доллар %.2f рубля, евро %.2f рубля.", rub, rub / r.getDouble("EUR"));
    }

    private static String titles(String url, int max) throws Exception {
        Matcher m = Pattern.compile("(?s)<item><title>(.*?)</title>").matcher(get(url));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < max && m.find(); i++)
            out.append(m.group(1).replace("&quot;", "\"").replace("&amp;", "&").replace("&#39;", "'")).append(". ");
        return out.toString();
    }
    static String news() throws Exception { return titles("https://news.google.com/rss?hl=ru&gl=RU&ceid=RU:ru", 3); }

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

    /** Команды, которым не нужна нейросеть. null = это не сюда. */
    static String local(Context c, String s) throws Exception {
        if (s.equals("повтори")) return last.isEmpty() ? "Пока нечего повторять." : last;
        if (s.matches("(какая )?(сейчас )?погода( на улице| сегодня| сейчас)?")) return weather(Core.get(c, "city"));
        if (s.matches("(какой )?курс( валют| доллара| евро)?( сегодня)?")) return rates();
        if (s.matches("(расскажи |какие )?(последние )?новости( сегодня)?")) return news();
        if (s.equals("доброе утро")) {
            StringBuilder b = new StringBuilder("Доброе утро! ");
            try { b.append(weather(Core.get(c, "city"))); } catch (Exception ignored) {}
            if (!Core.get(c, "shop").isEmpty()) b.append(" В списке покупок: ").append(Core.get(c, "shop").replace("\n", ", ")).append(".");
            try { b.append(" Новости: ").append(news()); } catch (Exception ignored) {}
            return b.toString();
        }
        Matcher m = Pattern.compile("добавь в (список )?(покупок |покупки )?(.+)").matcher(s);
        if (m.matches() && (m.group(1) != null || m.group(2) != null)) {
            Core.put(c, "shop", (Core.get(c, "shop") + "\n" + m.group(3)).trim());
            return "Добавил: " + m.group(3);
        }
        if (s.matches("(что (в )?|прочитай )(моем )?спис[а-я]+( покупок)?"))
            return Core.get(c, "shop").isEmpty() ? "Список пуст." : "В списке: " + Core.get(c, "shop").replace("\n", ", ");
        if (s.matches("очисти список( покупок)?")) { Core.put(c, "shop", ""); return "Список очищен."; }
        if (s.startsWith("запомни ")) {
            Core.put(c, "memory", (Core.get(c, "memory") + "\n" + s.substring(8)).trim());
            return "Запомнил.";
        }
        m = Pattern.compile("напомни( мне)? через (\\d+ )?(секунд|минут|час)[а-я]*( .+)?").matcher(s);
        if (m.matches()) {
            long n = m.group(2) == null ? 1 : Long.parseLong(m.group(2).trim());
            TimeUnit unit = m.group(3).equals("час") ? TimeUnit.HOURS : m.group(3).equals("минут") ? TimeUnit.MINUTES : TimeUnit.SECONDS;
            String what = m.group(4) == null ? "время вышло" : m.group(4).trim();
            Context app = c.getApplicationContext();
            TIMERS.schedule(() -> { try { Core.say(app, "Напоминаю: " + what); } catch (Exception ignored) {} }, n, unit);
            return "Хорошо, напомню.";
        }
        return null;
    }
    static void remember(String answer) { last = answer; }
}
