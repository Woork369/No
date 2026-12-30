package app.golos;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.*;
import android.speech.*;
import java.util.ArrayList;

/** Постоянное прослушивание: имя, затем свободный разговор, потом снова ожидание. */
public class ListenService extends Service implements RecognitionListener {
    static volatile boolean running;
    static volatile String status = "", heardText = "";
    private static final long TALK = 10000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable again = this::listen;
    private SpeechRecognizer rec;
    private PowerManager.WakeLock lock;
    private ToneGenerator tone;
    private NotificationManager nm;
    private long awakeUntil;
    private boolean busy, cued, startedAwake;
    private String lastAnswer = "";

    private final Runnable expire = () -> {
        if (awakeUntil == 0 || busy) return;
        sleep();
        if (rec != null) rec.cancel();
        schedule(300);
    };

    @Override public int onStartCommand(Intent in, int flags, int startId) {
        if (in == null || "stop".equals(in.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (running) return START_NOT_STICKY;
        nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("listen", "Прослушивание", NotificationManager.IMPORTANCE_LOW));
        if (Build.VERSION.SDK_INT >= 30) startForeground(1, note("Жду имя"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else startForeground(1, note("Жду имя"));
        running = true;
        status = "Жду имя";
        heardText = "";
        try { tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 80); } catch (RuntimeException ignored) {}
        lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "golos:listen");
        lock.acquire();
        listen();
        return START_NOT_STICKY;
    }

    private Notification note(String text) {
        PendingIntent stop = PendingIntent.getService(this, 0,
            new Intent(this, ListenService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "listen").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(text).setContentText("Микрофон включён. Нажми, чтобы выключить")
            .setContentIntent(stop).setOngoing(true).build();
    }
    private void show(String s) {
        if (!running || s.equals(status)) return;
        status = s;
        nm.notify(1, note(s));
    }
    private void beep(int type) { if (tone != null) tone.startTone(type, 150); }
    private void schedule(long delay) {
        main.removeCallbacks(again);
        if (running && !busy && awakeUntil > 0) {
            main.removeCallbacks(expire);
            main.postDelayed(expire, Math.max(300, awakeUntil - System.currentTimeMillis()));
        }
        if (running) main.postDelayed(again, delay);
    }

    /** Конец диалога: сигнал и снова ждём имя. */
    private void sleep() {
        awakeUntil = 0;
        main.removeCallbacks(expire);
        beep(ToneGenerator.TONE_PROP_BEEP2);
        show("Жду имя");
    }

    private void listen() {
        if (!running || busy) return;
        if (awakeUntil > 0 && System.currentTimeMillis() >= awakeUntil) sleep();
        show(awakeUntil > 0 ? "Слушаю вас" : "Жду имя");
        if (rec == null) {
            rec = SpeechRecognizer.createSpeechRecognizer(this);
            rec.setRecognitionListener(this);
        }
        cued = false;
        startedAwake = awakeUntil > 0;
        rec.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5));
    }

    /** Сигнал сразу, как только прозвучало имя, не дожидаясь конца фразы. */
    @Override public void onPartialResults(Bundle b) {
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (busy || cued || startedAwake || list == null || list.isEmpty()) return;
        if (Core.afterName(list.get(0), Core.get(this, "name")) != null) {
            cued = true;
            beep(ToneGenerator.TONE_PROP_ACK);
            show("Слушаю вас");
        }
    }

    @Override public void onResults(Bundle b) {
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (busy) return;
        if (list == null || list.isEmpty()) { schedule(150); return; }
        heardText = list.get(0);
        String q = null;
        for (String variant : list) {
            q = Core.afterName(variant, Core.get(this, "name"));
            if (q != null) break;
        }
        if (q == null) {
            String said = Core.simple(list.get(0));
            boolean echo = said.length() > 8 && lastAnswer.contains(said);
            if (!startedAwake || echo || said.startsWith("алиса")) { schedule(150); return; }
            q = said;
        }
        if (q.matches("(стоп|хватит|пока|спасибо|отбой)( .*)?") && q.split(" ").length <= 2) {
            sleep();
            new Thread(() -> { try { Core.command(this, "стоп"); } catch (Exception ignored) {} }).start();
            schedule(300);
            return;
        }
        answer(q);
    }

    private void answer(String q) {
        busy = true;
        main.removeCallbacks(expire);
        rec.cancel();
        if (!cued) beep(ToneGenerator.TONE_PROP_ACK);
        show(q.isEmpty() ? "Отвечаю" : "Думаю…");
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (!busy || !running) return;
                if (Core.searching) show("Ищу в интернете…");
                main.postDelayed(this, 200);
            }
        }, 200);
        new Thread(() -> {
            String said = "", error = null;
            try {
                if ("1".equals(Core.get(this, "flash"))) try { Core.flash(this); } catch (Exception ignored) {}
                if (q.isEmpty()) { said = "Да?"; Core.say(this, said); }
                else said = Core.ask(this, q);
                if (said != null) Core.waitIdle(said.length());
            } catch (Exception e) { error = String.valueOf(e.getMessage()); }
            String result = said, problem = error;
            main.post(() -> {
                busy = false;
                if (!running) return;
                if (result == null) sleep();
                else {
                    lastAnswer = Core.simple(result);
                    awakeUntil = System.currentTimeMillis() + TALK;
                    main.postDelayed(expire, TALK);
                }
                if (problem != null) { heardText = "Ошибка: " + problem; beep(ToneGenerator.TONE_PROP_NACK); }
                schedule(100);
            });
        }).start();
    }

    @Override public void onError(int error) {
        if (busy) return;
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) { schedule(150); return; }
        if (rec != null) rec.destroy();
        rec = null;
        schedule(1000);
    }
    @Override public void onDestroy() {
        running = false;
        status = "";
        main.removeCallbacksAndMessages(null);
        if (rec != null) rec.destroy();
        if (tone != null) tone.release();
        if (lock != null && lock.isHeld()) lock.release();
    }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onReadyForSpeech(Bundle b) {}
    @Override public void onBeginningOfSpeech() { main.removeCallbacks(expire); }
    @Override public void onRmsChanged(float v) {}
    @Override public void onBufferReceived(byte[] b) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onEvent(int t, Bundle b) {}
}
