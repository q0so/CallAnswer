package com.autoanswer.recorder;

import android.os.ParcelFileDescriptor;

interface ICallAudioService {
    // Transaction id reserved by Shizuku for destroying the user service.
    void destroy() = 16777114;

    // Reports what the device/shell can do (no audio is started).
    String probe() = 1;

    // Starts uplink greeting injection + call recording. Returns a human readable report.
    // greetingPcm: 16 kHz mono 16-bit little-endian PCM (read side), may be null = no greeting
    // recordingPcm: where raw 16 kHz mono 16-bit PCM of the call is written; null = do not record
    // bothSides: record the other party AND this phone's side (voice-call source), not only the caller
    // audioMode: -1 = leave alone, 2 = MODE_IN_CALL, 3 = MODE_IN_COMMUNICATION
    // outputType: -1 = automatic (telephony), otherwise the AudioDeviceInfo type to pin the injection track to
    // startDelayMs: wait this long before the greeting starts; repeatCount: how many times it is played (>= 1);
    // repeatGapMs: wait between two plays.
    String startSession(in ParcelFileDescriptor greetingPcm, in ParcelFileDescriptor recordingPcm, boolean muteMic, boolean diagnostic, int audioMode, int outputType, int startDelayMs, int repeatCount, int repeatGapMs, boolean bothSides) = 2;

    // Stops everything and returns a short summary.
    String stopSession() = 3;

    // Fallback answer method: input keyevent KEYCODE_CALL.
    void answerWithKeyEvent() = 4;

    // ~5 s test during an active call: injects a tone and checks whether it appears in the call uplink.
    String selfTest(boolean muteMic, int audioMode, int outputType) = 5;

    // (Re)starts the greeting inside a running session, from the beginning, replacing whatever is playing.
    // Used by the call-controls notification (play again / another greeting) on any call.
    String playGreeting(in ParcelFileDescriptor greetingPcm, int startDelayMs, int repeatCount, int repeatGapMs) = 10;
    void pauseGreeting() = 11;
    void resumeGreeting() = 12;
    // Stops the greeting / ring tone for good (nothing queued stays) without touching the recording.
    void stopGreeting() = 13;
    // The phone's owner takes over the call: stops the tone and gives the microphone and audio mode back.
    void releaseToOwner() = 14;

    // Starts a session for a WhatsApp / Telegram (VoIP) call: the greeting is then injected into the microphone input of the
    // apps through a system audio policy (the "virtual microphone" technique of the VirtuMic project). Android 13+ and shell privileges.
    // keepMuted: after the greeting the apps keep reading silence (auto-answered call) instead of getting the microphone back.
    String startVoipSession(boolean keepMuted) = 15;

    // Records a WhatsApp / Telegram call (inside a session started with startVoipSession): the other person's voice is captured
    // through a loop-back audio policy on the "voice communication" playback usage (it keeps playing normally), and the greeting /
    // ring tone the app sends into the call is mixed in. The phone's own microphone is not recorded.
    String startVoipRecording(in ParcelFileDescriptor recordingPcm) = 16;

    // VoIP session: replace the microphone input of the apps by silence right away (the policy stays until releaseToOwner / stop).
    void muteNow() = 17;

    // Greeting state: 0 = no greeting / idle, 1 = waiting or playing, 2 = finished, 3 = paused, -1 = could not be played (injection unsupported or blocked).
    int playState() = 7;

    // Sends one key event with shell privileges (answer / end call fallbacks, for example on Samsung).
    void pressKey(int keyCode) = 6;

    // Sets the in-call (voice call) stream volume with shell privileges; returns the resulting index or -1.
    int setVoiceCallVolume(int index) = 8;

    // One-shot device preparation with shell privileges (battery, MIUI/HyperOS background rules,
    // notification listener access, accessibility fallback). Returns a report.
    String prepareDevice(String pkg, String listener, String a11y) = 9;
}
