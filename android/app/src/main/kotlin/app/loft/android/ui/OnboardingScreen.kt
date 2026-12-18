package app.loft.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.loft.android.R
import app.loft.android.core.LoftLog
import app.loft.android.core.NetworkMode
import app.loft.android.ui.theme.LoftTokens
import kotlinx.coroutines.launch

sealed interface KeyVerificationState {
    data object Idle : KeyVerificationState
    data object Checking : KeyVerificationState
    data class Verified(val detail: String = "Sleutel geverifieerd") : KeyVerificationState
    data class Error(val message: String) : KeyVerificationState
}

data class OnboardingProfileOption(
    val id: String,
    val label: String,
    val description: String,
    val destinationNote: String,
    val networkMode: NetworkMode,
    val requiresGoogleKey: Boolean,
    val recommended: Boolean = false,
)

data class OnboardingChecklistState(
    val restrictedSettingsAcknowledged: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val microphoneGranted: Boolean = false,
)

object OnboardingDefaults {
    const val DEFAULT_PROFILE_ID = "google-ultra-auto"

    val profiles: List<OnboardingProfileOption> = listOf(
        OnboardingProfileOption(
            id = "google-ultra-auto",
            label = "Auto",
            description = "Aanbevolen · schakelt automatisch tussen snel en diep",
            destinationNote = "Verkeer gaat alleen naar Google AI (generativelanguage.googleapis.com).",
            networkMode = NetworkMode.GOOGLE_ULTRA,
            requiresGoogleKey = true,
            recommended = true,
        ),
        OnboardingProfileOption(
            id = "google-ultra-live",
            label = "Live",
            description = "Directe spraak- en schermstroom met lage latentie",
            destinationNote = "Audio en 1 fps schermbeeld gaan alleen naar Google AI Live.",
            networkMode = NetworkMode.GOOGLE_ULTRA,
            requiresGoogleKey = true,
        ),
        OnboardingProfileOption(
            id = "google-ultra-fast",
            label = "Fast",
            description = "Snelste reactietijd voor korte schermacties",
            destinationNote = "Verkeer gaat alleen naar Google AI (generativelanguage.googleapis.com).",
            networkMode = NetworkMode.GOOGLE_ULTRA,
            requiresGoogleKey = true,
        ),
        OnboardingProfileOption(
            id = "google-ultra-deep",
            label = "Deep",
            description = "Uitgebreid redeneren voor complexe stappen",
            destinationNote = "Verkeer gaat alleen naar Google AI (generativelanguage.googleapis.com).",
            networkMode = NetworkMode.GOOGLE_ULTRA,
            requiresGoogleKey = true,
        ),
        OnboardingProfileOption(
            id = "local-private",
            label = "100% Lokaal",
            description = "Geen cloudverkeer, volledig op dit toestel",
            destinationNote = "Air-gapped: nul extern internetverkeer. Alleen lokale commando’s.",
            networkMode = NetworkMode.AIR_GAPPED,
            requiresGoogleKey = false,
        ),
        OnboardingProfileOption(
            id = "lan-server",
            label = "LAN",
            description = "Eigen Ollama- of OpenAI-compatibele server op wifi",
            destinationNote = "Verkeer blijft binnen je lokale netwerk (RFC1918 / .local).",
            networkMode = NetworkMode.LAN_ONLY,
            requiresGoogleKey = false,
        ),
    )

    fun profileById(id: String): OnboardingProfileOption =
        profiles.firstOrNull { it.id == id } ?: profiles.first()
}

/**
 * Flagship single-screen onboarding matching Loft Desktop's Graphite & Emerald aesthetic.
 * Decoupled from provider clients via suspend/unit callbacks for clean integration.
 */
