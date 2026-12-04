# Call Answerer

Auto-answers incoming calls (immediately, or after N seconds of ringing), plays your greeting
**into the call line only** and records the call. No root - uses Shizuku (shell privileges).
Material You (Material 3) interface with dynamic colours and animations.

## Build
- **Android Studio:** open this folder, let it sync, Run / Build APK.
- **No PC:** push this folder to a GitHub repo -> Actions -> "Build APK" -> download `CallAnswerer-debug` artifact.

## First run
1. Install and start Shizuku (Wireless debugging method). Re-start it after every reboot.
2. Open Call Answerer -> Home -> grant permissions (phone, and contacts & call log for the filters) -> grant Shizuku access.
3. Greetings page: add one or more MP3 files and choose who hears which one.
4. Check **Device capability**: `pstnCallAudioInterceptable=true` is needed for greeting injection. Use **Run test** during a call.
5. Turn on **Auto-answer**, call the phone from another number, then read the **Log** tab.

## Settings
- **Schedule** - answer only between two times (overnight ranges work).
- **Who to answer** - everyone / unsaved numbers only / saved contacts only / everyone except... /
  contacts except... / specific numbers only. Hidden numbers count as unsaved.
- **When to answer** - immediately or after N seconds of ringing.
- **WhatsApp & Telegram calls** - answer only (VoIP: no greeting, no recording). Tap **Fix Poco/Xiaomi restrictions**
  once (needs Shizuku): battery limits, MIUI/HyperOS background-start and lock-screen permissions, restricted settings,
  notification access and the accessibility fallback. See the Log tab: every call notification is described there.
- **Caller's voice on this phone** - drops the in-call volume to the minimum when the app answers and restores it afterwards.
- **Recordings location** - default `Download/CallAnswer`; the folder name can be changed, or any folder can be picked.
- **Advanced** - audio mode (Default / 2 / 3), output device type (Default = 18 telephony, or 1 / 2 / 14), mic mute, diagnostic recording.

## Greetings
One library of audio files. Assign them to: everyone (default), saved contacts, unknown numbers and specific people/numbers.
Priority: specific number > contacts / unknown group > default. "No greeting" answers silently.

## Recordings
WAV (16 kHz mono). Built-in player bar with seek and x1 / x1.5 / x2 speed, share and delete.
Files are named `call_yyyyMMdd_HHmmss_<number>.wav`. Files saved to Downloads are visible to this app only while it stays
installed with the same signature (Android scoped storage); they remain in the Downloads folder regardless.

## Design rules
- No `RECORD_AUDIO` permission; the phone microphone is never recorded.
- No speaker fallback by default: if uplink injection is unsupported, the greeting is simply not played.
- Only calls answered by the app are recorded; calls you answer yourself are ignored.

## Legal
Call recording laws vary by country. Put a "this call is recorded" notice in your greeting.
