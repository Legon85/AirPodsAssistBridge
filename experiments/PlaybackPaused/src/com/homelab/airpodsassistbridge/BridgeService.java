package com.homelab.airpodsassistbridge;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.session.*;
import android.os.*;
import android.view.KeyEvent;
import android.util.Log;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

public class BridgeService extends Service {
    private static final String TAG = "APB";
    private static final long PRIORITY_WATCHDOG_MS = 1000L;
    private static final long PRIORITY_DEBOUNCE_MS = 150L;
    private static final long PRIORITY_VERIFY_MS = 400L;
    private static final long AUDIO_HEALTH_WATCHDOG_MS = 2000L;
    private static final long AUDIO_WRITE_STALL_MS = 6000L;
    private static final long AUDIO_RECOVERY_BACKOFF_MS = 5000L;

    private MediaSession session;
    private AudioTrack silent;
    private Thread audioThread;
    private volatile long lastSilentWriteElapsed;
    private long lastAudioRecoveryElapsed;
    private int audioRecoveryFailures;
    private boolean audioRecoveryInProgress;
    private volatile boolean running;
    private boolean automaticSession;
    private MediaSessionManager manager;
    private AudioManager audioManager;
    private AudioManager.OnModeChangedListener audioModeListener;
    private MediaSessionManager.OnMediaKeyEventSessionChangedListener mediaKeySessionListener;
    private MediaSessionManager.OnActiveSessionsChangedListener activeSessionsListener;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final String channel = "airpods_bridge_test";

    private boolean priorityRefreshPending;
    private boolean priorityRestartInProgress;
    private boolean sawFirstSessionsCallback;
    private boolean sawFirstAudioModeCallback;
    private int lastAudioMode = AudioManager.MODE_NORMAL;
    private int priorityRetryCount;
    private long lastPriorityRefreshElapsed;
    private Set<String> lastForeignSessionPackages = new HashSet<>();

    // The MacroDroid watchdog signals when Assist actually closes or is dismissed.
    private static volatile BridgeService runningInstance;
    private boolean assistResumePending;
    private boolean assistResumeUserOverride;
    private String assistResumePackage;
    private String assistResumeMediaId;
    private String assistResumeTitle;
    private String assistResumeArtist;
    private long assistResumePosition;

    private final Runnable priorityWatchdog = new Runnable() {
        @Override public void run() {
            if (!running) return;
            String owner = currentMediaKeyOwner();
            if (owner != null && !owner.isEmpty() && !getPackageName().equals(owner)) {
                requestPriorityRefresh("watchdog owner=" + owner);
            }
            handler.postDelayed(this, PRIORITY_WATCHDOG_MS);
        }
    };

