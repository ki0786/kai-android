package com.kai.assistant

import android.app.Application
import com.kai.assistant.business.AutoReplySettings
import com.kai.assistant.business.EnquiryStatusNotifier
import com.kai.assistant.business.FollowUpScheduler
import com.kai.assistant.data.SettingsRepository
import com.kai.assistant.standalone.evolution.SleepTimeConsolidationWorker
import com.kai.assistant.standalone.evolution.forge.SkillRegistry
import com.kai.assistant.standalone.local.LocalLiteRtBrain
import com.kai.assistant.standalone.personal.KaiPersonalDatabase
import com.kai.assistant.tools.LocalClockAlarmScheduler
import com.kai.assistant.tools.ReminderScheduler
import com.kai.assistant.tools.TimerScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class KaiApplication : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set

    /** Lazily created; unloads on trim/idle. Never pins weights at process start. */
    @Volatile
    var localLiteRtBrain: LocalLiteRtBrain? = null
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        // Touch Room so kai_personal.db schema is ready; never opens biz books.
        KaiPersonalDatabase.get(this)
        localLiteRtBrain = LocalLiteRtBrain(this)
        appScope.launch {
            // Seed personal JS skills into filesDir/kai_skills/ (no biz books).
            SkillRegistry.create(this@KaiApplication).seedIfMissing()
        }
        SleepTimeConsolidationWorker.schedule(this)
        TimerScheduler(this).restore()
        ReminderScheduler(this).restore()
        LocalClockAlarmScheduler(this).restore()
        EnquiryStatusNotifier.ensureChannels(this)
        FollowUpScheduler.scheduleNext(this)
        val auto = AutoReplySettings.get(this)
        EnquiryStatusNotifier.updateListeningIndicator(
            this,
            auto.isEnabled() && AutoReplySettings.notificationAccessGranted(this),
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        localLiteRtBrain?.onTrimMemory(level)
    }
}
