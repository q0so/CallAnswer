# Call Answerer

Auto-answers incoming calls, plays your greeting into the call, records calls and lets you control the greeting
during any call. No root - uses Shizuku (shell privileges). Material You (Material 3) interface.

## Build (release, signed)
Push the folder to GitHub -> Actions -> **Build APK** -> download the `CallAnswerer-release` artifact.
The release build is optimised (R8) and signed with `app/release.jks` (password `callanswer`), so every build has the same
signature and a new APK installs over the previous one. An *unsigned* release APK cannot be installed on any phone.
Replace the key (and the `signingConfigs` block in `app/build.gradle.kts`) with your own if you ever publish the app.
If the optimised build ever misbehaves, set `isMinifyEnabled = false` in `app/build.gradle.kts`.

## First run
1. Install and start Shizuku (Wireless debugging method). Start it again after every reboot.
2. Open Call Answerer -> Home -> grant permissions (phone, and contacts & call log for numbers) -> grant Shizuku access.
3. Greetings page: add one or more MP3 files and choose who hears which one.
4. Check **Device capability**: `pstnCallAudioInterceptable=true` means the greeting can go straight into the call line. Use **Run test** during a call.
5. Turn on **Auto-answer**, call the phone from another number, then read the **Log** tab.

## Calls & controls (Settings)
- **Call controls notification** - during any call (incoming, outgoing or ongoing, also ones you answer yourself) a notification
  offers **Play / Pause / Resume**, **Restart** (from the beginning) and **Other greeting** (pick any greeting of the library). Needs the Shizuku service.
- **Manual mode** - nothing is answered, rejected, played, muted or hung up automatically; only that notification appears
  (keep the Auto-answer switch on). Recording still follows its own setting.
- **Recording** - off / calls the app answers / **all calls** (incoming, outgoing and ongoing). **Record both sides** captures your voice and the
  other person's. Files are `call_date_time_in|out_number.wav`.

## Deciding what happens to an incoming call
1. **Rules per number** (first enabled match wins): applies to specific numbers / saved contacts / unknown numbers / everyone;
   action = normal behaviour / answer / **reject** / leave ringing / manual only; its own greeting; its own start delay; optional days + hours.
   Each rule has an enable switch and there is a master switch.
2. Otherwise the general settings: **Schedules** (days + hours, each with an optional own greeting; "only answer during schedules"),
   **Who to answer**, and "Reject the calls I do not answer" (otherwise they keep ringing).

Greeting priority: matching rule > specific person > active schedule > saved contacts / unknown numbers > default. "No greeting" answers silently.

## Greeting playback
Start delay 0-30 s after answering; play 1-10 times with 0-30 s between plays; optional hang-up after the last play (plus 0-30 s wait);
loudspeaker fallback and its volume (see Samsung). The caller's voice on your phone is lowered to the minimum while the app handles a call.

## Samsung phones
- Install the signed release APK. If Android blocks it, turn off *Auto Blocker* and allow installs from your browser / file manager.
- Settings > Battery > Background usage limits: add Call Answerer to **Never sleeping apps**, switch off *Put unused apps to sleep*.
- If answering does not work the app tries, in order: the normal answer API, the CALL key, the headset-hook key (both through Shizuku), the Answer button of the
  phone app's notification (Notification access) and the accessibility fallback (Settings > Answering helpers). The Log tab shows which step worked.
- Many Samsung phones cannot inject audio into a normal call (`pstnCallAudioInterceptable=false`). The **loudspeaker fallback** then plays the greeting through the speaker
  so the caller hears it through the microphone. Recording may also be unavailable on such phones.

## Design notes
- No `RECORD_AUDIO` permission; the phone microphone is never recorded by the app.
- The greeting goes into the call line. The loudspeaker is used only for the fallback above.
- Recording laws vary by country: put a "this call is recorded" notice in your greeting.
