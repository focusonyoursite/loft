package app.loft.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.loft.android.core.AndroidKeystoreVault
import app.loft.android.core.CloudSyncSecrets
import app.loft.android.core.FileMemoryTransport
import app.loft.android.core.GoogleDriveMemoryTransport
import app.loft.android.core.LoftMemoryStore
import app.loft.android.core.LoftPrefs
import app.loft.android.core.MemorySyncManager
import app.loft.android.core.NetworkMode
import app.loft.android.core.PairingPayload
import app.loft.android.core.WebDavMemoryTransport
import app.loft.android.engine.AddressStyle
import app.loft.android.engine.ReplyLanguage
import app.loft.android.providers.ProfileCatalog
import java.io.File
import kotlinx.coroutines.launch
import app.loft.android.ui.theme.LoftAppTheme
import app.loft.android.ui.theme.LoftTokens
import kotlin.math.log10
import kotlin.math.roundToInt

data class ProviderKeySpec(
    val id: String,
    val title: String,
    val placeholder: String,
    val hint: String,
)

object ProviderSettingsCatalog {
    const val DEFAULT_LAN_PLACEHOLDER = "http://192.168.1.100:11434/v1/chat/completions"
    const val ELEVENLABS_VOICE_PLACEHOLDER = "JBFqnCBsd6RMkjVDRZzb"
    const val DEFAULT_VOLUME_PERCENT = 160
    const val DEFAULT_BASS_PERCENT = 25
    const val DEFAULT_TREBLE_DB = 2
    const val DEFAULT_REVERB_PRESET = 0

    private val voiceIdRegex = Regex("^[a-zA-Z0-9_-]{8,64}$")

    fun isValidElevenLabsVoiceId(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.isEmpty() || voiceIdRegex.matches(trimmed)
    }

    fun formatVolumeBadge(volumePercent: Int): String {
        val clamped = volumePercent.coerceIn(50, 250)
        val db = (20.0 * log10(clamped / 100.0)).roundToInt()
        val dbLabel = when {
            db > 0 -> "+$db dB"
            db < 0 -> "$db dB"
            else -> "0 dB"
        }
        return "$clamped% · $dbLabel"
    }

    fun formatTrebleBadge(trebleDb: Int): String {
        val clamped = trebleDb.coerceIn(-6, 6)
        return if (clamped > 0) "+$clamped dB" else "$clamped dB"
    }

    fun reverbLabel(preset: Int): String = when (preset.coerceIn(0, 3)) {
        1 -> "Klein"
        2 -> "Hal"
        3 -> "Studio"
        else -> "Uit"
    }

    val reverbOptions: List<Pair<Int, String>> = listOf(
        0 to "Uit",
        1 to "Klein",
        2 to "Hal",
        3 to "Studio",
    )

    val keySpecs: List<ProviderKeySpec> = listOf(
        ProviderKeySpec(
            id = "google",
            title = "Google AI Ultra",
            placeholder = "AIza…",
            hint = "Gemini 4 Auto, Live, Fast & Deep",
        ),
        ProviderKeySpec(
            id = "elevenlabs",
            title = "ElevenLabs TTS",
            placeholder = "sk_…",
            hint = "Natuurlijke spraakfeedback (eleven_v4_turbo)",
        ),
        ProviderKeySpec(
            id = "openai",
            title = "OpenAI",
            placeholder = "sk-…",
            hint = "OpenAI Chat Completions (FULL_CLOUD)",
        ),
        ProviderKeySpec(
            id = "openrouter",
            title = "OpenRouter",
            placeholder = "sk-or-…",
            hint = "Multi-model gateway (FULL_CLOUD)",
        ),
        ProviderKeySpec(
            id = "deepseek",
            title = "DeepSeek",
            placeholder = "sk-…",
            hint = "DeepSeek Chat Completions (FULL_CLOUD)",
        ),
    )

    val ttsOptions: List<Pair<String, String>> = listOf(
        LoftPrefs.TTS_OFF to "Uit",
        LoftPrefs.TTS_ANDROID to "Android",
        LoftPrefs.TTS_ELEVENLABS to "ElevenLabs",
    )
}

/**
 * Architectural modal sheet for configuring Geluid & Effecten (Volume Boost, Bass, Treble, Reverb,
 * live voice test), ElevenLabs Voice ID, encrypted BYOK provider keys, and custom LAN Server URL.
 */
