package com.autoanswer.recorder

/** Messaging apps whose incoming calls can be answered through their notification. */
object VoipApps {
    class App(val name: String, val packages: Set<String>, val enabled: () -> Boolean)

    val whatsapp = App("WhatsApp", setOf("com.whatsapp", "com.whatsapp.w4b")) { Prefs.whatsappEnabled }
    val telegram = App(
        "Telegram",
        setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta", "org.thunderdog.challegram")
    ) { Prefs.telegramEnabled }

    private val all = listOf(whatsapp, telegram)

    fun of(pkg: String): App? = all.firstOrNull { pkg in it.packages }

    val allPackages: Set<String> = all.flatMap { it.packages }.toSet()

    /** In-call UIs of the phone app: used only as a fallback to answer a normal call (for example on Samsung). */
    val dialerPackages: Set<String> = setOf(
        "com.samsung.android.incallui", "com.samsung.android.dialer", "com.android.incallui",
        "com.google.android.dialer", "com.android.dialer", "com.android.server.telecom"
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

/** Words of a "hang up" / "end call" button (used for the optional hang-up after the greeting in WhatsApp/Telegram calls). */
val hangupRx = Regex(
    "hang up|hangup|hang-up|end call|(?<![a-z])end(?![a-z])|" +
        "\u0625\u0646\u0647\u0627\u0621|\u0627\u0646\u0647\u0627\u0621|\u0625\u063a\u0644\u0627\u0642|colgar|raccrocher|auflegen|bitir|desligar",
    RegexOption.IGNORE_CASE
)

object CallBridge {
    /** True while a WhatsApp/Telegram call notification is showing: telephony greeting/recording must stay out of it. */
    @Volatile var voipCall = false
}
