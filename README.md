# Call Answerer

Auto-answers incoming calls (immediately, or after N seconds of ringing), plays your greeting and records the call.
No root - uses Shizuku (shell privileges). Material You (Material 3) interface with dynamic colours and animations.

## Build (release, signed)
Push the folder to GitHub -> Actions -> **Build APK** -> download the `CallAnswerer-release` artifact.
The release build is optimised (R8) and signed with `app/release.jks`, so every build has the same signature:
a new APK installs over the previous one without uninstalling. An *unsigned* release APK cannot be installed on any phone.
The keystore password is `callanswer`; replace `app/release.jks` and the `signingConfigs` block in `app/build.gradle.kts`
with your own key if you ever publish the app.

## First run
1. Install and start Shizuku (Wireless debugging method). Start it again after every reboot.
2. Open Call Answerer -> Home -> grant permissions (phone, and contacts & call log for the filters) -> grant Shizuku access.
3. Greetings page: add one or more MP3 files and choose who hears which one.
4. Check **Device capability**: `pstnCallAudioInterceptable=true` means the greeting can go straight into the call line.
   Use **Run test** during a call.
5. Turn on **Auto-answer**, call the phone from another number, then read the **Log** tab.

## Settings
- **Schedules** - any number of time windows with days of the week (for example 01:00-08:00 and 14:00-20:00).
  Each schedule can have its own greeting ("sorry, I am asleep" / "sorry, I am at work") that replaces the main greeting
  while it is active. "Only answer during schedules" additionally leaves calls outside every window ringing.
  Overnight windows work (they belong to the day they start on). If windows overlap, the one higher in the list wins.
- **Who to answer** - everyone / unsaved numbers only / saved contacts only / everyone except... / contacts except... / specific numbers only.
- **When to answer** - immediately or after N seconds of ringing.
- **Greeting playback**
  - start delay 0-30 s after answering;
  - repeat the greeting 1-10 times with 0-30 s of waiting between repeats (the wait starts when the greeting has finished);
  - optionally hang up when the last repetition has finished (with an extra 0-30 s wait);
  - loudspeaker fallback (see below) and its volume.
- **WhatsApp & Telegram calls** - answered through the call notification; the greeting is played through the loudspeaker
  (these apps do not allow audio injection), so the caller hears it through your microphone. Tap
  **Fix Poco/Xiaomi/Samsung restrictions** once (needs Shizuku): battery limits, background start, lock-screen display,
  restricted settings, notification access and the accessibility fallback. VoIP calls cannot be recorded.
- **Caller's voice on this phone** - drops the in-call volume to the minimum while the app handles the call, restores it afterwards.
- **Recordings location** - default `Download/CallAnswer`, or any folder you pick.
- **Advanced** - audio mode (Default / 2 / 3), output device type (Default = 18 telephony, or 1 / 2 / 14), mic mute, diagnostic recording.

Greeting priority: specific person > active schedule > saved contacts / unknown numbers > default. "No greeting" answers silently.

## Samsung phones
- Install the signed release APK. If Android blocks it, turn off *Auto Blocker* (Settings > Security and privacy) and allow installs from your browser/file manager.
- Settings > Battery > Background usage limits: add Call Answerer to **Never sleeping apps** and switch off *Put unused apps to sleep*.
- If answering does not work, the app tries, in order: the normal answer API, the CALL key, the headset-hook key (both through Shizuku), the
  Answer button of the phone app's notification (needs Notification access) and the accessibility fallback. The Log tab shows which step worked.
- Many Samsung phones cannot inject audio into a normal call (`pstnCallAudioInterceptable=false`). The **loudspeaker fallback** then plays the
  greeting through the speaker so the caller still hears it through the microphone. Recording may also be unavailable on such phones.

## Design notes
- No `RECORD_AUDIO` permission; the phone microphone is never recorded.
- By default the greeting is sent into the call line only. The loudspeaker is used only when the phone cannot inject (fallback switch) and for WhatsApp/Telegram.
- Only calls answered by the app are recorded; calls you answer yourself are ignored.

## Legal
Call recording laws vary by country. Put a "this call is recorded" notice in your greeting.
