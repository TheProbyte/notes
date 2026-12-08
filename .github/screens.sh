#!/usr/bin/env bash
# Opens each screen of a debug build over made-up notes on an emulator and saves a screenshot.
# Usage: screens.sh <debug.apk> <out dir>
set -u
A="$ANDROID_HOME/platform-tools/adb"
P=com.theprobyte.notes
APK="$1"; OUT="$2"
mkdir -p "$OUT"
"$A" install -r "$APK"
"$A" shell pm grant $P android.permission.POST_NOTIFICATIONS || true
"$A" shell pm grant $P android.permission.RECORD_AUDIO || true
for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$A" shell settings put global "$k" 0; done
"$A" shell svc power stayon true
"$A" shell settings put system screen_off_timeout 2147483647
"$A" shell settings put secure lockscreen.disabled 1 || true
"$A" shell locksettings set-disabled true || true
wake() {
  "$A" shell input keyevent KEYCODE_WAKEUP || true
  "$A" shell wm dismiss-keyguard || true
  "$A" shell input keyevent 82 || true
}
wake
"$A" logcat -c
# The log as it happens (kept even if the emulator dies part way).
"$A" logcat -v time > "$OUT/live.txt" 2>&1 &

# The emulator gone (it sometimes dies): say where, and stop rather than wait for it forever.
alive() {
  if [ "$(timeout 15 "$A" get-state 2>/dev/null)" != "device" ]; then
    echo "::error::The emulator stopped answering before $1."
    tail -60 "$OUT/live.txt"
    exit 1
  fi
}

shot() {
  alive "$1"
  wake
  "$A" shell am start -n $P/.MainActivity --es shot "$1" > /dev/null
  sleep "${2:-4}"
  timeout 30 "$A" exec-out screencap -p > "$OUT/$1.png"
  echo "shot $1"
}

# What went wrong, if anything did.
crashes() {
  "$A" logcat -d -b crash > "$OUT/crashes.txt" || true
  "$A" logcat -d | grep -E "AndroidRuntime|FATAL|$P" | tail -300 > "$OUT/log.txt" || true
  "$A" shell run-as $P cat files/crash.txt >> "$OUT/crashes.txt" 2>/dev/null || true
  cat "$OUT/crashes.txt"
}
start() { wake; "$A" shell am start -n $P/.MainActivity --es shot "$1" > /dev/null; sleep "${2:-3}"; }
speed() { for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$A" shell settings put global "$k" "$1"; done; }

# A card swiped off the board, slowly then let go, recorded at normal speed (to look at frame by frame).
swipe_video() {
  speed 1
  start board 3
  "$A" shell screenrecord --time-limit 5 --bit-rate 12000000 /sdcard/swipe.mp4 &
  local rec=$!
  sleep 1
  "$A" shell input swipe 200 1700 760 1700 1400
  wait $rec || true
  sleep 1
  "$A" pull /sdcard/swipe.mp4 "$OUT/swipe.mp4" || true
  speed 0
}

# Notes pinned to the shade, with the shade pulled down to see them.
shade_shot() {
  start shade_pin 4
  "$A" shell cmd statusbar expand-notifications || true
  sleep 3
  timeout 30 "$A" exec-out screencap -p > "$OUT/shade.png"
  echo "shot shade"
  "$A" shell cmd statusbar collapse || true
}

# Pages pulled down with a real swipe (everything lower, nearer the thumb), and a long page dragged slowly
# to its end, as a person reads (the last row comes out from under the dock).
low_shots() {
  for s in board settings; do
    start "$s" 4
    "$A" shell input swipe 540 520 540 1500 450
    sleep 2
    timeout 30 "$A" exec-out screencap -p > "$OUT/${s}_low.png"; echo "shot ${s}_low"
  done
  start settings_look 5
  for i in 1 2 3; do "$A" shell input swipe 540 1900 540 900 2500; sleep 1; done
  sleep 2
  timeout 30 "$A" exec-out screencap -p > "$OUT/settings_look_end.png"; echo "shot settings_look_end"
}

"$A" shell am start -n $P/.MainActivity > /dev/null
sleep 6

# Only the screens asked for (SHOTS="tap_off photo_top"), each given the longest wait any needs.
if [ -n "${SHOTS:-}" ]; then
  for s in $SHOTS; do
    case "$s" in
      swipe_video) swipe_video ;;
      shade) shade_shot ;;
      low) low_shots ;;
      *) shot "$s" 6 ;;
    esac
  done
  crashes
  exit 0
