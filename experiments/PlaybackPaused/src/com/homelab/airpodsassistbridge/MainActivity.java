package com.homelab.airpodsassistbridge;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import java.util.regex.Pattern;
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
    private static final int AIRPODS_ASSOCIATION_REQUEST = 4102;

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
        button("1. Доступ к медиасессиям (Android)", v -> {
            startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
        });
        button("Режим A: 1x Assist / 2x Play-Pause / 3x Next", v -> { getSharedPreferences("bridge",0).edit().putBoolean("assist_single",true).apply(); refresh(); });
        button("Режим B: 1x Play-Pause / 2x Next / 3x Assist", v -> { getSharedPreferences("bridge",0).edit().putBoolean("assist_single",false).apply(); refresh(); });
        button("Автозапуск AirPods: привязать / включить", v -> requestAirPodsAssociation());
        button("Автозапуск AirPods: выключить", v -> {
            try {
                HeadsetAutoStart.disable(this);
                Toast.makeText(this, "Автозапуск выключен", Toast.LENGTH_SHORT).show();
            } catch (RuntimeException e) {
                Log.e("APB", "disable automatic start failed", e);
                Toast.makeText(this, "Ошибка отключения: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            refresh();
        });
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
        label("Priority Keeper: контролирует владельца медиакнопок и пытается восстановить приоритет MediaSession. Без root, HA-токена и фоновой записи микрофона.\n\n"
            + "Режим A: 1× Assist / 2× Play-Pause / 3× Next.\n"
            + "Режим B: 1× Play-Pause / 2× Next / 3× Assist.\n"
            + "В режиме B одиночное нажатие переключает реальное состояние плеера, включая PAUSE-события от AirPods.\n" + "Перед Assist Bridge запоминает и приостанавливает игравший плеер, затем возобновляет его после закрытия Assist.\n" + "Если плеер уже был на паузе, автоматического запуска не будет.\n" + "Реальные события зависят от того, какие MediaSession callbacks передаёт Android/Bluetooth.\n\n"
            + "Для передачи Play/Pause и Next настоящему плееру требуется доступ к медиасессиям. "
            + "Он выдаётся Android через разрешение доступа к уведомлениям и может раскрывать их содержимое приложению. "
            + "Без этого разрешения кнопка START не работает.\n\n"
            + "При любой проблеме с музыкой нажми STOP.", 15);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(layout);
        setContentView(scroll);
        refresh();
    }

    private void requestAirPodsAssociation() {
        if (!HeadsetAutoStart.supported(this)) {
            Toast.makeText(this, "Автозапуск по AirPods поддерживается на Android 16 с Companion Device Manager", Toast.LENGTH_LONG).show();
            return;
        }

        try {
            if (HeadsetAutoStart.associationExists(this)) {
                HeadsetAutoStart.enable(this);
                Toast.makeText(this, "Наблюдение за подключением AirPods включено", Toast.LENGTH_LONG).show();
                refresh();
                return;
            }

            CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
            if (cdm == null) throw new IllegalStateException("CompanionDeviceManager unavailable");

            BluetoothDeviceFilter filter = new BluetoothDeviceFilter.Builder()
                .setNamePattern(Pattern.compile("(?i).*AirPods.*"))
                .build();
            AssociationRequest request = new AssociationRequest.Builder()
                .addDeviceFilter(filter)
                .setSingleDevice(true)
                .build();

            cdm.associate(request, new CompanionDeviceManager.Callback() {
                @Override public void onAssociationPending(IntentSender sender) {
                    try {
                        startIntentSenderForResult(sender, AIRPODS_ASSOCIATION_REQUEST,
                            null, 0, 0, 0);
                    } catch (IntentSender.SendIntentException e) {
                        Log.e("APB", "companion association UI could not open", e);
                        Toast.makeText(MainActivity.this, "Не удалось открыть выбор AirPods", Toast.LENGTH_LONG).show();
                    }
                }

                @Override public void onAssociationCreated(AssociationInfo info) {
                    saveAssociationAndObserve(info);
                }

                @Override public void onFailure(CharSequence errorMessage) {
                    Log.w("APB", "companion association rejected: " + errorMessage);
                    Toast.makeText(MainActivity.this, "Привязка не завершена: " + errorMessage,
                        Toast.LENGTH_LONG).show();
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (RuntimeException e) {
            Log.e("APB", "companion association failed", e);
            Toast.makeText(this, "Не удалось включить автозапуск: " + e.getMessage(),
                Toast.LENGTH_LONG).show();
        }
    }

    private void saveAssociationAndObserve(AssociationInfo info) {
        if (info == null) return;
        if (HeadsetAutoStart.enabled(this)
                && HeadsetAutoStart.associationId(this) == info.getId()) {
            refresh();
            return;
        }
        try {
            HeadsetAutoStart.associateAndEnable(this, info);
            Toast.makeText(this, "AirPods связаны с Bridge: автозапуск включён",
                Toast.LENGTH_LONG).show();
        } catch (RuntimeException e) {
            Log.e("APB", "could not observe associated AirPods", e);
            Toast.makeText(this, "Не удалось включить наблюдение: " + e.getMessage(),
                Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != AIRPODS_ASSOCIATION_REQUEST) return;
        if (resultCode != RESULT_OK || data == null || Build.VERSION.SDK_INT < 33) {
            refresh();
            return;
        }
        AssociationInfo info = data.getParcelableExtra(
            CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo.class);
        saveAssociationAndObserve(info);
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
            + "\nАвтозапуск AirPods: " + (HeadsetAutoStart.enabled(this)
                ? HeadsetAutoStart.observation(this)
                : "OFF")
            + "\nПоследнее сохранённое событие (история): " + last);
    }

    @Override protected void onResume() {
        super.onResume();
        if (status != null) refresh();
    }
}
