package dev.freezerx.engine

/**
 * A reason an app must not be frozen right now.
 *
 * The first group is enforced by the engine regardless of configuration; the second group is
 * derived from what the app is doing and can be switched off per app through its rule.
 */
enum class Exemption(val enforcedByEngine: Boolean) {
    USER_RULE(enforcedByEngine = false),
    FOREGROUND(false),
    VISIBLE_WINDOW(false),
    PLAYING_AUDIO(false),
    ONGOING_NOTIFICATION(false),
    NETWORK_ACTIVE(false),
    FOREGROUND_SERVICE(false),
    PICTURE_IN_PICTURE(false),

    LAUNCHER(true),
    INPUT_METHOD(true),
    ACCESSIBILITY(true),

    /** The management app itself: freezing it would break the status channel. */
    SELF(true),

    /** The Android user (profile) this app belongs to is not managed. */
    USER_DISABLED(true),
}

/** Live facts about an app, supplied by the hook layer. All default to false. */
data class AppSignals(
    /** The app owns a visible window that is not a foreground activity (dialog, picture-in-picture). */
    val visibleWindow: Boolean = false,
    val playingAudio: Boolean = false,
    val ongoingNotification: Boolean = false,
    val networkActive: Boolean = false,
    val foregroundService: Boolean = false,
    val pictureInPicture: Boolean = false,
    val launcher: Boolean = false,
    val inputMethod: Boolean = false,
    val accessibility: Boolean = false,
    val self: Boolean = false,
    val userDisabled: Boolean = false,
)

/** What woke a frozen app. Determines the thaw window and whether the user may suppress it. */
enum class WakeKind(val canBeIgnored: Boolean) {
    /** A caller is blocked waiting for the frozen app to answer. Never ignored. */
    BINDER_SYNC(canBeIgnored = false),

    /** The frozen app's asynchronous binder queue is full. Never ignored. */
    BINDER_BUFFER_FULL(canBeIgnored = false),

    /** The app was started from the background (service, receiver, job). */
    AUTO_START(canBeIgnored = false),

    PUSH(true),
    NETWORK(true),
    ALARM(true),
    NOTIFICATION_CLICK(true),
}

/** Why processes were thawed. Passed to executors so they can tell the framework. */
enum class ThawReason {
    FOREGROUND,
    EXEMPTION,
    WAKE,
    AUTO_START,
    USER,
    ROLLBACK,
    CONSISTENCY,
    DISABLED,
    MASTER_OFF,
}
