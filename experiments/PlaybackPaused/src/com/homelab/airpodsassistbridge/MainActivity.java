package com.homelab.airpodsassistbridge;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.graphics.Color;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {
    private LinearLayout layout;
    private TextView status;

    public static boolean hasListener(Context c) {
        String enabled = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return enabled != null && enabled.contains(c.getPackageName() + "/" + MediaAccess.class.getName());
    }

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(30, 35, 30, 24);
        layout.setBackgroundColor(Color.rgb(20, 24, 31));
        label("AirPods Assist Bridge", 23);
        label("Priority Keeper: контролирует владельца медиакнопок и пытается восстановить приоритет MediaSession. Без root, HA-токена и фоновой записи микрофона.\n\n"
            + "Режим A: 1× Assist / 2× Play-Pause / 3× Next.\n"
            + "Режим B: 1× Play-Pause / 2× Next / 3× Assist.\n"
            + "В режиме B одиночное нажатие переключает реальное состояние плеера, включая PAUSE-события от AirPods.\n" + "Перед Assist Bridge запоминает и приостанавливает игравший плеер, затем возобновляет его после закрытия Assist.\n" + "Если плеер уже был на паузе, автоматического запуска не будет.\n" + "Реальные события зависят от того, какие MediaSession callbacks передаёт Android/Bluetooth.\n\n"
            + "Для передачи Play/Pause и Next настоящему плееру требуется доступ к медиасессиям. "
            + "Он выдаётся Android через разрешение доступа к уведомлениям и может раскрывать их содержимое приложению. "
            + "Без этого разрешения кнопка START не работает.\n\n"
            + "При любой проблеме с музыкой нажми STOP.", 15);
        button("1. Доступ к медиасессиям (Android)", v -> {
            startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
        });
        button("Режим A: 1x Assist / 2x Play-Pause / 3x Next", v -> { getSharedPreferences("bridge",0).edit().putBoolean("assist_single",true).apply(); refresh(); });
        button("Режим B: 1x Play-Pause / 2x Next / 3x Assist", v -> { getSharedPreferences("bridge",0).edit().putBoolean("assist_single",false).apply(); refresh(); });
        button("2. START — включить обработчик", v -> {
            if (!hasListener(this)) {
                android.widget.Toast.makeText(this, "Сначала разреши доступ к уведомлениям", android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            try {
                Intent i = new Intent(this, BridgeService.class);
                i.setAction("START");
                startForegroundService(i);
            } catch(Exception e) {
                android.util.Log.e("APB","start failed",e);
            }
            layout.postDelayed(this::refresh, 700);
        });
        button("STOP — вернуть обычную работу наушников", v -> {
            stopService(new Intent(this, BridgeService.class));
            layout.postDelayed(this::refresh, 500);
        });
        button("Тест: открыть Home Assistant Assist", v -> {
            try {
                Intent i = new Intent(Intent.ACTION_ASSIST);
                i.setPackage("io.homeassistant.companion.android");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch(Exception e) {
                android.util.Log.e("APB","assist failed",e);
            }
        });
        button("Обновить статус", v -> refresh());
        status = label("", 15);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(layout);
        setContentView(scroll);
        refresh();
    }

    private TextView label(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setPadding(4, 8, 4, 19);
        layout.addView(t);
        return t;
    }

    private void button(String title, View.OnClickListener f) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(false);
        b.setOnClickListener(f);
        layout.addView(b);
    }

    private void refresh() {
        if (status == null) return;
        boolean on = BridgeService.isRunningNow();
        boolean singleAssist = getSharedPreferences("bridge", 0).getBoolean("assist_single", false);
        String last = getSharedPreferences("bridge", 0).getString("last", "Событий пока нет");
        String audioStatus = on
            ? getSharedPreferences("bridge", 0).getString("audio_status", "UNKNOWN")
            : "STOPPED";
        status.setText("MediaSession access: " + (hasListener(this) ? "OK" : "НЕТ")
            + "\nРежим: " + (singleAssist ? "A — 1× Assist / 2× Play-Pause / 3× Next" : "B — 1× Play-Pause / 2× Next / 3× Assist")
            + "\nBridge: " + (on ? "ACTIVE" : "OFF")
            + "\nAudio keepalive: " + audioStatus
            + "\nПоследнее сохранённое событие (история): " + last);
    }

    @Override protected void onResume() {
        super.onResume();
        if (status != null) refresh();
    }
}