@Composable
fun OnboardingScreen(
    initialKeyPresent: Boolean = false,
    initialProfileId: String = OnboardingDefaults.DEFAULT_PROFILE_ID,
    checklist: OnboardingChecklistState = OnboardingChecklistState(),
    wakewordEnabled: Boolean = true,
    wakewordPhrase: String = "Loft",
    onWakewordToggle: ((Boolean) -> Unit)? = null,
    onVerifyKey: suspend (String) -> Result<String>,
    onSaveKey: (String) -> Unit,
    onStartLoft: (String) -> Unit,
    onProfileSelected: (String) -> Unit = {},
    onOpenAppInfo: () -> Unit = {},
    onOpenAccessibility: () -> Unit = {},
    onOpenBattery: () -> Unit = {},
    onRequestMicrophone: () -> Unit = {},
    onOpenDiagnostics: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var selectedProfileId by rememberSaveable {
        mutableStateOf(OnboardingDefaults.profileById(initialProfileId).id)
    }
    var verificationState by remember(initialKeyPresent) {
        mutableStateOf<KeyVerificationState>(
            if (initialKeyPresent) {
                KeyVerificationState.Verified("Sleutel geverifieerd")
            } else {
                KeyVerificationState.Idle
            },
        )
    }
    var restrictedTapped by rememberSaveable { mutableStateOf(checklist.restrictedSettingsAcknowledged) }

    val scope = rememberCoroutineScope()
    val selectedProfile = remember(selectedProfileId) {
        OnboardingDefaults.profileById(selectedProfileId)
    }

    val runKeyVerification: () -> Unit = {
        val candidate = apiKeyInput.trim()
        if (candidate.isEmpty()) {
            verificationState = KeyVerificationState.Error(
                "Vul eerst een Google AI-sleutel in (begint met AIza).",
            )
        } else {
            verificationState = KeyVerificationState.Checking
            scope.launch {
                val result = try {
                    onVerifyKey(candidate)
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                result.fold(
                    onSuccess = { detail ->
                        onSaveKey(candidate)
                        verificationState = KeyVerificationState.Verified(
                            detail.ifBlank { "Sleutel geverifieerd" },
                        )
                    },
                    onFailure = { error ->
                        val rawMessage = error.message?.takeIf { it.isNotBlank() }
                            ?: "Google accepteerde deze sleutel niet. Controleer de sleutel en probeer opnieuw."
                        verificationState = KeyVerificationState.Error(LoftLog.sanitize(rawMessage))
                    },
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(LoftTokens.Canvas, LoftTokens.SurfaceBottom),
                ),
            )
            .safeDrawingPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OnboardingHeader()

            // 1. Profile selection card
            LoftCard(elevated = true) {
                LoftSectionHeader(
                    eyebrow = "STAP 1",
                    title = "Profiel kiezen",
                    trailing = if (selectedProfile.recommended) {
                        {
                            LoftStatusPill(
                                label = "Aanbevolen",
                                dotColor = LoftTokens.SignalEmerald,
                                borderColor = LoftTokens.HairlineAccent,
                                fillColor = LoftTokens.EmeraldSoft,
                            )
                        }
                    } else {
                        null
                    },
                )
                Text(
                    text = selectedProfile.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LoftTokens.Text2,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OnboardingDefaults.profiles.forEach { option ->
                        val isSelected = option.id == selectedProfileId
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                selectedProfileId = option.id
                                onProfileSelected(option.id)
                            },
                            label = {
                                Text(
                                    text = option.label,
                                    fontSize = 13.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = LoftTokens.Fill,
                                labelColor = LoftTokens.Text2,
                                selectedContainerColor = LoftTokens.Accent,
                                selectedLabelColor = LoftTokens.OnAccent,
                            ),
                        )
                    }
                }
                Text(
                    text = selectedProfile.destinationNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = LoftTokens.Text3,
                )
            }

            // 2. Google AI Ultra BYOK API key card
            LoftCard {
                LoftSectionHeader(
                    eyebrow = "BYOK SLEUTEL",
                    title = "Google AI Ultra-sleutel",
                )
                VerificationStatusChip(state = verificationState)
                Text(
                    text = if (selectedProfile.requiresGoogleKey) {
                        "Plak je eigen sleutel (AIza…). Loft bewaart deze versleuteld in Android Keystore."
                    } else {
                        "Optioneel voor ${selectedProfile.label}. Je kunt direct zonder cloud-sleutel starten."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = LoftTokens.Text2,
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { updated ->
                        apiKeyInput = updated
                        if (verificationState is KeyVerificationState.Error) {
                            verificationState = KeyVerificationState.Idle
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = if (initialKeyPresent) "Opgeslagen · plak nieuwe AIza… om te vervangen" else "AIza…",
                            color = LoftTokens.Text3,
                            fontSize = 13.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    textStyle = TextStyle(
                        color = LoftTokens.Text,
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    visualTransformation = if (showKey) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { runKeyVerification() },
                    ),
                    trailingIcon = {
                        TextButton(onClick = { showKey = !showKey }) {
                            Text(
                                text = if (showKey) "Verberg" else "Toon",
                                color = LoftTokens.Ice,
                                fontSize = 13.sp,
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
                    shape = RoundedCornerShape(12.dp),
                )

                val currentVerification = verificationState
                if (currentVerification is KeyVerificationState.Error) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = LoftTokens.StopSoft,
                        border = BorderStroke(1.dp, LoftTokens.Stop),
                    ) {
                        Text(
                            text = currentVerification.message,
                            color = LoftTokens.Stop,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LoftSecondaryButton(
                        text = if (verificationState is KeyVerificationState.Checking) {
                            "Controleren…"
                        } else {
                            "Controleer en bewaar"
                        },
                        onClick = runKeyVerification,
                        enabled = verificationState !is KeyVerificationState.Checking,
                        loading = verificationState is KeyVerificationState.Checking,
                        accent = true,
                        height = 44.dp,
                    )
                    if (verificationState is KeyVerificationState.Verified) {
                        Text(
                            text = "Versleuteld opgeslagen",
                            color = LoftTokens.Ok,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            // 3. Samsung One UI / Android 17 checklist card
            val step1Done = checklist.accessibilityEnabled ||
                checklist.restrictedSettingsAcknowledged ||
                restrictedTapped
            LoftCard {
                LoftSectionHeader(
                    eyebrow = "SYSTEEMRECHTEN",
                    title = "Samsung One UI / Android 17",
                )
                Text(
                    text = "Tik op elke stap om direct het juiste instellingenscherm te openen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = LoftTokens.Text2,
                )

                ChecklistRow(
                    stepNumber = "1",
                    title = "App-info · Beperkte instellingen toestaan",
                    subtitle = "Het ⋮-menu verschijnt alleen nadat Android een sideloaded APK een keer blokkeert (afwezig bij ADB-installatie of zodra toegestaan).",
                    done = step1Done,
                    statusLabel = if (step1Done) "Klaar" else "Stap 1",
                    onClick = {
                        restrictedTapped = true
                        onOpenAppInfo()
                    },
                )
                HorizontalDivider(color = LoftTokens.Hairline)
                ChecklistRow(
                    stepNumber = "2",
                    title = "Toegankelijkheid inschakelen",
                    subtitle = "Zet de hoofd-Loft-schakelaar permanent aan. De sneltoets onderin verbergt of toont daarna alleen de zwevende balk zonder Loft uit te zetten.",
                    done = checklist.accessibilityEnabled,
                    statusLabel = if (checklist.accessibilityEnabled) "Klaar" else "Nodig",
                    onClick = onOpenAccessibility,
                )
                HorizontalDivider(color = LoftTokens.Hairline)
                ChecklistRow(
                    stepNumber = "3",
                    title = "Batterij op Onbeperkt",
                    subtitle = "Voorkomt dat One UI de zwevende balk op de achtergrond stopt.",
                    done = checklist.batteryUnrestricted,
                    statusLabel = if (checklist.batteryUnrestricted) "Klaar" else "Aanbevolen",
                    onClick = onOpenBattery,
                )
                HorizontalDivider(color = LoftTokens.Hairline)
                ChecklistRow(
                    stepNumber = "4",
                    title = "Microfoonpermissie",
                    subtitle = "Laat Loft je horen voor spraakopdrachten, wakeword en Live-modus.",
                    done = checklist.microphoneGranted,
                    statusLabel = if (checklist.microphoneGranted) "Klaar" else "Nodig",
                    onClick = onRequestMicrophone,
                )
            }

            // 4. Hands-free wakeword card
            LoftCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "HANDS-FREE",
                            style = MaterialTheme.typography.labelSmall,
                            color = LoftTokens.Text3,
                        )
                        Text(
                            text = "Wakeword \"$wakewordPhrase\"",
                            style = MaterialTheme.typography.titleMedium,
                            color = LoftTokens.Text,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (wakewordEnabled) {
                                "Zeg \"$wakewordPhrase …\" (of \"Hey $wakewordPhrase …\") om direct opdrachten te geven."
                            } else {
                                "Uitgeschakeld · gebruik de Mic-knop op de zwevende balk om te spreken."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = LoftTokens.Text2,
                        )
                    }
                    if (onWakewordToggle != null) {
                        Switch(
                            checked = wakewordEnabled,
                            onCheckedChange = onWakewordToggle,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = LoftTokens.OnLight,
                                checkedTrackColor = LoftTokens.SignalEmerald,
                                uncheckedThumbColor = LoftTokens.Text2,
                                uncheckedTrackColor = LoftTokens.Fill,
                            ),
                        )
                    } else {
                        LoftStatusPill(
                            label = if (wakewordEnabled) "Aan" else "Uit",
                            dotColor = if (wakewordEnabled) LoftTokens.Ok else LoftTokens.Text3,
                        )
                    }
                }
            }

            // Bottom action row: one crisp primary button at bottom right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onOpenDiagnostics != null) {
                    TextButton(onClick = onOpenDiagnostics) {
                        Text(
                            text = "Dashboard & log",
                            color = LoftTokens.Text2,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                } else {
                    Spacer(Modifier.size(1.dp))
                }
                LoftPrimaryButton(
                    text = "Start Loft",
                    onClick = { onStartLoft(selectedProfileId) },
                )
            }
        }
    }
}

@Composable
private fun OnboardingHeader() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_loft_mark),
            contentDescription = "Loft",
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp)),
        )
        Column {
            Text(
                text = "Loft instellen",
                style = MaterialTheme.typography.titleLarge,
                color = LoftTokens.Text,
            )
            Text(
                text = "Bedien je scherm met spraak of tekst, jij blijft de baas",
                style = MaterialTheme.typography.bodySmall,
                color = LoftTokens.Text2,
            )
        }
    }
}

