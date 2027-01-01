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

## Ring screen (the app answers, you decide)
Settings > Ring screen. When on, the app still answers the call, but to you it looks like an incoming call:
- **What you see:** phone locked or idle -> a full-screen call screen; another app in use -> a call notification that slides in from the top
  (system-drawn). Answer / Reject exactly like a real call. Android 14+ needs "full-screen notifications" allowed (the page has a button;
  the Fix button in Answering helpers can also grant it through Shizuku).
- **What the caller hears:** a ring tone from the **Ring tones** library (separate from the greetings), repeating.
- **What you hear:** the phone ringtone, a tone from the list, or the same tone the caller hears (plus optional vibration).
- **Answer** = you talk to the caller (tone stops, microphone and call volume come back). **Reject** = hang up or hand over to the auto-reply
  (your choice). Nobody decides in time (time limit and/or repeat limit) = hang up or auto-reply (your choice).
- **Rules per number** can force the ring screen on or off for specific numbers.
- **Look:** presets (Material You / One UI style / HyperOS style), caller name colour, style (plain / gradient), your own font (.ttf),
  background (Material You / colour / your image / generated random Material You artwork, with blur), 13 soft-cornered button shapes for Answer and Reject,
  colours (button and phone icon), size, tap or swipe-up, shake / pulse / ripple / bounce animations, labels, corner layout. A live preview and a **Reset** button (look only, or look + ringing settings) are at the top of the page.

## WhatsApp & Telegram calls (virtual microphone)
Settings > WhatsApp & Telegram calls. When one of these calls connects (the app sees their ongoing-call notification, so **Notification access**
is needed) a notification offers **Play / Pause**, **Talk** and **Other greeting**. The greeting is injected into the call itself with the
"virtual microphone" technique of the VirtuMic project: through Shizuku the app registers a system audio policy that replaces the microphone
input of recording apps with the greeting, and removes it again when you press **Talk** or answer on the ring screen; with **Keep my microphone muted after the greeting** (on by default) the other person hears silence after the greeting, not your room. Needs Android 13+.
While the greeting plays your own microphone is replaced. Recording: the other person's voice is captured through a loop-back audio policy (it keeps playing normally) and the greeting / ring tone the app sends is added; your own voice is not recorded. It follows Calls & controls > Recording ("Calls the app answers" = auto-answered ones, "All calls" = every WhatsApp / Telegram call). "Play automatically" starts the
greeting as soon as a call you answered connects. The Log tab reports each step (policy registered, track created, errors).

**Answer these calls automatically** gives WhatsApp / Telegram calls the same treatment as normal calls: rules per number (answer / reject / leave
ringing / manual, greeting, delay, ring screen), schedules, who to answer, reject unanswered, answer delay, ring screen, greeting delay / repeats,
hang-up after the greeting, quiet caller and the controls notification. The app presses the **Answer** button of the call notification (sent with
background-start permission); if the phone still lets it ring it taps the on-screen Answer through the accessibility fallback. Reject presses
Decline the same way. On Poco / Xiaomi / Samsung run **Fix restrictions** once. The Log tab shows what each call notification contained and
which step answered.

## Notifications
Call controls and the ring screen are notifications. During a call the controls are also shown inside the always-visible service notification,
and pop up as a heads-up notification for the first seconds. If nothing appears: Home > Setup shows whether notifications are allowed; on Xiaomi / Poco
also allow "Floating notifications" and "Lock screen" in the app's notification settings. The Log tab says when the phone blocks them.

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
