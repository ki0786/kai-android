package com.kai.assistant.ui.voice

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
// Required: capital-M Modifier class (not the modifier package).
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kai.assistant.KaiApplication
import com.kai.assistant.R
import com.kai.assistant.data.KaiSettings
import com.kai.assistant.data.MessageRole
import com.kai.assistant.tools.AccessibilityTarget
import com.kai.assistant.tools.ScreenReaderAccess
import com.kai.assistant.tools.ScreenshotCaptureService
import com.kai.assistant.tools.WhatsAppSendAccess
import com.kai.assistant.ui.components.MicStatusChip
import com.kai.assistant.ui.components.VoiceActivityIndicator
import com.kai.assistant.voice.VoicePhase
import com.kai.assistant.voice.VoiceSessionViewModel
import com.kai.assistant.voice.toTurnState
import androidx.compose.material3.FilterChip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSessionScreen(
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    wakeListenToken: Long = 0L,
    viewModel: VoiceSessionViewModel = viewModel(),
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val micStatus by viewModel.micStatus.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val contactsRequest by viewModel.contactsPermissionRequest.collectAsStateWithLifecycle()
    val callRequest by viewModel.callPermissionRequest.collectAsStateWithLifecycle()
    val accessRequest by viewModel.accessibilitySettingsRequest.collectAsStateWithLifecycle()
    val accessTarget by viewModel.accessibilityTarget.collectAsStateWithLifecycle()
    val notificationRequest by viewModel.notificationPermissionRequest.collectAsStateWithLifecycle()
    val calendarRequest by viewModel.calendarPermissionRequest.collectAsStateWithLifecycle()
    val screenshotRequest by viewModel.screenshotConsentRequest.collectAsStateWithLifecycle()
    val photoRequest by viewModel.photoPickRequest.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val kaiSettings by (context.applicationContext as KaiApplication)
        .settingsRepository.settings.collectAsStateWithLifecycle(initialValue = KaiSettings())

    var talkAfterGrant by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onWakeScreenOpen(granted)
        if (granted && talkAfterGrant) viewModel.onPushToTalkPressed()
        talkAfterGrant = false
    }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) viewModel.onWakeScreenOpen(true) else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    LaunchedEffect(wakeListenToken) {
        if (wakeListenToken == 0L) return@LaunchedEffect
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.onBackgroundWake()
        } else {
            talkAfterGrant = true
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.onWakeScreenClosed() }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onContactsPermissionResult(granted)
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onCallPermissionResult(granted)
    }

    LaunchedEffect(contactsRequest?.token) {
        if (contactsRequest != null) {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    LaunchedEffect(callRequest?.token) {
        if (callRequest != null) {
            callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onNotificationPermissionResult(granted)
    }

    val screenshotConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenshotCaptureService.grantAndCapture(context, result.resultCode, data)
        } else {
            viewModel.onScreenshotConsentDenied()
        }
    }

    LaunchedEffect(accessRequest) {
        if (accessRequest != 0L) {
            val intent = if (accessTarget == AccessibilityTarget.ScreenReader) {
                ScreenReaderAccess.settingsIntent(context)
            } else {
                WhatsAppSendAccess.settingsIntent(context)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.onCalendarPermissionResult()
    }

    LaunchedEffect(calendarRequest?.token) {
        if (calendarRequest != null) {
            calendarPermissionLauncher.launch(
                arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
            )
        }
    }

    LaunchedEffect(notificationRequest?.token) {
        if (notificationRequest != null && Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        viewModel.onPhotoPicked(uri)
    }

    LaunchedEffect(photoRequest?.first) {
        if (photoRequest != null) {
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }

    LaunchedEffect(screenshotRequest) {
        if (screenshotRequest != 0L) {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            screenshotConsentLauncher.launch(manager.createScreenCaptureIntent())
        }
    }

    fun ensureMicThen(start: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) start() else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    val holding = ui.phase == VoicePhase.Listening || ui.phase == VoicePhase.Interrupting
    val activeWave = ui.phase == VoicePhase.Listening ||
        ui.phase == VoicePhase.Speaking ||
        ui.phase == VoicePhase.Interrupting

    ui.pendingConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelPending() },
            title = { Text("Confirm action") },
            text = { Text(pending.confirmationPrompt) },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmPending() }) { Text("Confirm") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelPending() }) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Voice session") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenChat) {
                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Text chat")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.9f),
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.background,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                        ),
                    ),
                )
                .padding(horizontal = 24.dp)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MicStatusChip(status = micStatus)
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(
                    if (kaiSettings.backgroundHeyKai) R.string.wake_background_on
                    else R.string.wake_background_limit,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(12.dp))

            ReactiveOrb(
                turnState = ui.phase.toTurnState(),
                level = ui.orbLevel,
                liveEye = ui.liveEyeActive,
                size = 180.dp,
            )

            Spacer(modifier = Modifier.height(8.dp))

            VoiceActivityIndicator(
                active = activeWave,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            )

            Spacer(modifier = Modifier.height(8.dp))

            FilterChip(
                selected = ui.liveEyeActive,
                onClick = { viewModel.setLiveEyeEnabled(!ui.liveEyeActive) },
                label = {
                    Text(if (ui.liveEyeActive) "Live Eye on" else "Live Eye")
                },
            )
            if (ui.liveEyeStatus.isNotBlank()) {
                Text(
                    text = ui.liveEyeStatus,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = ui.statusLine,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .padding(16.dp),
            )

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(messages.takeLast(8), key = { it.id }) { message ->
                    val prefix = when (message.role) {
                        MessageRole.User -> "You"
                        MessageRole.Assistant -> "KAI"
                        MessageRole.System -> "System"
                    }
                    Text(
                        text = "$prefix: ${message.text}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            PushToTalkButton(
                holding = holding,
                enabled = ui.pendingConfirmation == null && ui.phase != VoicePhase.Thinking,
                onHoldChanged = { isHolding ->
                    if (isHolding) {
                        talkAfterGrant = true
                        ensureMicThen { viewModel.onPushToTalkPressed() }
                    } else {
                        talkAfterGrant = false
                        viewModel.onPushToTalkReleased()
                    }
                },
            )

            Spacer(modifier = Modifier.height(16.dp))

            TextButton(
                onClick = { viewModel.interruptSpeech() },
                enabled = ui.phase == VoicePhase.Speaking || ui.phase == VoicePhase.Interrupting,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null)
                    Text("Interrupt")
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun PushToTalkButton(
    holding: Boolean,
    enabled: Boolean,
    onHoldChanged: (Boolean) -> Unit,
) {
    val scale by animateFloatAsState(
        targetValue = if (holding) 1.12f else 1f,
        animationSpec = tween(140),
        label = "ptt-scale",
    )
    val container = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant
        holding -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val content = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        holding -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .scale(scale)
                .clip(CircleShape)
                .background(container)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(
                        onPress = {
                            onHoldChanged(true)
                            try {
                                awaitRelease()
                            } finally {
                                onHoldChanged(false)
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = "Push to talk",
                tint = content,
                modifier = Modifier.size(40.dp),
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (holding) "Release to send" else "Hold to talk",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