    private final Runnable audioHealthWatchdog = new Runnable() {
        @Override public void run() {
            if (!running) return;
            checkSilentAudioHealth();
            handler.postDelayed(this, AUDIO_HEALTH_WATCHDOG_MS);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    // This is process-local runtime state, unlike SharedPreferences which survive a reboot.
    public static boolean isRunningNow() {
        BridgeService instance = runningInstance;
        return instance != null && instance.running;
    }

    /** Disconnect callbacks can only stop a service they started automatically. */
    public static void stopAutomaticIfRunning(Context context) {
        BridgeService instance = runningInstance;
        if (instance != null && instance.running && instance.automaticSession) {
            context.stopService(new Intent(context, BridgeService.class));
        }
    }

    public static void notifyAssistFinished() {
        BridgeService service = runningInstance;
        if (service == null) {
            Log.w(TAG, "Assist finished signal ignored: BridgeService is not running");
            return;
        }
        service.handler.post(service::resumeAfterAssist);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        runningInstance = this;
        if (intent != null && "STOP".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean autoRequested = intent != null && "AUTO_START".equals(intent.getAction());
        if (running) {
            // A user pressing START explicitly takes over control from auto mode.
            if (!autoRequested) automaticSession = false;
            return automaticSession ? START_NOT_STICKY : START_STICKY;
        }
        automaticSession = autoRequested;

        try {
            createNotification();
            manager = (MediaSessionManager)getSystemService(MEDIA_SESSION_SERVICE);

            running = true;
            session = createMediaSession();
            startSilence();
            registerPriorityListeners();
            handler.removeCallbacks(audioHealthWatchdog);
            handler.postDelayed(audioHealthWatchdog, AUDIO_HEALTH_WATCHDOG_MS);

            getSharedPreferences("bridge", 0).edit().putBoolean("on", true).apply();
            String owner = currentMediaKeyOwner();
            update("Service started; media key owner=" + owner);
            Log.i(TAG, "Bridge started; silent AudioTrack active; media key owner=" + owner);
        } catch (Exception e) {
            Log.e(TAG, "startup error", e);
            stopSelf();
            return START_NOT_STICKY;
        }
        return automaticSession ? START_NOT_STICKY : START_STICKY;
    }

    private MediaSession createMediaSession() {
        MediaSession s = new MediaSession(this, "AirPods_Assist_Bridge");
        s.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS |
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        s.setCallback(new Buttons());

        PlaybackState state = new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE |
                        PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT |
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                // The silent AudioTrack is genuinely started. Keep the published state
                // consistent with that active playback configuration.
                .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .build();
        s.setPlaybackState(state);
        s.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "AirPods Assist Bridge")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Media button priority keeper")
                .build());
        s.setActive(true);
        return s;
    }

    private void createNotification() {
        NotificationManager nm = (NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(
                channel, "AirPods Assist Bridge", NotificationManager.IMPORTANCE_LOW));

        Intent stop = new Intent(this, BridgeService.class).setAction("STOP");
        PendingIntent stopIntent = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification n = new Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("AirPods Assist Bridge")
                .setContentText("Maintaining media-button routing")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_pause, "STOP", stopIntent).build())
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(19, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(19, n);
        }
    }

    private void startSilence() {
        if (silent != null) return;

        int rate = 16000;
        int size = AudioTrack.getMinBufferSize(rate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (size <= 0) throw new IllegalStateException("AudioTrack buffer size=" + size);
        if (size < 4096) size = 4096;
        final int bufferSize = size;

        final AudioTrack track = new AudioTrack(AudioManager.STREAM_MUSIC, rate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                bufferSize, AudioTrack.MODE_STREAM);
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            track.release();
            throw new IllegalStateException("AudioTrack failed to initialize");
        }

        try {
            track.play();
        } catch (Exception e) {
            try { track.release(); } catch (Exception ignored) {}
            throw e;
        }

        silent = track;
        lastSilentWriteElapsed = SystemClock.elapsedRealtime();
        audioRecoveryFailures = 0;
        updateAudioStatus("ACTIVE");

        Thread thread = new Thread(() -> {
            byte[] zeros = new byte[bufferSize];
            try {
                while (running && silent == track) {
                    int written = track.write(zeros, 0, zeros.length);
                    if (written < 0) {
                        Log.w(TAG, "silent AudioTrack write failed: " + written);
                        break;
                    }
                    if (written > 0) {
                        lastSilentWriteElapsed = SystemClock.elapsedRealtime();
                    }
                    Thread.sleep(60);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                Log.w(TAG, "silent AudioTrack stopped", e);
            } finally {
                if (running && silent == track) {
                    updateAudioStatus("DEGRADED");
                    Log.w(TAG, "silent AudioTrack writer exited unexpectedly");
                    handler.post(this::checkSilentAudioHealth);
                }
            }
        }, "AirPodsSilentKeepalive");
        thread.setDaemon(true);
        audioThread = thread;
        thread.start();
    }

    private void stopSilence() {
        AudioTrack oldTrack = silent;
        silent = null;

        Thread oldThread = audioThread;
        audioThread = null;
        if (oldThread != null) oldThread.interrupt();

        if (oldTrack != null) {
            try { oldTrack.pause(); } catch (Exception ignored) {}
            try { oldTrack.flush(); } catch (Exception ignored) {}
            try { oldTrack.stop(); } catch (Exception ignored) {}
            try { oldTrack.release(); } catch (Exception ignored) {}
        }

        if (oldThread != null && oldThread != Thread.currentThread()) {
            try { oldThread.join(150); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lastSilentWriteElapsed = 0L;
        if (!audioRecoveryInProgress) updateAudioStatus("STOPPED");
    }

    private void checkSilentAudioHealth() {
        if (!running || priorityRestartInProgress || audioRecoveryInProgress) return;

        AudioTrack track = silent;
        Thread writer = audioThread;
        String reason = null;

        if (track == null) {
            reason = "AudioTrack missing";
        } else if (writer == null || !writer.isAlive()) {
            reason = "AudioTrack writer thread stopped";
        } else {
            try {
                if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                    reason = "AudioTrack is not initialized";
                } else if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                    reason = "AudioTrack is not playing";
                } else if (lastSilentWriteElapsed == 0L ||
                        SystemClock.elapsedRealtime() - lastSilentWriteElapsed > AUDIO_WRITE_STALL_MS) {
                    reason = "AudioTrack writes stalled";
                }
            } catch (Exception e) {
                reason = "AudioTrack health check failed: " + e.getClass().getSimpleName();
            }
        }

        if (reason == null) {
            audioRecoveryFailures = 0;
            return;
        }

        long now = SystemClock.elapsedRealtime();
        if (lastAudioRecoveryElapsed > 0L &&
                now - lastAudioRecoveryElapsed < AUDIO_RECOVERY_BACKOFF_MS) {
            return;
        }

        lastAudioRecoveryElapsed = now;
        audioRecoveryInProgress = true;
        updateAudioStatus("RECOVERING");
        Log.w(TAG, "silent AudioTrack unhealthy: " + reason + "; restarting keepalive");

        try {
            stopSilence();
            startSilence();
            audioRecoveryFailures = 0;
            updateAudioStatus("ACTIVE");
            update("Audio keepalive recovered");
            Log.i(TAG, "silent AudioTrack recovery succeeded");
        } catch (Exception e) {
            audioRecoveryFailures++;
            updateAudioStatus("ERROR (" + audioRecoveryFailures + ")");
            update("Audio keepalive recovery failed: " + e.getClass().getSimpleName());
            Log.e(TAG, "silent AudioTrack recovery failed", e);
        } finally {
            audioRecoveryInProgress = false;
        }
    }

    private void updateAudioStatus(String value) {
        getSharedPreferences("bridge", 0).edit().putString("audio_status", value).apply();
        Log.i(TAG, "Audio keepalive status: " + value);
    }

    private void registerPriorityListeners() {
        if (manager == null) return;

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                mediaKeySessionListener = (packageName, token) -> {
                    Log.i(TAG, "media key session changed: " + packageName);
                    if (getPackageName().equals(packageName)) {
                        priorityRetryCount = 0;
                        update("Media button owner: Bridge");
                    } else {
                        requestPriorityRefresh("media key owner changed to " + packageName);
                    }
                };
                Executor mainExecutor = command -> handler.post(command);
                manager.addOnMediaKeyEventSessionChangedListener(
                        mainExecutor, mediaKeySessionListener);

                String owner = currentMediaKeyOwner();
                Log.i(TAG, "initial media key owner=" + owner);
                if (owner != null && !owner.isEmpty() && !getPackageName().equals(owner)) {
                    requestPriorityRefresh("initial owner=" + owner);
                }
            } catch (Exception e) {
                Log.w(TAG, "could not register media-key-session listener", e);
            }
        } else {
            Log.i(TAG, "Media-key-session listener requires Android 13+");
        }

        try {
            activeSessionsListener = controllers -> {
                Set<String> foreign = new HashSet<>();
                if (controllers != null) {
                    for (MediaController controller : controllers) {
                        String pkg = controller.getPackageName();
                        if (pkg != null && !pkg.isEmpty() && !getPackageName().equals(pkg)) {
                            foreign.add(pkg);
                        }
                    }
                }

                if (!sawFirstSessionsCallback) {
                    sawFirstSessionsCallback = true;
                    lastForeignSessionPackages = foreign;
                    Log.i(TAG, "initial foreign media sessions=" + foreign);
                    return;
                }

                if (!foreign.equals(lastForeignSessionPackages)) {
                    Set<String> previous = lastForeignSessionPackages;
                    lastForeignSessionPackages = foreign;
                    Log.i(TAG, "foreign media sessions changed: " + previous + " -> " + foreign);
                    requestPriorityRefresh("foreign sessions changed");
                }
            };
            manager.addOnActiveSessionsChangedListener(
                    activeSessionsListener, new ComponentName(this, MediaAccess.class));
        } catch (Exception e) {
            Log.w(TAG, "could not register active-sessions listener", e);
        }

        if (Build.VERSION.SDK_INT >= 31) {
            try {
                audioManager = (AudioManager)getSystemService(AUDIO_SERVICE);
                if (audioManager != null) {
                    lastAudioMode = audioManager.getMode();
                    audioModeListener = mode -> {
                        int previous = lastAudioMode;
                        lastAudioMode = mode;
                        if (!sawFirstAudioModeCallback) {
                            sawFirstAudioModeCallback = true;
                            Log.i(TAG, "initial audio mode=" + mode + "; ignored");
                            return;
                        }
                        if (mode == AudioManager.MODE_NORMAL &&
                                previous != AudioManager.MODE_NORMAL) {
                            Log.i(TAG, "audio mode returned to NORMAL");
                            requestPriorityRefresh("audio mode returned to NORMAL");
                        }
                    };
                    Executor mainExecutor = command -> handler.post(command);
                    audioManager.addOnModeChangedListener(mainExecutor, audioModeListener);
                }
            } catch (Exception e) {
                Log.w(TAG, "could not register audio-mode listener", e);
            }
        }

        handler.removeCallbacks(priorityWatchdog);
        handler.postDelayed(priorityWatchdog, PRIORITY_WATCHDOG_MS);
    }

    private String currentMediaKeyOwner() {
        if (manager == null || Build.VERSION.SDK_INT < 33) return null;
        try {
            return manager.getMediaKeyEventSessionPackageName();
        } catch (Exception e) {
            Log.w(TAG, "cannot read current media-key owner", e);
            return null;
        }
    }

    private void requestPriorityRefresh(String reason) {
        if (!running || priorityRefreshPending || priorityRestartInProgress) return;

        priorityRefreshPending = true;
        handler.postDelayed(() -> {
            priorityRefreshPending = false;
            if (!running || priorityRestartInProgress) return;

            String owner = currentMediaKeyOwner();
            if (owner == null || owner.isEmpty()) {
                Log.w(TAG, "priority refresh skipped: media-key owner unavailable");
                return;
            }
            if (getPackageName().equals(owner)) {
                priorityRetryCount = 0;
                return;
            }

            long now = SystemClock.elapsedRealtime();
            long sinceLast = now - lastPriorityRefreshElapsed;
            if (sinceLast < 800) {
                handler.postDelayed(() -> requestPriorityRefresh(reason), 800 - sinceLast);
                return;
            }

            performSoftRestart(reason + "; current owner=" + owner);
            lastPriorityRefreshElapsed = SystemClock.elapsedRealtime();

            handler.postDelayed(() -> {
                String after = currentMediaKeyOwner();
                Log.i(TAG, "priority verification: owner=" + after);
                if (getPackageName().equals(after)) {
                    priorityRetryCount = 0;
                    update("Media button owner: Bridge");
                } else {
                    priorityRetryCount++;
                    update("Priority retry " + priorityRetryCount + "; owner=" + after);
                    if (priorityRetryCount <= 4) {
                        requestPriorityRefresh("retry after " + reason);
                    }
                }
            }, PRIORITY_VERIFY_MS);
        }, PRIORITY_DEBOUNCE_MS);
    }

    private void performSoftRestart(String reason) {
        if (!running || priorityRestartInProgress) return;
        priorityRestartInProgress = true;

        try {
            // Publish a fresh active session first, then release the old one.
            MediaSession oldSession = session;
            MediaSession freshSession = createMediaSession();
            session = freshSession;

            if (oldSession != null) {
                try { oldSession.setActive(false); } catch (Exception ignored) {}
                try { oldSession.release(); } catch (Exception ignored) {}
            }

            // Recreate the silent player. A newly active audio playback moves this
            // app's UID to the front of Android's last-played audio UID list.
            stopSilence();
            startSilence();

            // Reassert the mediaPlayback foreground-service type without changing
            // audio focus or interrupting the real player's playback.
            createNotification();

            Log.i(TAG, "priority soft restart complete: " + reason);
        } catch (Exception e) {
            Log.e(TAG, "priority soft restart failed: " + reason, e);
        } finally {
            priorityRestartInProgress = false;
        }
    }

    private MediaController musicController() {
        try {
            if (manager == null) return null;
            List<MediaController> sessions = manager.getActiveSessions(
                    new ComponentName(this, MediaAccess.class));
            if (sessions == null || sessions.isEmpty()) return null;

            // Android returns active sessions in priority order (most important first).
            // Prefer the first actively playing external session; otherwise the first
            // paused/stopped session that can accept PLAY.
            MediaController firstPausedOrStopped = null;
            MediaController firstFallback = null;
            for (MediaController c : sessions) {
                if (c == null || getPackageName().equals(c.getPackageName())) continue;
                PlaybackState ps = c.getPlaybackState();
                if (ps == null) continue;

                long actions = ps.getActions();
                long controlMask = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE |
                        PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT |
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS;
                if ((actions & controlMask) == 0) continue;

                int state = ps.getState();
                Log.d(TAG, "media candidate package=" + c.getPackageName() +
                        " state=" + state + " actions=" + actions);

                if (state == PlaybackState.STATE_PLAYING) return c;
                if (firstPausedOrStopped == null &&
                        (state == PlaybackState.STATE_PAUSED ||
                         state == PlaybackState.STATE_STOPPED ||
                         state == PlaybackState.STATE_NONE)) {
                    firstPausedOrStopped = c;
                }
                if (firstFallback == null) firstFallback = c;
            }
            return firstPausedOrStopped != null ? firstPausedOrStopped : firstFallback;
        } catch (Exception e) {
            Log.w(TAG, "No media controller access", e);
            return null;
        }
    }

    private MediaController controllerForPackage(String packageName) {
        if (packageName == null || packageName.isEmpty() || manager == null) return null;
        try {
            List<MediaController> sessions = manager.getActiveSessions(
                    new ComponentName(this, MediaAccess.class));
            if (sessions == null) return null;
            for (MediaController c : sessions) {
                if (c != null && packageName.equals(c.getPackageName())) return c;
            }
        } catch (Exception e) {
            Log.w(TAG, "Cannot find media session for " + packageName, e);
        }
        return null;
    }

    private boolean sameAssistMediaItem(MediaController c) {
        MediaMetadata metadata = c.getMetadata();
        if (metadata == null) return assistResumeMediaId == null && assistResumeTitle == null;

        String currentId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        String currentTitle = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (assistResumeMediaId != null && currentId != null &&
                !assistResumeMediaId.equals(currentId)) return false;
        if (assistResumeTitle != null && currentTitle != null &&
                !assistResumeTitle.equals(currentTitle)) return false;
        return true;
    }

    private void clearAssistResumeSnapshot() {
        assistResumePending = false;
        assistResumeUserOverride = false;
        assistResumePackage = null;
        assistResumeMediaId = null;
        assistResumeTitle = null;
        assistResumeArtist = null;
        assistResumePosition = 0L;
    }

    private void resumeAfterAssist() {
        if (!assistResumePending) {
            Log.i(TAG, "Assist finished; no previously playing media to resume");
            return;
        }
        if (assistResumeUserOverride) {
            Log.i(TAG, "Assist return: resume cancelled by a media-button command during Assist");
            clearAssistResumeSnapshot();
            return;
        }

        final String packageName = assistResumePackage;
        final String title = assistResumeTitle;
        final long savedPosition = assistResumePosition;
        MediaController c = controllerForPackage(packageName);
        if (c == null) {
            Log.w(TAG, "Assist return: target media session is no longer active: " + packageName);
            clearAssistResumeSnapshot();
            return;
        }
        if (!sameAssistMediaItem(c)) {
            Log.i(TAG, "Assist return: media item changed; not resuming a different item");
            clearAssistResumeSnapshot();
            return;
        }

        PlaybackState ps = c.getPlaybackState();
        if (ps == null) {
            Log.w(TAG, "Assist return: target session has no PlaybackState");
            clearAssistResumeSnapshot();
            return;
        }
        int state = ps.getState();
        if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING) {
            Log.i(TAG, "Assist return: target already playing; no command sent");
            clearAssistResumeSnapshot();
            return;
        }
        if ((ps.getActions() & PlaybackState.ACTION_PLAY) == 0) {
            Log.w(TAG, "Assist return: target does not advertise ACTION_PLAY");
            clearAssistResumeSnapshot();
            return;
        }

        try {
            c.getTransportControls().play();
            Log.i(TAG, "Assist return: PLAY sent to " + packageName +
                    " title=" + title + " savedPosition=" + savedPosition +
                    " previousState=" + state);
            handler.postDelayed(() -> {
                MediaController after = controllerForPackage(packageName);
                PlaybackState afterState = after == null ? null : after.getPlaybackState();
                Log.i(TAG, "Assist resume verification: package=" + packageName +
                        " state=" + (afterState == null ? "no-session" : afterState.getState()));
            }, 1200L);
        } catch (Exception e) {
            Log.e(TAG, "Assist return: PLAY failed for " + packageName, e);
        } finally {
            clearAssistResumeSnapshot();
        }
    }

    private void capturePlaybackForAssist() {
        clearAssistResumeSnapshot();
        MediaController c = musicController();
        if (c == null) {
            Log.i(TAG, "Assist snapshot: no external media session");
            return;
        }
        PlaybackState ps = c.getPlaybackState();
        if (ps == null || (ps.getState() != PlaybackState.STATE_PLAYING &&
                           ps.getState() != PlaybackState.STATE_BUFFERING)) {
            Log.i(TAG, "Assist snapshot: media was not playing; no automatic resume");
            return;
        }

        MediaMetadata metadata = c.getMetadata();
        assistResumePackage = c.getPackageName();
        assistResumeMediaId = metadata == null ? null :
                metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        assistResumeTitle = metadata == null ? null :
                metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        assistResumeArtist = metadata == null ? null :
                metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
        assistResumePosition = ps.getPosition();
        assistResumePending = true;
        assistResumeUserOverride = false;

        try {
            c.getTransportControls().pause();
            Log.i(TAG, "Assist snapshot: paused " + assistResumePackage +
                    " title=" + assistResumeTitle + " position=" + assistResumePosition +
                    "; resume is pending until Assist closes");
        } catch (Exception e) {
            Log.e(TAG, "Assist snapshot: could not pause " + assistResumePackage, e);
            clearAssistResumeSnapshot();
        }
    }

    private void update(String value) {
        getSharedPreferences("bridge", 0).edit().putString("last", value).apply();
        Log.i(TAG, value);
    }

    private void music(boolean next, int playMode) {
        MediaController c = musicController();
        if (c == null) {
            update("No external media session found");
            return;
        }

        PlaybackState before = c.getPlaybackState();
        long actions = before == null ? 0L : before.getActions();
        int beforeState = before == null ? -1 : before.getState();
        String packageName = c.getPackageName();

        try {
            MediaController.TransportControls controls = c.getTransportControls();
            String command;
            if (next) {
                if ((actions & PlaybackState.ACTION_SKIP_TO_NEXT) == 0) {
                    update("NEXT unsupported by " + packageName + " (state=" + beforeState + ")");
                    return;
                }
                controls.skipToNext();
                command = "NEXT";
            } else {
                boolean playing = before != null &&
                        (beforeState == PlaybackState.STATE_PLAYING ||
                         beforeState == PlaybackState.STATE_BUFFERING);
                boolean shouldPlay = playMode == 1 || (playMode != 2 && !playing);
                if (shouldPlay) {
                    if ((actions & PlaybackState.ACTION_PLAY) == 0) {
                        update("PLAY unsupported by " + packageName + " (state=" + beforeState + ")");
                        return;
                    }
                    controls.play();
                    command = "PLAY";
                } else {
                    if ((actions & PlaybackState.ACTION_PAUSE) == 0) {
                        update("PAUSE unsupported by " + packageName + " (state=" + beforeState + ")");
                        return;
                    }
                    controls.pause();
                    command = "PAUSE";
                }
            }
            update("Music " + command + " sent to " + packageName +
                    " (beforeState=" + beforeState + ", actions=" + actions + ")");
            handler.postDelayed(() -> {
                MediaController after = controllerForPackage(packageName);
                PlaybackState afterState = after == null ? null : after.getPlaybackState();
                Log.i(TAG, "music verification package=" + packageName +
                        " state=" + (afterState == null ? "no-session" : afterState.getState()));
            }, 700L);
        } catch (Exception e) {
            update("Music command failed: " + e.getClass().getSimpleName());
        }
    }

    private void assist() {
        if (!assistResumePending) capturePlaybackForAssist();

        Intent i = new Intent("com.homelab.airpodsassistbridge.REQUEST_ASSIST");
        i.setPackage("com.arlosoft.macrodroid");
        sendBroadcast(i);
        update("Assist requested -> MacroDroid");
    }

    private void handle(int code) {
        boolean singleAssist = getSharedPreferences("bridge", 0)
                .getBoolean("assist_single", false);
        Log.i(TAG, "handle keyCode=" + code + " assist_single=" + singleAssist);

        boolean playbackCommand = code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                code == KeyEvent.KEYCODE_HEADSETHOOK ||
                code == KeyEvent.KEYCODE_MEDIA_PLAY ||
                code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                code == KeyEvent.KEYCODE_MEDIA_NEXT ||
                (singleAssist && code == KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        if (assistResumePending && playbackCommand) {
            assistResumeUserOverride = true;
            Log.i(TAG, "Assist resume cancelled by user media command keyCode=" + code);
        }

        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                if (singleAssist) assist(); else music(false, 0);
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (singleAssist) assist(); else music(false, 1);
                break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                // Bridge remains STATE_PLAYING to retain media-key priority. Some
                // Bluetooth headsets/ROMs therefore deliver PAUSE for a physical
                // play/pause click even while the real player is already paused.
                // Treat this as a toggle against the external player's real state.
                if (singleAssist) assist(); else music(false, 0);
                break;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                if (singleAssist) music(false, 0); else music(true, 0);
                break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (singleAssist) music(true, 0); else assist();
                break;
            default:
                update("Unhandled button: " + code);
        }
    }

    private class Buttons extends MediaSession.Callback {
        @Override public boolean onMediaButtonEvent(Intent intent) {
            KeyEvent event = intent == null ? null :
                    (KeyEvent)intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (event != null) {
                Log.i(TAG, "media button event action=" + event.getAction() +
                        " keyCode=" + event.getKeyCode() +
                        " repeat=" + event.getRepeatCount() +
                        " eventTime=" + event.getEventTime() +
                        " downTime=" + event.getDownTime() +
                        " deviceId=" + event.getDeviceId() +
                        " source=" + event.getSource() +
                        " owner=" + currentMediaKeyOwner());
                if (event.getAction() == KeyEvent.ACTION_DOWN &&
                        event.getRepeatCount() == 0) {
                    handle(event.getKeyCode());
                }
                return true;
            }
            return super.onMediaButtonEvent(intent);
        }

        @Override public void onPlay() {
            Log.i(TAG, "onPlay callback");
            handle(KeyEvent.KEYCODE_MEDIA_PLAY);
        }
        @Override public void onPause() {
            Log.i(TAG, "onPause callback");
            handle(KeyEvent.KEYCODE_MEDIA_PAUSE);
        }
        @Override public void onSkipToNext() {
            handle(KeyEvent.KEYCODE_MEDIA_NEXT);
        }
        @Override public void onSkipToPrevious() {
            handle(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        }
    }

    @Override public void onDestroy() {
        if (runningInstance == this) runningInstance = null;
        automaticSession = false;
        running = false;
        handler.removeCallbacksAndMessages(null);

        if (manager != null) {
            if (Build.VERSION.SDK_INT >= 33 && mediaKeySessionListener != null) {
                try { manager.removeOnMediaKeyEventSessionChangedListener(mediaKeySessionListener); }
                catch (Exception ignored) {}
            }
            if (activeSessionsListener != null) {
                try { manager.removeOnActiveSessionsChangedListener(activeSessionsListener); }
                catch (Exception ignored) {}
            }
        }

        if (Build.VERSION.SDK_INT >= 31 && audioManager != null && audioModeListener != null) {
            try { audioManager.removeOnModeChangedListener(audioModeListener); }
            catch (Exception ignored) {}
        }

        stopSilence();

        if (session != null) {
            try { session.setActive(false); } catch (Exception ignored) {}
            try { session.release(); } catch (Exception ignored) {}
            session = null;
        }

        getSharedPreferences("bridge", 0).edit().putBoolean("on", false).apply();
        Log.i(TAG, "Stopped; media session released");
        super.onDestroy();
    }
}