@Composable
private fun VerificationStatusChip(state: KeyVerificationState) {
    when (state) {
        KeyVerificationState.Idle -> LoftStatusPill(
            label = "Niet getest",
            dotColor = LoftTokens.Text3,
        )
        KeyVerificationState.Checking -> Surface(
            shape = RoundedCornerShape(999.dp),
            color = LoftTokens.EmeraldSoft,
            border = BorderStroke(1.dp, LoftTokens.SignalEmerald),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    color = LoftTokens.SignalEmerald,
                    strokeWidth = 2.dp,
                )
                Text(
                    text = "Controleren...",
                    color = LoftTokens.Text,
                    fontSize = 13.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        is KeyVerificationState.Verified -> LoftStatusPill(
            label = "Sleutel geverifieerd",
            dotColor = LoftTokens.Ok,
            borderColor = LoftTokens.HairlineAccent,
            fillColor = LoftTokens.EmeraldSoft,
        )
        is KeyVerificationState.Error -> LoftStatusPill(
            label = "Fout bij controle",
            dotColor = LoftTokens.Stop,
            borderColor = LoftTokens.Stop,
            fillColor = LoftTokens.StopSoft,
        )
    }
}

@Composable
private fun ChecklistRow(
    stepNumber: String,
    title: String,
    subtitle: String,
    done: Boolean,
    statusLabel: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (done) 0.58f else 1f)
                .padding(vertical = 8.dp, horizontal = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(if (done) LoftTokens.Ok else LoftTokens.Fill),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (done) "✓" else stepNumber,
                    color = if (done) LoftTokens.OnLight else LoftTokens.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = LoftTokens.Text,
                    textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = LoftTokens.Text2,
                )
            }
            LoftStatusPill(
                label = if (done) "Klaar" else statusLabel,
                dotColor = if (done) LoftTokens.Ok else LoftTokens.Warn,
            )
        }
    }
}