@Composable
fun ProviderSettingsSheet(
    appThemeId: String = LoftAppTheme.DEFAULT.id,
    selectedProfileId: String = ProfileCatalog.DEFAULT_PROFILE_ID,
    autoSwitchMode: Boolean = false,
    onQuickModeSelect: (String) -> Unit = {},
    onAutoSwitchToggle: (Boolean) -> Unit = {},
    customLanBaseUrl: String,
    pendingPairing: PairingPayload? = null,
    onPendingPairingConsumed: () -> Unit = {},
    onPickSyncFile: () -> Unit = {},
    ttsEngine: String,
    audioVolumePercent: Int,
    audioBassPercent: Int,
    audioTrebleDb: Int,
    audioReverbPreset: Int,
    earconsEnabled: Boolean = false,
    hapticsEnabled: Boolean = true,
    elevenLabsVoiceId: String,
    storedKeyStatus: Map<String, Boolean>,
    onAppThemeChange: (String) -> Unit = {},
    onSaveLanBaseUrl: (String) -> Unit,
    onTtsEngineChange: (String) -> Unit,
    onAudioVolumeChange: (Int) -> Unit,
    onAudioBassChange: (Int) -> Unit,
    onAudioTrebleChange: (Int) -> Unit,
    onAudioReverbChange: (Int) -> Unit,
    onEarconsToggle: (Boolean) -> Unit = {},
    onHapticsToggle: (Boolean) -> Unit = {},
    onResetAudioFx: () -> Unit,
    onTestVoice: () -> Unit,
    onSaveElevenLabsVoiceId: (String) -> Unit,
    onSaveProviderKey: (providerId: String, rawKey: String) -> Unit,
    onDeleteProviderKey: (providerId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var lanInput by rememberSaveable(customLanBaseUrl) { mutableStateOf(customLanBaseUrl) }
    var lanStatusNote by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .heightIn(max = 720.dp),
            shape = RoundedCornerShape(22.dp),
            color = LoftTokens.CardElevated,
            border = BorderStroke(1.dp, LoftTokens.Hairline),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LoftTokens.CardElevated)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Modal Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "CONFIGURATIE",
                            style = MaterialTheme.typography.labelSmall,
                            color = LoftTokens.Text3,
                        )
                        Text(
                            text = "Geluid, Keys & Server",
                            style = MaterialTheme.typography.titleLarge,
                            color = LoftTokens.Text,
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Sluit", color = LoftTokens.Ice, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                HorizontalDivider(color = LoftTokens.Hairline)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 0. Huisstijl & Theme (A1–A6 live subthemes including A6 Polar Light Mode)
                    // 0. Snelheidsmodus (bovenaan: Live | Fast | Local + optionele Auto-switch)
                    val activeQuickMode = when (selectedProfileId) {
                        "google-ultra-live" -> "google-ultra-live"
                        "local-private" -> "local-private"
                        "google-ultra-fast", "google-ultra-auto" -> "google-ultra-fast"
                        else -> ""
                    }
                    var autoSwitchChecked by remember(autoSwitchMode) { mutableStateOf(autoSwitchMode) }
                    LoftCard(elevated = false, contentPadding = 14.dp) {
                        LoftSectionHeader(
                            eyebrow = "SNELHEID & PRIVACY",
                            title = "Snelheidsmodus",
                            trailing = {
                                LoftStatusPill(
                                    label = when (activeQuickMode) {
                                        "google-ultra-live" -> "Live"
                                        "local-private" -> "Lokaal"
                                        "google-ultra-fast" -> "Snel"
                                        else -> "Aangepast"
                                    },
                                    dotColor = if (activeQuickMode == "local-private") {
                                        LoftTokens.Warn
                                    } else {
                                        LoftTokens.SignalEmerald
                                    },
                                    borderColor = LoftTokens.HairlineAccent,
                                    fillColor = if (activeQuickMode == "local-private") {
                                        LoftTokens.WarnSoft
                                    } else {
                                        LoftTokens.EmeraldSoft
                                    },
                                )
                            },
                        )
                        LoftSegmentedControl(
                            options = listOf(
                                "google-ultra-live" to "Live",
                                "google-ultra-fast" to "Snel",
                                "local-private" to "Lokaal",
                            ),
                            selected = activeQuickMode,
                            onSelect = onQuickModeSelect,
                        )
                        FeedbackToggleRow(
                            title = "Auto-switch (Live ↔ Snel)",
                            subtitle = "Schakelt alleen binnen Google; Lokaal blijft altijd lokaal.",
                            checked = autoSwitchChecked,
                            onCheckedChange = {
                                autoSwitchChecked = it
                                onAutoSwitchToggle(it)
                            },
                        )
                    }

                    val activeAppTheme = LoftAppTheme.fromId(appThemeId)
                    LoftCard(elevated = false, contentPadding = 14.dp) {
                        LoftSectionHeader(
                            eyebrow = "HUISSTIJL · A1–A6",
                            title = "Huisstijl & Theme",
                            trailing = {
                                LoftStatusPill(
                                    label = "${activeAppTheme.code} · ${activeAppTheme.label}",
                                    dotColor = activeAppTheme.previewAccent,
                                    borderColor = LoftTokens.HairlineAccent,
                                    fillColor = LoftTokens.OrangeSoft,
                                )
                            },
                        )
                        val themeRows = remember { LoftAppTheme.entries.chunked(3) }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            themeRows.forEach { rowThemes ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    rowThemes.forEach { themeOption ->
                                        val isSelected = themeOption == activeAppTheme
                                        Surface(
                                            onClick = { onAppThemeChange(themeOption.id) },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isSelected) LoftTokens.OrangeSoft else LoftTokens.Well,
                                            border = BorderStroke(
                                                width = if (isSelected) 1.5.dp else 1.dp,
                                                color = if (isSelected) themeOption.previewAccent else LoftTokens.Hairline,
                                            ),
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 8.dp, vertical = 9.dp),
                                                verticalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    // Dual-color swatch tile (surface + accent signal)
                                                    Box(
                                                        modifier = Modifier
                                                            .size(22.dp)
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(themeOption.previewBg),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(9.dp)
                                                                .clip(CircleShape)
                                                                .background(themeOption.previewAccent),
                                                        )
                                                    }
                                                    Text(
                                                        text = themeOption.code,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 11.sp,
                                                        color = if (isSelected) LoftTokens.Text else LoftTokens.Text3,
                                                    )
                                                }
                                                Text(
                                                    text = if (themeOption.isLight) "${themeOption.label} ☀" else themeOption.label,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = LoftTokens.Text,
                                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 1. Geluid & Effecten + Spraakfeedback (TTS)
                    LoftCard(elevated = false, contentPadding = 14.dp) {
                        LoftSectionHeader(
                            eyebrow = "AUDIO DSP · STEREO SPEAKERS",
                            title = "Geluid & Effecten",
                            trailing = {
                                LoftStatusPill(
                                    label = ProviderSettingsCatalog.formatVolumeBadge(audioVolumePercent),
                                    dotColor = LoftTokens.SignalEmerald,
                                    borderColor = LoftTokens.HairlineAccent,
                                    fillColor = LoftTokens.EmeraldSoft,
                                )
                            },
                        )

                        LoftSegmentedControl(
                            options = ProviderSettingsCatalog.ttsOptions,
                            selected = ttsEngine,
                            onSelect = onTtsEngineChange,
                        )

                        Text(
                            text = when (ttsEngine) {
                                LoftPrefs.TTS_OFF -> "Stil · Loft geeft antwoorden alleen visueel in de balk."
                                LoftPrefs.TTS_ELEVENLABS -> "ElevenLabs v4 Turbo · stereo speakers met live DSP boost."
                                else -> "Android TTS · spreekt antwoorden lokaal uit via media-speakers."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = LoftTokens.Text2,
                        )

                        HorizontalDivider(color = LoftTokens.Hairline)

                        // Volume Boost slider (50% - 250%)
                        AudioSliderRow(
                            label = "Volume Boost",
                            valueBadge = ProviderSettingsCatalog.formatVolumeBadge(audioVolumePercent),
                            value = audioVolumePercent.toFloat(),
                            valueRange = 50f..250f,
                            steps = 19,
                            onValueChange = { onAudioVolumeChange(it.roundToInt()) },
                        )

                        // Bass slider (0% - 100%)
                        AudioSliderRow(
                            label = "Bas",
                            valueBadge = "${audioBassPercent.coerceIn(0, 100)}%",
                            value = audioBassPercent.toFloat(),
                            valueRange = 0f..100f,
                            steps = 19,
                            onValueChange = { onAudioBassChange(it.roundToInt()) },
                        )

                        // Treble slider (-6 dB - +6 dB)
                        AudioSliderRow(
                            label = "Treble",
                            valueBadge = ProviderSettingsCatalog.formatTrebleBadge(audioTrebleDb),
                            value = audioTrebleDb.toFloat(),
                            valueRange = -6f..6f,
                            steps = 11,
                            onValueChange = { onAudioTrebleChange(it.roundToInt()) },
                        )

                        Text(
                            text = "GALM (REVERB)",
                            style = MaterialTheme.typography.labelSmall,
                            color = LoftTokens.Text3,
                        )
                        LoftSegmentedControl(
                            options = ProviderSettingsCatalog.reverbOptions,
                            selected = audioReverbPreset.coerceIn(0, 3),
                            onSelect = onAudioReverbChange,
                        )

                        HorizontalDivider(color = LoftTokens.Hairline)

                        // S5 Sonic Earcons (opt-in, default OFF) + S6 Haptic Rhythm Grammar (default ON)
                        val sheetContext = LocalContext.current
                        val sheetPrefs = remember { LoftPrefs(sheetContext) }
                        var replyLang by remember { mutableStateOf(sheetPrefs.replyLanguage) }
                        var addrStyle by remember { mutableStateOf(sheetPrefs.addressStyle) }
                        var handsFree by remember { mutableStateOf(sheetPrefs.handsFreeEnabled) }
                        val sheetMemory = remember {
                            LoftMemoryStore(File(sheetContext.filesDir, "loft-memory.json")).also { it.load() }
                        }
                        var factCount by remember { mutableStateOf(sheetMemory.factCount) }

                        Text(
                            text = "Antwoordtaal",
                            style = MaterialTheme.typography.labelLarge,
                            color = LoftTokens.Text,
                        )
                        LoftSegmentedControl(
                            options = ReplyLanguage.entries.map { it.id to it.id.uppercase() },
                            selected = replyLang,
                            onSelect = {
                                replyLang = it
                                sheetPrefs.replyLanguage = it
                                sheetMemory.setPref("replyLanguage", it)
                            },
                        )

                        Text(
                            text = "Aanspreekstijl",
                            style = MaterialTheme.typography.labelLarge,
                            color = LoftTokens.Text,
                        )
                        LoftSegmentedControl(
                            options = listOf(
                                AddressStyle.INFORMAL.id to "Je/jij",
                                AddressStyle.FORMAL.id to "U",
                                AddressStyle.DIRECT.id to "Direct",
                                AddressStyle.COACH.id to "Coach",
                            ),
                            selected = addrStyle,
                            onSelect = {
                                addrStyle = it
                                sheetPrefs.addressStyle = it
                                sheetMemory.setPref("addressStyle", it)
                            },
                        )

                        FeedbackToggleRow(
                            title = "Hands-free luisteren",
                            subtitle = "Blijft na elk antwoord automatisch luisteren (350ms echo-pauze).",
                            checked = handsFree,
                            onCheckedChange = {
                                handsFree = it
                                sheetPrefs.handsFreeEnabled = it
                                sheetMemory.setPref("handsFree", it)
                            },
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Geheugen ($factCount feiten)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = LoftTokens.Text,
                                )
                                Text(
                                    text = "Model-onafhankelijk · lokaal (loft-memory.json)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = LoftTokens.Text2,
                                )
                            }
                            LoftSecondaryButton(
                                text = "Wis",
                                onClick = {
                                    sheetMemory.clear()
                                    factCount = 0
                                },
                                enabled = factCount > 0,
                            )
                        }

                        // Pluggable zero-dependency Memory Sync (Off | Wi-Fi | Google Drive | WebDAV | Bestand)
                        val sheetScope = rememberCoroutineScope()
                        val sheetVault = remember { AndroidKeystoreVault(sheetContext) }
                        val syncAllowed: () -> Boolean = {
                            val nm = sheetPrefs.networkModeOverride
                                ?: ProfileCatalog.resolve(sheetPrefs.selectedProfileId).networkMode
                            !sheetPrefs.privacyPaused && nm != NetworkMode.AIR_GAPPED && nm != NetworkMode.LOCAL_ONLY
                        }
                        val sheetSync = remember {
                            MemorySyncManager(
                                context = sheetContext,
                                store = sheetMemory,
                                secretStore = sheetVault,
                                networkModeProvider = {
                                    sheetPrefs.networkModeOverride
                                        ?: ProfileCatalog.resolve(sheetPrefs.selectedProfileId).networkMode
                                },
                                mutedProvider = { sheetPrefs.privacyPaused },
                            )
                        }
                        val sheetWebDav = remember {
                            WebDavMemoryTransport(
                                store = sheetMemory,
                                urlProvider = { sheetPrefs.syncWebDavUrl },
                                usernameProvider = { sheetPrefs.syncWebDavUser },
                                passwordProvider = { sheetVault.readKey(CloudSyncSecrets.KEY_WEBDAV_PASS).orEmpty() },
                                passphraseProvider = { sheetVault.readKey(CloudSyncSecrets.KEY_PASSPHRASE).orEmpty() },
                                allowedProvider = syncAllowed,
                            )
                        }
                        val sheetGdrive = remember {
                            GoogleDriveMemoryTransport(
                                store = sheetMemory,
                                tokenProvider = { sheetVault.readKey(CloudSyncSecrets.KEY_GDRIVE_TOKEN).orEmpty() },
                                passphraseProvider = { sheetVault.readKey(CloudSyncSecrets.KEY_PASSPHRASE).orEmpty() },
                                allowedProvider = syncAllowed,
                            )
                        }
                        val sheetFileSync = remember {
                            FileMemoryTransport(
                                context = sheetContext,
                                store = sheetMemory,
                                uriProvider = { sheetPrefs.syncFileUri },
                                passphraseProvider = { sheetVault.readKey(CloudSyncSecrets.KEY_PASSPHRASE).orEmpty() },
                                allowedProvider = syncAllowed,
                            )
                        }
                        var syncMode by remember { mutableStateOf(sheetPrefs.syncMode) }
                        var pairCode by rememberSaveable { mutableStateOf("") }
                        var pairHost by rememberSaveable { mutableStateOf("") }
                        var e2ePassInput by remember { mutableStateOf("") }
                        var webdavUrlInput by rememberSaveable { mutableStateOf(sheetPrefs.syncWebDavUrl) }
                        var webdavUserInput by rememberSaveable { mutableStateOf(sheetPrefs.syncWebDavUser) }
                        var webdavPassInput by remember { mutableStateOf("") }
                        var gdriveTokenInput by remember { mutableStateOf("") }
                        var syncMsg by remember { mutableStateOf(if (sheetSync.isPaired) "Gekoppeld via Wi-Fi (ECDH)" else "Klaar voor configuratie") }
                        var pairingBusy by remember { mutableStateOf(false) }

                        LaunchedEffect(pendingPairing) {
                            val p = pendingPairing ?: return@LaunchedEffect
                            syncMode = LoftPrefs.SYNC_MODE_LAN
                            sheetPrefs.syncMode = LoftPrefs.SYNC_MODE_LAN
                            pairCode = p.code
                            pairHost = "${p.host}:${p.port}"
                            syncMsg = "QR gescand — tik op Koppel om te verbinden met ${p.host}:${p.port}."
                            onPendingPairingConsumed()
                        }

                        Text(
                            text = "Apparaat-sync",
                            style = MaterialTheme.typography.labelLarge,
                            color = LoftTokens.Text,
                        )
                        LoftSegmentedControl(
                            options = listOf(
                                LoftPrefs.SYNC_MODE_OFF to "Uit",
                                LoftPrefs.SYNC_MODE_LAN to "Wi-Fi",
                                LoftPrefs.SYNC_MODE_GDRIVE to "Drive",
                                LoftPrefs.SYNC_MODE_WEBDAV to "WebDAV",
                                LoftPrefs.SYNC_MODE_FILE to "Bestand",
                            ),
                            selected = syncMode,
                            onSelect = {
                                syncMode = it
                                sheetPrefs.syncMode = it
                                syncMsg = when (it) {
                                    LoftPrefs.SYNC_MODE_OFF -> "Geheugen blijft alleen op dit apparaat."
                                    LoftPrefs.SYNC_MODE_LAN -> if (sheetSync.isPaired) "Gekoppeld via Wi-Fi (1× koppelen, daarna automatisch)" else "Niet gekoppeld"
                                    LoftPrefs.SYNC_MODE_GDRIVE -> "Google Drive appDataFolder (optioneel E2E)"
                                    LoftPrefs.SYNC_MODE_WEBDAV -> "Nextcloud, ownCloud, Synology of HTTPS WebDAV"
                                    else -> "OneDrive, Dropbox, Proton Drive of Syncthing"
                                }
                            },
                        )
                        Text(
                            text = syncMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = LoftTokens.Text2,
                        )

                        if (syncMode == LoftPrefs.SYNC_MODE_LAN) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = pairCode,
                                    onValueChange = { pairCode = it.filter(Char::isDigit).take(6) },
                                    label = { Text("Code") },
                                    singleLine = true,
                                    modifier = Modifier.weight(0.72f),
                                )
                                OutlinedTextField(
                                    value = pairHost,
                                    onValueChange = { pairHost = it.take(40) },
                                    label = { Text("IP:poort (opt)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1.28f),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LoftPrimaryButton(
                                    text = if (pairingBusy) "Bezig…" else "Koppel",
                                    enabled = !pairingBusy && pairCode.length == 6,
                                    onClick = {
                                        pairingBusy = true
                                        sheetScope.launch {
                                            val parts = pairHost.trim().split(":")
                                            val h = parts.getOrNull(0)?.takeIf { it.isNotBlank() }
                                            val p = parts.getOrNull(1)?.toIntOrNull()
                                            val res = sheetSync.pair(pairCode, h, p)
                                            syncMsg = res.message
                                            if (sheetSync.isPaired) sheetPrefs.syncPaired = true
                                            pairingBusy = false
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                if (sheetSync.isPaired) {
                                    LoftSecondaryButton(
                                        text = "Sync nu",
                                        onClick = {
                                            sheetScope.launch {
                                                syncMsg = sheetSync.syncNow().message
                                                sheetMemory.applySharedPrefsTo(sheetPrefs)
                                                factCount = sheetMemory.factCount
                                            }
                                        },
                                    )
                                    LoftSecondaryButton(
                                        text = "Ontkoppel",
                                        onClick = {
                                            sheetSync.unpair()
                                            sheetPrefs.syncPaired = false
                                            syncMsg = "Ontkoppeld"
                                        },
                                    )
                                }
                            }
                        } else if (syncMode != LoftPrefs.SYNC_MODE_OFF) {
                            if (syncMode == LoftPrefs.SYNC_MODE_WEBDAV) {
                                OutlinedTextField(
                                    value = webdavUrlInput,
                                    onValueChange = { webdavUrlInput = it.take(240) },
                                    label = { Text("WebDAV URL (https://…)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = webdavUserInput,
                                        onValueChange = { webdavUserInput = it.take(120) },
                                        label = { Text("Gebruiker") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        value = webdavPassInput,
                                        onValueChange = { webdavPassInput = it.take(200) },
                                        label = { Text("Wachtwoord") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            } else if (syncMode == LoftPrefs.SYNC_MODE_GDRIVE) {
                                OutlinedTextField(
                                    value = gdriveTokenInput,
                                    onValueChange = { gdriveTokenInput = it.take(2048) },
                                    label = { Text("Google Drive OAuth-token") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else if (syncMode == LoftPrefs.SYNC_MODE_FILE) {
                                LoftSecondaryButton(
                                    text = if (sheetPrefs.syncFileUri.isBlank()) "Kies sync-bestand" else "Wijzig sync-bestand",
                                    onClick = onPickSyncFile,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            OutlinedTextField(
                                value = e2ePassInput,
                                onValueChange = { e2ePassInput = it.take(128) },
                                label = {
                                    Text(
                                        if (sheetVault.readKey(CloudSyncSecrets.KEY_PASSPHRASE).isNullOrBlank()) {
                                            "Optioneel E2E-wachtwoord (min 6)"
                                        } else {
                                            "E2E-wachtwoord opgeslagen"
                                        },
                                    )
                                },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LoftPrimaryButton(
                                    text = if (pairingBusy) "Sync…" else "Opslaan & sync",
                                    enabled = !pairingBusy,
                                    onClick = {
                                        if (e2ePassInput.isNotEmpty()) {
                                            sheetVault.saveKey(CloudSyncSecrets.KEY_PASSPHRASE, e2ePassInput)
                                            e2ePassInput = ""
                                        }
                                        if (syncMode == LoftPrefs.SYNC_MODE_WEBDAV) {
                                            sheetPrefs.syncWebDavUrl = webdavUrlInput
                                            sheetPrefs.syncWebDavUser = webdavUserInput
                                            if (webdavPassInput.isNotEmpty()) {
                                                sheetVault.saveKey(CloudSyncSecrets.KEY_WEBDAV_PASS, webdavPassInput)
                                                webdavPassInput = ""
                                            }
                                        } else if (syncMode == LoftPrefs.SYNC_MODE_GDRIVE && gdriveTokenInput.isNotEmpty()) {
                                            sheetVault.saveKey(CloudSyncSecrets.KEY_GDRIVE_TOKEN, gdriveTokenInput.trim())
                                            gdriveTokenInput = ""
                                        }
                                        pairingBusy = true
                                        sheetScope.launch {
                                            val res = when (syncMode) {
                                                LoftPrefs.SYNC_MODE_WEBDAV -> sheetWebDav.syncNow()
                                                LoftPrefs.SYNC_MODE_GDRIVE -> sheetGdrive.syncNow()
                                                else -> sheetFileSync.syncNow()
                                            }
                                            sheetMemory.applySharedPrefsTo(sheetPrefs)
                                            syncMsg = res.message
                                            factCount = sheetMemory.factCount
                                            pairingBusy = false
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        HorizontalDivider(color = LoftTokens.Hairline)

                        FeedbackToggleRow(
                            title = "Haptische ritmes",
                            subtitle = "Subtiele trilsignalen bij wake, klaar, goedkeuring en undo.",
                            checked = hapticsEnabled,
                            onCheckedChange = onHapticsToggle,
                        )
                        FeedbackToggleRow(
                            title = "Sonic earcons (opt-in)",
                            subtitle = "Zachte tactiele klikjes bij start/klaar (standaard uit).",
                            checked = earconsEnabled,
                            onCheckedChange = onEarconsToggle,
                        )

                        Spacer(Modifier.height(2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LoftPrimaryButton(
                                text = "Test stem",
                                onClick = onTestVoice,
                                useEmerald = true,
                                modifier = Modifier.weight(1f),
                            )
                            LoftSecondaryButton(
                                text = "Reset audio",
                                onClick = onResetAudioFx,
                                modifier = Modifier.weight(0.85f),
                            )
                        }
                    }

                    // 2. Encrypted BYOK provider keys + ElevenLabs Voice ID
                    LoftCard(elevated = false, contentPadding = 14.dp) {
                        LoftSectionHeader(
                            eyebrow = "ANDROID KEYSTORE AES-256-GCM",
                            title = "BYOK API-sleutels & Stem",
                        )
                        Text(
                            text = "Sleutels blijven versleuteld op dit toestel en worden nooit gelogd of geback-upt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LoftTokens.Text2,
                        )
                        Spacer(Modifier.height(2.dp))
                        ProviderSettingsCatalog.keySpecs.forEachIndexed { idx, spec ->
                            if (idx > 0) {
                                HorizontalDivider(color = LoftTokens.Hairline)
                            }
                            ProviderKeyEditorRow(
                                spec = spec,
                                isStored = storedKeyStatus[spec.id] == true,
                                onSave = { raw -> onSaveProviderKey(spec.id, raw) },
                                onDelete = { onDeleteProviderKey(spec.id) },
                            )
                            if (spec.id == "elevenlabs") {
                                ElevenLabsVoiceIdEditor(
                                    currentVoiceId = elevenLabsVoiceId,
                                    onSave = onSaveElevenLabsVoiceId,
                                )
                            }
                        }
                    }

                    // 3. LAN Server URL
                    LoftCard(elevated = false, contentPadding = 14.dp) {
                        LoftSectionHeader(
                            eyebrow = "LOKAAL NETWERK",
                            title = "LAN Server URL",
                            trailing = {
                                LoftStatusPill(
                                    label = if (customLanBaseUrl.isBlank()) "Standaard" else "Aangepast",
                                    dotColor = if (customLanBaseUrl.isBlank()) LoftTokens.Text3 else LoftTokens.Ice,
                                )
                            },
                        )
                        Text(
                            text = "Eigen Ollama- of OpenAI-compatibele server op wifi (RFC1918 of .local).",
                            style = MaterialTheme.typography.bodySmall,
                            color = LoftTokens.Text2,
                        )
                        OutlinedTextField(
                            value = lanInput,
                            onValueChange = {
                                lanInput = it
                                lanStatusNote = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = {
                                Text(
                                    text = ProviderSettingsCatalog.DEFAULT_LAN_PLACEHOLDER,
                                    color = LoftTokens.Text3,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            textStyle = TextStyle(
                                color = LoftTokens.Text,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace,
                            ),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = LoftTokens.Text,
                                unfocusedTextColor = LoftTokens.Text,
                                cursorColor = LoftTokens.SignalEmerald,
                                focusedBorderColor = LoftTokens.SignalEmerald,
                                unfocusedBorderColor = LoftTokens.Hairline,
                                focusedContainerColor = LoftTokens.Well,
                                unfocusedContainerColor = LoftTokens.Well,
                            ),
                            shape = RoundedCornerShape(12.dp),
                        )
                        if (!lanStatusNote.isNullOrBlank()) {
                            Text(
                                text = lanStatusNote.orEmpty(),
                                color = LoftTokens.Ok,
                                fontSize = 12.5.sp,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LoftSecondaryButton(
                                text = "URL opslaan",
                                accent = true,
                                height = 40.dp,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val clean = lanInput.trim()
                                    onSaveLanBaseUrl(clean)
                                    lanStatusNote = if (clean.isEmpty()) {
                                        "Standaard LAN-endpoint hersteld."
                                    } else {
                                        "LAN Server URL opgeslagen."
                                    }
                                },
                            )
                            LoftSecondaryButton(
                                text = "Reset",
                                height = 40.dp,
                                modifier = Modifier.weight(0.6f),
                                onClick = {
                                    lanInput = ""
                                    onSaveLanBaseUrl("")
                                    lanStatusNote = "Standaard LAN-endpoint hersteld."
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = LoftTokens.Text,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = LoftTokens.Text3,
                fontSize = 12.sp,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = LoftTokens.OnLight,
                checkedTrackColor = LoftTokens.SignalOrange,
                uncheckedThumbColor = LoftTokens.Text2,
                uncheckedTrackColor = LoftTokens.Fill,
            ),
        )
    }
}

@Composable
private fun AudioSliderRow(
    label: String,
    valueBadge: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = LoftTokens.Text,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = valueBadge,
                color = LoftTokens.Ice,
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = LoftTokens.Primary,
                activeTrackColor = LoftTokens.SignalEmerald,
                inactiveTrackColor = LoftTokens.Fill,
                activeTickColor = LoftTokens.Ice,
                inactiveTickColor = LoftTokens.Hairline,
            ),
        )
    }
}

@Composable
private fun ElevenLabsVoiceIdEditor(
    currentVoiceId: String,
    onSave: (String) -> Unit,
) {
    var draftVoiceId by rememberSaveable(currentVoiceId) { mutableStateOf(currentVoiceId) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val trimmed = draftVoiceId.trim()
    val isValid = ProviderSettingsCatalog.isValidElevenLabsVoiceId(trimmed)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = LoftTokens.Well,
        border = BorderStroke(1.dp, if (isValid) LoftTokens.Hairline else LoftTokens.Stop),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ElevenLabs Voice ID",
                        style = MaterialTheme.typography.titleSmall,
                        color = LoftTokens.Text,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Kopieer uit ElevenLabs → Voices (leeg = standaardstem)",
                        style = MaterialTheme.typography.bodySmall,
                        color = LoftTokens.Text3,
                        fontSize = 12.sp,
                    )
                }
                LoftStatusPill(
                    label = if (currentVoiceId.isBlank()) "Standaard" else "Eigen stem",
                    dotColor = if (currentVoiceId.isBlank()) LoftTokens.Text3 else LoftTokens.Ice,
                )
            }

            OutlinedTextField(
                value = draftVoiceId,
                onValueChange = {
                    draftVoiceId = it
                    feedback = null
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        text = ProviderSettingsCatalog.ELEVENLABS_VOICE_PLACEHOLDER,
                        color = LoftTokens.Text3,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                textStyle = TextStyle(
                    color = LoftTokens.Text,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = LoftTokens.Text,
                    unfocusedTextColor = LoftTokens.Text,
                    cursorColor = LoftTokens.SignalEmerald,
                    focusedBorderColor = if (isValid) LoftTokens.SignalEmerald else LoftTokens.Stop,
                    unfocusedBorderColor = if (isValid) LoftTokens.Hairline else LoftTokens.Stop,
                    focusedContainerColor = LoftTokens.SurfaceSolid,
                    unfocusedContainerColor = LoftTokens.SurfaceSolid,
                ),
                shape = RoundedCornerShape(10.dp),
            )

            if (!isValid) {
                Text(
                    text = "Ongeldige Voice ID (8–64 tekens: letters, cijfers, - of _).",
                    color = LoftTokens.Stop,
                    fontSize = 12.sp,
                )
            } else if (!feedback.isNullOrBlank()) {
                Text(
                    text = feedback.orEmpty(),
                    color = LoftTokens.Ok,
                    fontSize = 12.sp,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LoftSecondaryButton(
                    text = "Voice ID opslaan",
                    accent = isValid && trimmed != currentVoiceId,
                    enabled = isValid,
                    height = 38.dp,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSave(trimmed)
                        feedback = if (trimmed.isEmpty()) {
                            "Standaard ElevenLabs-stem hersteld."
                        } else {
                            "ElevenLabs Voice ID opgeslagen."
                        }
                    },
                )
                LoftSecondaryButton(
                    text = "Reset",
                    height = 38.dp,
                    modifier = Modifier.weight(0.6f),
                    onClick = {
                        draftVoiceId = ""
                        onSave("")
                        feedback = "Standaard ElevenLabs-stem hersteld."
                    },
                )
            }
        }
    }
}

@Composable
private fun ProviderKeyEditorRow(
    spec: ProviderKeySpec,
    isStored: Boolean,
    onSave: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var draftKey by rememberSaveable(spec.id) { mutableStateOf("") }
    var visible by rememberSaveable(spec.id) { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = spec.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = LoftTokens.Text,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = spec.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = LoftTokens.Text3,
                    fontSize = 12.sp,
                )
            }
            LoftStatusPill(
                label = if (isStored) "Opgeslagen" else "Leeg",
                dotColor = if (isStored) LoftTokens.Ok else LoftTokens.Text3,
                borderColor = if (isStored) LoftTokens.HairlineAccent else LoftTokens.Hairline,
                fillColor = if (isStored) LoftTokens.EmeraldSoft else LoftTokens.Fill,
            )
        }

        OutlinedTextField(
            value = draftKey,
            onValueChange = {
                draftKey = it
                feedback = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = {
                Text(
                    text = if (isStored) "Opgeslagen · plak nieuwe ${spec.placeholder}" else spec.placeholder,
                    color = LoftTokens.Text3,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            textStyle = TextStyle(
                color = LoftTokens.Text,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
            ),
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            trailingIcon = {
                TextButton(onClick = { visible = !visible }) {
                    Text(
                        text = if (visible) "Verberg" else "Toon",
                        color = LoftTokens.Ice,
                        fontSize = 12.5.sp,
                    )
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = LoftTokens.Text,
                unfocusedTextColor = LoftTokens.Text,
                cursorColor = LoftTokens.SignalEmerald,
                focusedBorderColor = LoftTokens.SignalEmerald,
                unfocusedBorderColor = LoftTokens.Hairline,
                focusedContainerColor = LoftTokens.Well,
                unfocusedContainerColor = LoftTokens.Well,
            ),
            shape = RoundedCornerShape(10.dp),
        )

        if (!feedback.isNullOrBlank()) {
            Text(
                text = feedback.orEmpty(),
                color = LoftTokens.Ok,
                fontSize = 12.sp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LoftSecondaryButton(
                text = "Bewaar",
                accent = draftKey.isNotBlank(),
                enabled = draftKey.trim().isNotEmpty(),
                height = 38.dp,
                modifier = Modifier.weight(1f),
                onClick = {
                    val clean = draftKey.trim()
                    if (clean.isNotEmpty()) {
                        onSave(clean)
                        draftKey = ""
                        feedback = "Versleuteld opgeslagen."
                    }
                },
            )
            if (isStored) {
                LoftSecondaryButton(
                    text = "Verwijder",
                    height = 38.dp,
                    modifier = Modifier.weight(0.75f),
                    onClick = {
                        onDelete()
                        draftKey = ""
                        feedback = "Sleutel verwijderd."
                    },
                )
            }
        }
    }
}
