package dev.freezerx.xposed.compat

/**
 * Every framework method the module hooks, with the shapes it takes across Android 12–17.
 *
 * Candidates are listed oldest first. Signatures marked "confirmed" in HANDOFF.md were checked
 * against the real system jars of that Android version with the hook-check tool in this
 * module's tests; the others are carried over from public AOSP source and need a re-check.
 *
 * Only standard AOSP classes appear here. Vendor-specific adaptations belong in optional
 * extensions and must not be added to this table.
 */
object HookCatalog {
    private const val AMS = "com.android.server.am.ActivityManagerService"
    private const val CAO = "com.android.server.am.CachedAppOptimizer"
    private const val PR = "com.android.server.am.ProcessRecord"
    private const val ATMS_LOCAL = "com.android.server.wm.ActivityTaskManagerService\$LocalService"

    val all: List<HookSpec> = listOf(
        // ---- process table ------------------------------------------------------------------------------------------
        HookSpec(
            "atms.onProcessAdded", HookRole.REGISTRY, ATMS_LOCAL, "onProcessAdded",
            listOf(listOf("com.android.server.wm.WindowProcessController")),
        ),
        HookSpec(
            "atms.onProcessRemoved", HookRole.REGISTRY, ATMS_LOCAL, "onProcessRemoved",
            listOf(listOf("java.lang.String", "int")),
        ),
        HookSpec(
            "processRecord.setPid", HookRole.REGISTRY, PR, "setPid", listOf(listOf("int")),
            note = "A non-positive pid means the process died",
        ),

        // ---- foreground / background ------------------------------------------------------------------------------------
        HookSpec(
            "activityRecord.setState", HookRole.FOREGROUND, "com.android.server.wm.ActivityRecord", "setState",
            listOf(listOf("*", "java.lang.String")),
            note = "The state enum is nested and was renamed once; matched by wildcard",
        ),
        HookSpec(
            "oomAdjuster.updateOomAdjLSP", HookRole.FOREGROUND, "com.android.server.am.OomAdjuster", "updateOomAdjLSP",
            listOf(listOf(PR, "int")),
            note = "Secondary foreground signal from the process state",
            maxApi = 36,
            critical = false,
        ),
        HookSpec(
            "oomAdjuster.psc.updateOomAdjLSP", HookRole.FOREGROUND, "com.android.server.am.psc.OomAdjuster", "updateOomAdjLSP",
            listOf(listOf("com.android.server.am.psc.ProcessRecordInternal", "int")),
            minApi = 37,
            critical = false,
            note = "Android 17 moved OomAdjuster and its process record into the psc package",
        ),
        HookSpec(
            "windowState.onSurfaceShownChanged", HookRole.FOREGROUND, "com.android.server.wm.WindowState", "onSurfaceShownChanged",
            listOf(listOf("boolean")),
            note = "Covers visible windows that are not activities (dialogs, picture-in-picture)",
        ),

        // ---- exemptions ---------------------------------------------------------------------------------------------------
        HookSpec(
            "mediaSession.setPlaybackState", HookRole.EXEMPT,
            "com.android.server.media.MediaSessionRecord\$SessionStub", "setPlaybackState",
            listOf(listOf("android.media.session.PlaybackState")),
        ),
        HookSpec(
            "batteryStats.noteStartAudio", HookRole.EXEMPT, "com.android.server.am.BatteryStatsService", "noteStartAudio",
            listOf(listOf("int")),
        ),
        HookSpec(
            "batteryStats.noteStopAudio", HookRole.EXEMPT, "com.android.server.am.BatteryStatsService", "noteStopAudio",
            listOf(listOf("int")),
        ),
        HookSpec(
            "activeServices.setForegroundInner", HookRole.EXEMPT, "com.android.server.am.ActiveServices",
            "setServiceForegroundInnerLocked",
            listOf(
                // Android 12–14: (ServiceRecord, id, notification, flags, foregroundServiceType);
                // Android 15+ appends two more arguments.
                listOf("com.android.server.am.ServiceRecord", "int", "android.app.Notification", "*", "*"),
            ),
            note = "Signals foreground services; polls are the fallback when this is missing",
        ),

        // ---- wake-ups: thaw before the system calls into a frozen app -------------------------------------------------
        HookSpec(
            "activeServices.realStartServiceLocked", HookRole.THAW, "com.android.server.am.ActiveServices",
            "realStartServiceLocked",
            listOf(listOf("com.android.server.am.ServiceRecord", PR, "*", "*"), listOf("com.android.server.am.ServiceRecord", PR, "*")),
            note = "Runs right before the system calls into the app to create the service",
        ),
        HookSpec(
            "activityTaskSupervisor.realStartActivityLocked", HookRole.THAW, "com.android.server.wm.ActivityTaskSupervisor",
            "realStartActivityLocked",
            listOf(listOf("com.android.server.wm.ActivityRecord", "com.android.server.wm.WindowProcessController", "*", "*")),
            minApi = 34,
            note = "Android 14 renamed ActivityStackSupervisor to ActivityTaskSupervisor and passes a WindowProcessController",
        ),
        HookSpec(
            "activityStackSupervisor.realStartActivityLocked", HookRole.THAW, "com.android.server.wm.ActivityStackSupervisor",
            "realStartActivityLocked",
            listOf(listOf("com.android.server.wm.ActivityRecord", PR, "*")),
            maxApi = 33,
            note = "Android 12–13 layout, taken from public AOSP source; not yet checked against a system jar",
        ),
        HookSpec(
            "activeServices.startServiceLocked", HookRole.THAW, "com.android.server.am.ActiveServices", "startServiceLocked",
            listOf(
                listOf(
                    "android.app.IApplicationThread", "android.content.Intent", "java.lang.String", "int", "int",
                    "boolean", "java.lang.String", "*", "*",
                ),
                listOf(
                    "android.app.IApplicationThread", "android.content.Intent", "java.lang.String", "int", "int",
                    "boolean", "java.lang.String", "java.lang.String", "int",
                ),
            ),
        ),
        HookSpec(
            "contentProvider.getContentProviderImpl", HookRole.THAW, AMS, "getContentProviderImpl",
            listOf(listOf("*")),
            maxApi = 33,
            note = "Lives in ActivityManagerService up to Android 13 and in ContentProviderHelper from Android 14",
        ),
        HookSpec(
            "contentProviderHelper.getContentProviderImpl", HookRole.THAW, "com.android.server.am.ContentProviderHelper",
            "getContentProviderImpl", listOf(listOf("*")), minApi = 34, critical = false,
        ),
        HookSpec(
            "pendingIntentRecord.sendInner", HookRole.THAW, "com.android.server.am.PendingIntentRecord", "sendInner",
            listOf(listOf("*")),
        ),
        HookSpec(
            "alarmManager.deliverLocked", HookRole.THAW, "com.android.server.alarm.AlarmManagerService\$DeliveryTracker",
            "deliverLocked", listOf(listOf("*")),
        ),
        HookSpec(
            "jobServiceContext.executeRunnableJob", HookRole.THAW, "com.android.server.job.JobServiceContext",
            "executeRunnableJob",
            listOf(
                listOf("com.android.server.job.controllers.JobStatus", "*"),
                listOf("com.android.server.job.controllers.JobStatus"),
            ),
            critical = false,
            note = "Thaws a frozen app before JobScheduler binds and executes a scheduled job (API 37 adds an int arg)",
        ),
        HookSpec(
            "ams.broadcastIntentLocked", HookRole.THAW, AMS, "broadcastIntentLocked", listOf(listOf("*")),
            note = "Carries the UI's control commands and reveals screen on/off and push broadcasts",
        ),

        // ---- safety -----------------------------------------------------------------------------------------------------------
        HookSpec(
            "anrHelper.appNotResponding", HookRole.SAFETY, "com.android.server.am.AnrHelper", "appNotResponding",
            listOf(listOf("*")), minApi = 33,
            note = "Android 13 and later route ANRs through AnrHelper",
        ),
        HookSpec(
            "processErrorStateRecord.appNotResponding", HookRole.SAFETY, "com.android.server.am.ProcessErrorStateRecord",
            "appNotResponding", listOf(listOf("*")), maxApi = 32,
            note = "Android 12 only",
        ),
        HookSpec(
            "broadcastSkipPolicy.shouldSkipMessage", HookRole.SAFETY, "com.android.server.am.BroadcastSkipPolicy",
            "shouldSkipMessage", listOf(listOf("*")), minApi = 33,
        ),
        HookSpec(
            "activeServices.serviceTimeout", HookRole.SAFETY, "com.android.server.am.ActiveServices", "serviceTimeout",
            listOf(listOf(PR)),
        ),

        // ---- freeze backends -------------------------------------------------------------------------------------------------
        HookSpec(
            "cachedAppOptimizer.freezeAppAsyncLSP", HookRole.BACKEND, CAO, "freezeAppAsyncLSP",
            listOf(listOf(PR)),
        ),
        HookSpec(
            "cachedAppOptimizer.unfreezeAppLSP", HookRole.BACKEND, CAO, "unfreezeAppLSP",
            listOf(listOf(PR), listOf(PR, "java.lang.String"), listOf(PR, "int"), listOf(PR, "int", "boolean")),
            note = "Android 12–13: (ProcessRecord); 14: (ProcessRecord, String); 15+: (ProcessRecord, int)",
        ),
        HookSpec(
            "cachedAppOptimizer.freezeBinder", HookRole.BACKEND, CAO, "freezeBinder",
            listOf(listOf("int", "boolean", "int"), listOf("int", "boolean")),
            critical = false,
            note = "Moved to Freezer.nativeFreezeBinder on Android 16; either shape is accepted",
        ),
        HookSpec(
            "freezer.nativeFreezeBinder", HookRole.BACKEND, "com.android.server.am.Freezer", "nativeFreezeBinder",
            listOf(listOf("int", "boolean", "int")), critical = false,
        ),
        HookSpec(
            "process.setProcessFrozen", HookRole.BACKEND, "android.os.Process", "setProcessFrozen",
            listOf(listOf("int", "int", "boolean")),
            note = "The primitive behind both other backends",
        ),
    )

    fun byId(id: String): HookSpec? = all.firstOrNull { it.id == id }

    fun forApi(api: Int): List<HookSpec> = all.filter { api in it.minApi..it.maxApi }
}
