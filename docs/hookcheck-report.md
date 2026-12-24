# Hook check

## Android API 34

| Hook | Role | Critical | Result | Signature or reason |
|---|---|---|---|---|
| `atms.onProcessAdded` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.wm.ActivityTaskManagerService$LocalService.onProcessAdded(com.android.server.wm.WindowProcessController)` |
| `atms.onProcessRemoved` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.wm.ActivityTaskManagerService$LocalService.onProcessRemoved(java.lang.String, int)` |
| `processRecord.setPid` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.am.ProcessRecord.setPid(int)` |
| `activityRecord.setState` | FOREGROUND | yes | FOUND (variant 0) | `com.android.server.wm.ActivityRecord.setState(com.android.server.wm.ActivityRecord$State, java.lang.String)` |
| `oomAdjuster.updateOomAdjLSP` | FOREGROUND | no | FOUND (variant 0) | `com.android.server.am.OomAdjuster.updateOomAdjLSP(com.android.server.am.ProcessRecord, int)` |
| `windowState.onSurfaceShownChanged` | FOREGROUND | yes | FOUND (variant 0) | `com.android.server.wm.WindowState.onSurfaceShownChanged(boolean)` |
| `mediaSession.setPlaybackState` | EXEMPT | no | FOUND (variant 0) | `com.android.server.media.MediaSessionRecord$SessionStub.setPlaybackState(android.media.session.PlaybackState)` |
| `batteryStats.noteStartAudio` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.BatteryStatsService.noteStartAudio(int)` |
| `batteryStats.noteStopAudio` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.BatteryStatsService.noteStopAudio(int)` |
| `activeServices.setForegroundInner` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.setServiceForegroundInnerLocked(com.android.server.am.ServiceRecord, int, android.app.Notification, int, int)` |
| `activeServices.realStartServiceLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.realStartServiceLocked(com.android.server.am.ServiceRecord, com.android.server.am.ProcessRecord, android.app.IApplicationThread, int, com.android.server.am.UidRecord, boolean, boolean)` |
| `activityTaskSupervisor.realStartActivityLocked` | THAW | no | FOUND (variant 0) | `com.android.server.wm.ActivityTaskSupervisor.realStartActivityLocked(com.android.server.wm.ActivityRecord, com.android.server.wm.WindowProcessController, boolean, boolean)` |
| `activeServices.startServiceLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.startServiceLocked(android.app.IApplicationThread, android.content.Intent, java.lang.String, int, int, boolean, java.lang.String, java.lang.String, int, android.app.BackgroundStartPrivileges)` |
| `contentProviderHelper.getContentProviderImpl` | THAW | no | FOUND (variant 0) | `com.android.server.am.ContentProviderHelper.getContentProviderImpl(android.app.IApplicationThread, java.lang.String, android.os.IBinder, int, java.lang.String, java.lang.String, boolean, int)` |
| `pendingIntentRecord.sendInner` | THAW | no | FOUND (variant 0) | `com.android.server.am.PendingIntentRecord.sendInner(android.app.IApplicationThread, int, android.content.Intent, java.lang.String, android.os.IBinder, android.content.IIntentReceiver, java.lang.String, android.os.IBinder, java.lang.String, int, int, int, android.os.Bundle)` |
| `alarmManager.deliverLocked` | THAW | no | FOUND (variant 0) | `com.android.server.alarm.AlarmManagerService$DeliveryTracker.deliverLocked(com.android.server.alarm.Alarm, long)` |
| `ams.broadcastIntentLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActivityManagerService.broadcastIntentLocked(com.android.server.am.ProcessRecord, java.lang.String, java.lang.String, android.content.Intent, java.lang.String, android.content.IIntentReceiver, int, java.lang.String, android.os.Bundle, [java.lang.String, [java.lang.String, [java.lang.String, int, android.os.Bundle, boolean, boolean, int, int, int, int, int)` |
| `anrHelper.appNotResponding` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.AnrHelper.appNotResponding(com.android.server.am.ProcessRecord, com.android.internal.os.TimeoutRecord)` |
| `broadcastSkipPolicy.shouldSkipMessage` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.BroadcastSkipPolicy.shouldSkipMessage(com.android.server.am.BroadcastRecord, android.content.pm.ResolveInfo)` |
| `activeServices.serviceTimeout` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.serviceTimeout(com.android.server.am.ProcessRecord)` |
| `cachedAppOptimizer.freezeAppAsyncLSP` | BACKEND | yes | FOUND (variant 0) | `com.android.server.am.CachedAppOptimizer.freezeAppAsyncLSP(com.android.server.am.ProcessRecord)` |
| `cachedAppOptimizer.unfreezeAppLSP` | BACKEND | yes | FOUND (variant 2) | `com.android.server.am.CachedAppOptimizer.unfreezeAppLSP(com.android.server.am.ProcessRecord, int)` |
| `cachedAppOptimizer.freezeBinder` | BACKEND | no | FOUND (variant 0) | `com.android.server.am.CachedAppOptimizer.freezeBinder(int, boolean, int)` |
| `freezer.nativeFreezeBinder` | BACKEND | no | MISSING | class not found |
| `process.setProcessFrozen` | BACKEND | yes | FOUND (variant 0) | `android.os.Process.setProcessFrozen(int, int, boolean)` |

Critical hooks missing on API 34: 0

## Android API 36

| Hook | Role | Critical | Result | Signature or reason |
|---|---|---|---|---|
| `atms.onProcessAdded` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.wm.ActivityTaskManagerService$LocalService.onProcessAdded(com.android.server.wm.WindowProcessController)` |
| `atms.onProcessRemoved` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.wm.ActivityTaskManagerService$LocalService.onProcessRemoved(java.lang.String, int)` |
| `processRecord.setPid` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.am.ProcessRecord.setPid(int)` |
| `activityRecord.setState` | FOREGROUND | yes | FOUND (variant 0) | `com.android.server.wm.ActivityRecord.setState(com.android.server.wm.ActivityRecord$State, java.lang.String)` |
| `oomAdjuster.updateOomAdjLSP` | FOREGROUND | no | FOUND (variant 0) | `com.android.server.am.OomAdjuster.updateOomAdjLSP(com.android.server.am.ProcessRecord, int)` |
| `windowState.onSurfaceShownChanged` | FOREGROUND | yes | FOUND (variant 0) | `com.android.server.wm.WindowState.onSurfaceShownChanged(boolean)` |
| `mediaSession.setPlaybackState` | EXEMPT | no | FOUND (variant 0) | `com.android.server.media.MediaSessionRecord$SessionStub.setPlaybackState(android.media.session.PlaybackState)` |
| `batteryStats.noteStartAudio` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.BatteryStatsService.noteStartAudio(int)` |
| `batteryStats.noteStopAudio` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.BatteryStatsService.noteStopAudio(int)` |
| `activeServices.setForegroundInner` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.setServiceForegroundInnerLocked(com.android.server.am.ServiceRecord, int, android.app.Notification, int, int, int, boolean)` |
| `activeServices.realStartServiceLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.realStartServiceLocked(com.android.server.am.ServiceRecord, com.android.server.am.ProcessRecord, android.app.IApplicationThread, int, com.android.server.am.UidRecord, boolean, boolean, int)` |
| `activityTaskSupervisor.realStartActivityLocked` | THAW | no | FOUND (variant 0) | `com.android.server.wm.ActivityTaskSupervisor.realStartActivityLocked(com.android.server.wm.ActivityRecord, com.android.server.wm.WindowProcessController, boolean, boolean)` |
| `activeServices.startServiceLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.startServiceLocked(android.app.IApplicationThread, android.content.Intent, java.lang.String, int, int, boolean, java.lang.String, java.lang.String, int, android.app.BackgroundStartPrivileges)` |
| `contentProviderHelper.getContentProviderImpl` | THAW | no | FOUND (variant 0) | `com.android.server.am.ContentProviderHelper.getContentProviderImpl(android.app.IApplicationThread, java.lang.String, android.os.IBinder, int, java.lang.String, java.lang.String, boolean, int)` |
| `pendingIntentRecord.sendInner` | THAW | no | FOUND (variant 0) | `com.android.server.am.PendingIntentRecord.sendInner(android.app.IApplicationThread, int, android.content.Intent, java.lang.String, android.os.IBinder, android.content.IIntentReceiver, java.lang.String, android.os.IBinder, java.lang.String, int, int, int, android.os.Bundle)` |
| `alarmManager.deliverLocked` | THAW | no | FOUND (variant 0) | `com.android.server.alarm.AlarmManagerService$DeliveryTracker.deliverLocked(com.android.server.alarm.Alarm, long)` |
| `ams.broadcastIntentLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActivityManagerService.broadcastIntentLocked(com.android.server.am.ProcessRecord, java.lang.String, java.lang.String, android.content.Intent, java.lang.String, android.content.IIntentReceiver, int, java.lang.String, android.os.Bundle, [java.lang.String, [java.lang.String, [java.lang.String, int, android.os.Bundle, boolean, boolean, int, int, int, int, int)` |
| `anrHelper.appNotResponding` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.AnrHelper.appNotResponding(com.android.server.am.ProcessRecord, com.android.internal.os.TimeoutRecord)` |
| `broadcastSkipPolicy.shouldSkipMessage` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.BroadcastSkipPolicy.shouldSkipMessage(com.android.server.am.BroadcastRecord, android.content.pm.ResolveInfo, boolean)` |
| `activeServices.serviceTimeout` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.serviceTimeout(com.android.server.am.ProcessRecord)` |
| `cachedAppOptimizer.freezeAppAsyncLSP` | BACKEND | yes | FOUND (variant 0) | `com.android.server.am.CachedAppOptimizer.freezeAppAsyncLSP(com.android.server.am.ProcessRecord)` |
| `cachedAppOptimizer.unfreezeAppLSP` | BACKEND | yes | FOUND (variant 2) | `com.android.server.am.CachedAppOptimizer.unfreezeAppLSP(com.android.server.am.ProcessRecord, int)` |
| `cachedAppOptimizer.freezeBinder` | BACKEND | no | MISSING | no candidate matches; declared:  |
| `freezer.nativeFreezeBinder` | BACKEND | no | FOUND (variant 0) | `com.android.server.am.Freezer.nativeFreezeBinder(int, boolean, int)` |
| `process.setProcessFrozen` | BACKEND | yes | FOUND (variant 0) | `android.os.Process.setProcessFrozen(int, int, boolean)` |

Critical hooks missing on API 36: 0

## Android API 37

| Hook | Role | Critical | Result | Signature or reason |
|---|---|---|---|---|
| `atms.onProcessAdded` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.wm.ActivityTaskManagerService$LocalService.onProcessAdded(com.android.server.wm.WindowProcessController)` |
| `atms.onProcessRemoved` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.wm.ActivityTaskManagerService$LocalService.onProcessRemoved(java.lang.String, int)` |
| `processRecord.setPid` | REGISTRY | yes | FOUND (variant 0) | `com.android.server.am.ProcessRecord.setPid(int)` |
| `activityRecord.setState` | FOREGROUND | yes | FOUND (variant 0) | `com.android.server.wm.ActivityRecord.setState(com.android.server.wm.ActivityRecord$State, java.lang.String)` |
| `oomAdjuster.psc.updateOomAdjLSP` | FOREGROUND | no | FOUND (variant 0) | `com.android.server.am.psc.OomAdjuster.updateOomAdjLSP(com.android.server.am.psc.ProcessRecordInternal, int)` |
| `windowState.onSurfaceShownChanged` | FOREGROUND | yes | FOUND (variant 0) | `com.android.server.wm.WindowState.onSurfaceShownChanged(boolean)` |
| `mediaSession.setPlaybackState` | EXEMPT | no | FOUND (variant 0) | `com.android.server.media.MediaSessionRecord$SessionStub.setPlaybackState(android.media.session.PlaybackState)` |
| `batteryStats.noteStartAudio` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.BatteryStatsService.noteStartAudio(int)` |
| `batteryStats.noteStopAudio` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.BatteryStatsService.noteStopAudio(int)` |
| `activeServices.setForegroundInner` | EXEMPT | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.setServiceForegroundInnerLocked(com.android.server.am.ServiceRecord, int, android.app.Notification, int, int, int, boolean)` |
| `activeServices.realStartServiceLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.realStartServiceLocked(com.android.server.am.ServiceRecord, com.android.server.am.ProcessRecord, android.app.IApplicationThread, int, com.android.server.am.UidRecord, boolean, boolean, int)` |
| `activityTaskSupervisor.realStartActivityLocked` | THAW | no | FOUND (variant 0) | `com.android.server.wm.ActivityTaskSupervisor.realStartActivityLocked(com.android.server.wm.ActivityRecord, com.android.server.wm.WindowProcessController, boolean, boolean)` |
| `activeServices.startServiceLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.startServiceLocked(android.app.IApplicationThread, android.content.Intent, java.lang.String, int, int, boolean, java.lang.String, java.lang.String, int, android.app.BackgroundStartPrivileges)` |
| `contentProviderHelper.getContentProviderImpl` | THAW | no | FOUND (variant 0) | `com.android.server.am.ContentProviderHelper.getContentProviderImpl(android.app.IApplicationThread, java.lang.String, android.os.IBinder, int, java.lang.String, java.lang.String, boolean, int)` |
| `pendingIntentRecord.sendInner` | THAW | no | FOUND (variant 0) | `com.android.server.am.PendingIntentRecord.sendInner(android.app.IApplicationThread, int, android.content.Intent, java.lang.String, android.os.IBinder, android.content.IIntentReceiver, java.lang.String, android.os.IBinder, java.lang.String, int, int, int, android.os.Bundle)` |
| `alarmManager.deliverLocked` | THAW | no | FOUND (variant 0) | `com.android.server.alarm.AlarmManagerService$DeliveryTracker.deliverLocked(com.android.server.alarm.Alarm, long)` |
| `ams.broadcastIntentLocked` | THAW | no | FOUND (variant 0) | `com.android.server.am.ActivityManagerService.broadcastIntentLocked(com.android.server.am.ProcessRecord, java.lang.String, java.lang.String, android.content.Intent, java.lang.String, android.content.IIntentReceiver, int, java.lang.String, android.os.Bundle, [java.lang.String, [java.lang.String, [java.lang.String, int, android.os.Bundle, boolean, boolean, int, int, int, int, int)` |
| `anrHelper.appNotResponding` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.AnrHelper.appNotResponding(com.android.server.am.ProcessRecord, com.android.internal.os.TimeoutRecord)` |
| `broadcastSkipPolicy.shouldSkipMessage` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.BroadcastSkipPolicy.shouldSkipMessage(com.android.server.am.BroadcastRecord, android.content.pm.ResolveInfo, boolean)` |
| `activeServices.serviceTimeout` | SAFETY | no | FOUND (variant 0) | `com.android.server.am.ActiveServices.serviceTimeout(com.android.server.am.ProcessRecord)` |
| `cachedAppOptimizer.freezeAppAsyncLSP` | BACKEND | yes | FOUND (variant 0) | `com.android.server.am.CachedAppOptimizer.freezeAppAsyncLSP(com.android.server.am.ProcessRecord)` |
| `cachedAppOptimizer.unfreezeAppLSP` | BACKEND | yes | FOUND (variant 2) | `com.android.server.am.CachedAppOptimizer.unfreezeAppLSP(com.android.server.am.ProcessRecord, int)` |
| `cachedAppOptimizer.freezeBinder` | BACKEND | no | MISSING | no candidate matches; declared:  |
| `freezer.nativeFreezeBinder` | BACKEND | no | FOUND (variant 0) | `com.android.server.am.Freezer.nativeFreezeBinder(int, boolean, int)` |
| `process.setProcessFrozen` | BACKEND | yes | FOUND (variant 0) | `android.os.Process.setProcessFrozen(int, int, boolean)` |

Critical hooks missing on API 37: 0

