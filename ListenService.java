package app.golos;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.speech.*;
import java.util.ArrayList;

/** Постоянное прослушивание. Работает только после включения, всегда с уведомлением. */
public class ListenService extends Service implements RecognitionListener {
    static volatile boolean running;
    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer rec;
    private PowerManager.WakeLock lock;
    private long quiet;
    private boolean busy;

    @Override public int onStartCommand(Intent in, int flags, int startId) {
        if (in == null || "stop".equals(in.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (running) return START_NOT_STICKY;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("listen", "Прослушивание", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
            new Intent(this, ListenService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "listen").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Микрофон включён").setContentText("Нажми, чтобы выключить").setContentIntent(stop).setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 30) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else startForeground(1, n);
        running = true;
        lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "golos:listen");
        lock.acquire();
        listen();
        return START_NOT_STICKY;
    }

    private void listen() {
        if (!running) return;
        if (busy || System.currentTimeMillis() < quiet) { main.postDelayed(this::listen, 500); return; }
        if (rec != null) rec.destroy();
        rec = SpeechRecognizer.createSpeechRecognizer(this);
        rec.setRecognitionListener(this);
        rec.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU"));
    }

    @Override public void onResults(Bundle b) {
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        String name = Core.get(this, "name").toLowerCase().replace('ё', 'е');
        String heard = list == null || list.isEmpty() ? "" : list.get(0).toLowerCase().replace('ё', 'е');
        int i = heard.indexOf(name);
        if (i >= 0 && !name.isEmpty()) {
            String q = heard.substring(i + name.length()).trim();
            busy = true;
            new Thread(() -> {
                String said = "";
                try { said = Core.ask(this, q.isEmpty() ? "привет" : q); } catch (Exception ignored) {}
                String s = said;
                main.post(() -> { busy = false; quiet = System.currentTimeMillis() + 1500 + s.length() * 75L; });
            }).start();
        }
        main.postDelayed(this::listen, 400);
    }
    @Override public void onError(int error) { main.postDelayed(this::listen, 1500); }
    @Override public void onDestroy() {
        running = false;
        main.removeCallbacksAndMessages(null);
        if (rec != null) rec.destroy();
        if (lock != null && lock.isHeld()) lock.release();
    }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onReadyForSpeech(Bundle b) {}
    @Override public void onBeginningOfSpeech() {}
    @Override public void onRmsChanged(float v) {}
    @Override public void onBufferReceived(byte[] b) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onPartialResults(Bundle b) {}
    @Override public void onEvent(int t, Bundle b) {}
}
