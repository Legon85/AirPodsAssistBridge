#!/system/bin/sh
# Assist watchdog. Detects Assist activity exit and signals Bridge to restore prior playback.
set -u

lock="/data/local/tmp/assist-watchdog.lock"
if ! mkdir "$lock" 2>/dev/null; then
    oldpid="$(cat "$lock/pid" 2>/dev/null || true)"
    if [ -n "$oldpid" ] && kill -0 "$oldpid" 2>/dev/null; then exit 0; fi
    rm -f "$lock/pid" 2>/dev/null
    rmdir "$lock" 2>/dev/null
    mkdir "$lock" 2>/dev/null || exit 0
fi
echo "$$" > "$lock/pid"
trap 'rm -f "$lock/pid"; rmdir "$lock" 2>/dev/null' EXIT

uid="$(cmd package list packages -U 2>/dev/null | sed -n 's/^package:io\.homeassistant\.companion\.android uid:\([0-9][0-9]*\)$/\1/p' | head -n 1)"
[ -n "$uid" ] || exit 1

max=150
dry=0
[ -n "$(printenv MAX_SECONDS)" ] && max="$(printenv MAX_SECONDS)"
[ -n "$(printenv DRY_RUN)" ] && dry="$(printenv DRY_RUN)"
start="$(date +%s)"
lastbusy="$start"
i=0
seen_assist=0
finish_sent=0

send_finish() {
    [ "$finish_sent" -eq 1 ] && return
    if [ "$dry" = "1" ]; then
        echo "would broadcast com.homelab.airpodsassistbridge.ASSIST_FINISHED"
    else
        am broadcast -a com.homelab.airpodsassistbridge.ASSIST_FINISHED \
            -p com.homelab.airpodsassistbridge >/dev/null 2>&1
        log -t AssistWatchdog -p i "Bridge ASSIST_FINISHED broadcast sent" 2>/dev/null
    fi
    finish_sent=1
}

log -t AssistWatchdog -p i "start uid=$uid max=$max dry=$dry" 2>/dev/null

while [ "$i" -lt "$max" ]; do
    i=$((i + 1))
    now="$(date +%s)"
    elapsed=$((now - start))

    status="$(dumpsys audio | awk -v uid="$uid" '
      /rec (start|stop|update).*pack:io[.]homeassistant[.]companion[.]android/ { miclast=$0 }
      /AudioPlaybackConfiguration piid:/ && index($0,"u/pid:" uid "/") && /state:started/ && /USAGE_ASSISTANT/ { playing=1 }
      END {
        rec=(miclast ~ /rec (start|update)/) ? 1 : 0
        printf "%d %d",rec,playing+0
      }')"
    set -- $status
    mic="$1"
    playing="$2"
    if [ "$mic" -eq 1 ] || [ "$playing" -eq 1 ]; then
        lastbusy="$now"
    fi

    focus="$(dumpsys window | awk '/mCurrentFocus=/{if(!found){print;found=1}}')"
    case "$focus" in
       *io.homeassistant.companion.android*AssistActivity*|*io.homeassistant.companion.android*VoiceCommandIntentActivity*)
           foreground=1
           seen_assist=1
           ;;
       *NotificationShade*|*Keyguard*|*StatusBar*)
           foreground=0
           ;;
       *)
           if [ "$seen_assist" -eq 1 ]; then
               log -t AssistWatchdog -p i "Assist left foreground; sending playback-resume signal" 2>/dev/null
               send_finish
               exit 0
           fi
           if [ "$elapsed" -ge 8 ]; then
               log -t AssistWatchdog -p w "Assist never became foreground; returning playback state" 2>/dev/null
               send_finish
               exit 0
           fi
           foreground=0
           ;;
    esac

    idle=$((now - lastbusy))
    if [ "$dry" = "1" ]; then
        echo "t=$elapsed focus=$focus mic=$mic playing=$playing idle=$idle seen_assist=$seen_assist"
    fi

    if [ "$elapsed" -ge 10 ] && [ "$idle" -ge 5 ] && [ "$foreground" -eq 1 ]; then
        log -t AssistWatchdog -p i "idle=$idle s; closing AssistActivity" 2>/dev/null
        if [ "$dry" != "1" ]; then
            input keyevent 4
            sleep 1
        fi
        send_finish
        exit 0
    fi
    sleep 1
done

if [ "$seen_assist" -eq 0 ]; then
    log -t AssistWatchdog -p w "timeout before Assist foreground; returning playback state" 2>/dev/null
    send_finish
else
    log -t AssistWatchdog -p w "timeout while Assist may still be open; playback left paused" 2>/dev/null
fi
exit 0