fi
for s in board board_one select search plus places ring_places label reminders archive trash note note_format list photo voice recording reminder typing smart find mixed suggest sum pick pick_drawing draw colour more add new image crop pill settings settings_look settings_backup settings_updates settings_search search_open wall wall_look plain gif_trim video_gif photo_zoom transcript board_sort places_smart board_compact drag_card merge card_menu labels_colour locked; do
  shot "$s"
done
for s in history export_pdf smoothness; do shot "$s"; done
for s in page_side page_video crop_straight tap_below photo_add list_first tap_off photo_top; do shot "$s" 5; done
for s in pdf_samsung pdf_android import_pdf pdf_progress clean_up clean_words clean_words_done new_colour list_rows; do shot "$s" 6; done
for s in search_lit search_open_note search_pills ring_recent links_place note_link_typing note_link list_smart note_formats note_sizes jump_to; do shot "$s"; done
shade_shot
low_shots
for s in backup_stopped backup_page import_page storage send answer_sum answer_convert answer_date answer_clock answer_web note_answer pile pile_swipe capsule capsule_pick; do shot "$s"; done
# The living backgrounds: the board's light with no colours, the day's arc behind Reminders, rings from a recording and a voice note.
for s in board_plain reminders_arc reminders_arc_night voice_rings voice_playing; do shot "$s"; done
for s in ${EXTRA_SHOTS:-}; do shot "$s"; done
# Sharing into a note, reminders (Overdue, Today and Later; the month; weekdays), the + ring's Today and templates.
for s in put_in quick_reminder reminder_edit reminders_due overdue_note month_grid repeat_days plus_today plus_templates templates; do shot "$s"; done

# Reminders in the shade: a list to tick, a plain note, a locked one.
wake
"$A" shell am start -n $P/.MainActivity --es shot notify > /dev/null
sleep 3
"$A" shell cmd statusbar expand-notifications || true
sleep 2
"$A" exec-out screencap -p > "$OUT/notify.png"
"$A" shell cmd statusbar collapse || true
echo "shot notify"

# A recording's notification: the time, Pause and Stop.
wake
"$A" shell am start -n $P/.MainActivity --es shot recording_notify > /dev/null
sleep 3
"$A" shell cmd statusbar expand-notifications || true
sleep 2
"$A" exec-out screencap -p > "$OUT/recording_notify.png"
"$A" shell cmd statusbar collapse || true
echo "shot recording_notify"

# The quick note Android opens for "new note" (the notes-app role).
wake
"$A" shell am start -n $P/.QuickNoteActivity -a android.intent.action.CREATE_NOTE > /dev/null
sleep 4
"$A" exec-out screencap -p > "$OUT/quick.png"
"$A" shell input keyevent KEYCODE_BACK

# How smooth it is: frame times while things move, at normal animation speed.
for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$A" shell settings put global "$k" 1; done
: > "$OUT/frames.txt"
measure() {
  local name="$1"; shift
  "$A" shell dumpsys gfxinfo $P reset > /dev/null
  "$@"
  sleep 1
  {
    echo "== $name"
    "$A" shell dumpsys gfxinfo $P | grep -E "Total frames rendered|Janky frames|percentile" | head -8
  } >> "$OUT/frames.txt"
}
scroll_board() {
  for i in 1 2 3; do "$A" shell input swipe 540 1600 540 600 220; sleep 0.9; done
  for i in 1 2 3; do "$A" shell input swipe 540 600 540 1600 220; sleep 0.9; done
}
start board 3; measure board_scroll scroll_board
measure note_open_close start motion_open 9
swipe_video
for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$A" shell settings put global "$k" 0; done
cat "$OUT/frames.txt"

crashes
