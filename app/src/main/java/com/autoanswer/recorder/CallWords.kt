package com.autoanswer.recorder

/** Words and packages used to find the Answer / hang-up buttons of the phone app's call UI and notification. */
object CallWords {
    /** In-call UIs of the phone app: used only as a fallback to answer a normal call (for example on Samsung). */
    val dialerPackages: Set<String> = setOf(
        "com.samsung.android.incallui", "com.samsung.android.dialer", "com.android.incallui",
        "com.google.android.dialer", "com.android.dialer", "com.android.server.telecom"
    )

    /** WhatsApp / Telegram packages -> name shown to the user (their calls can get the greeting injected). */
    val voipPackages: Map<String, String> = mapOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram",
        "org.telegram.messenger.beta" to "Telegram",
        "org.thunderdog.challegram" to "Telegram X",
    )

    // Arabic words are written as escapes so the file never depends on source encoding.
    // answer: answer / accept / pick up + Arabic (rad, ijaba, qubul, istiqbal) + es/fr/tr/de/pt
    val answerRx = Regex(
        "answer|accept|pick up|responder|contestar|aceptar|atender|r\u00e9pondre|accepter|yan\u0131tla|cevapla|annehmen|antworten|" +
            "\u0631\u062f|\u0625\u062c\u0627\u0628\u0629|\u0627\u062c\u0627\u0628\u0629|\u0642\u0628\u0648\u0644|\u0627\u0633\u062a\u0642\u0628\u0627\u0644",
        RegexOption.IGNORE_CASE
    )

    // decline: decline / reject / dismiss / hang up / end call + Arabic (rafd, inha', tajahul) + es/fr/tr/de/pt
    val declineRx = Regex(
        "decline|reject|dismiss|hang|end call|ignore|rechazar|refuser|reddet|recusar|ablehnen|" +
            "\u0631\u0641\u0636|\u0625\u0646\u0647\u0627\u0621|\u0627\u0646\u0647\u0627\u0621|\u062a\u062c\u0627\u0647\u0644",
        RegexOption.IGNORE_CASE
    )
}

/** Words of a "hang up" / "end call" button (accessibility fallback). */
val hangupRx = Regex(
    "hang up|hangup|hang-up|end call|(?<![a-z])end(?![a-z])|" +
        "\u0625\u0646\u0647\u0627\u0621|\u0627\u0646\u0647\u0627\u0621|\u0625\u063a\u0644\u0627\u0642|colgar|raccrocher|auflegen|bitir|desligar",
    RegexOption.IGNORE_CASE
)
