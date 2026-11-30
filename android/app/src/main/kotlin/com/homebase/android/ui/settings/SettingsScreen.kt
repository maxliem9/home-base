package com.homebase.android.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homebase.android.BuildConfig
import com.homebase.android.R
import com.homebase.android.data.model.DigestConfigResponse
import com.homebase.android.data.model.ProjectDto
import com.homebase.android.data.model.RecurringConfigResponse
import com.homebase.android.data.repository.AuthRepository
import com.homebase.android.data.repository.ConfigRepository
import com.homebase.android.data.repository.ThemeRepository
import com.homebase.android.ui.abwesenheit.AbsenceViewModel
import com.homebase.android.ui.abwesenheit.AbwSettingsPanel
import com.homebase.android.ui.abwesenheit.buildContext
import com.homebase.android.ui.components.HbAppBar
import com.homebase.android.ui.components.HbAvatar
import com.homebase.android.ui.components.HbBottomSheet
import com.homebase.android.ui.components.HbButton
import com.homebase.android.ui.components.HbButtonVariant
import com.homebase.android.ui.components.HbCard
import com.homebase.android.ui.components.HbCheck
import com.homebase.android.ui.components.HbConfirmDialog
import com.homebase.android.ui.components.HbField
import com.homebase.android.ui.components.HbIcon
import com.homebase.android.ui.components.HbIconButton
import com.homebase.android.ui.components.HbIcons
import com.homebase.android.ui.components.HbPill
import com.homebase.android.ui.components.HbRadiusSm
import com.homebase.android.ui.components.HbScreenScaffold
import com.homebase.android.ui.components.HbTextField
import com.homebase.android.ui.components.HbToast
import com.homebase.android.ui.components.LocalAvatarHues
import com.homebase.android.ui.components.displayName
import com.homebase.android.ui.theme.Hb
import com.homebase.android.ui.theme.HbType
import com.homebase.android.ui.theme.ThemePref
import com.homebase.android.ui.time.TargetsSheet
import com.homebase.android.ui.time.TimeViewModel
import com.homebase.android.ui.util.FileShare
import com.homebase.android.ui.util.Format
import com.homebase.android.ui.util.LocaleManager
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Zentrale Einstellungen (#101) — the Android pendant of the web settings hub
 * (web/src/components/settings). A dedicated screen reached from the drawer's account-corner
 * gear, split into per-domain subpages reached from a list (a phone-friendly take on the web's
 * left nav rail). Mirrors the web subpages: Haushalt · Konto (mit Logout, #141) ·
 * Benachrichtigungen · Zeiterfassung · Abwesenheit. The list is built to grow.
 */

private enum class SettingsSub { HOUSEHOLD, KONTO, NOTIFICATIONS, AUFGABEN, SHOPPING, ZEITERFASSUNG, ABWESENHEIT }

@Composable
fun SettingsScreen(
    configRepository: ConfigRepository,
    authRepository: AuthRepository,
    themeRepository: ThemeRepository,
    timeViewModel: TimeViewModel,
    absenceViewModel: AbsenceViewModel,
    shoppingCategoriesViewModel: ShoppingCategoriesViewModel,
    currentUser: String?,
    householdName: String,
    onHouseholdRenamed: (String) -> Unit,
    // Refresh the app-wide avatar-hue map after the Konto colour picker saves (#242).
    onAvatarColorChanged: suspend () -> Unit,
    onLoggedOut: () -> Unit,
    onClose: () -> Unit,
) {
    var sub by rememberSaveable { mutableStateOf<SettingsSub?>(null) }
    BackHandler { if (sub != null) sub = null else onClose() }

    when (sub) {
        null -> SettingsRoot(configRepository = configRepository, onPick = { sub = it }, onClose = onClose)
        SettingsSub.HOUSEHOLD -> HouseholdPage(
            configRepository = configRepository,
            initialName = householdName,
            onRenamed = onHouseholdRenamed,
            onBack = { sub = null },
        )
        SettingsSub.KONTO -> KontoPage(
            authRepository = authRepository,
            themeRepository = themeRepository,
            configRepository = configRepository,
            currentUser = currentUser,
            onAvatarColorChanged = onAvatarColorChanged,
            onLoggedOut = onLoggedOut,
            onBack = { sub = null },
        )
        SettingsSub.NOTIFICATIONS -> NotificationsPage(
            configRepository = configRepository,
            onBack = { sub = null },
        )
        SettingsSub.AUFGABEN -> AufgabenSettingsPage(
            configRepository = configRepository,
            onBack = { sub = null },
        )
        SettingsSub.SHOPPING -> ShoppingCategoriesPage(
            viewModel = shoppingCategoriesViewModel,
            onBack = { sub = null },
        )
        SettingsSub.ZEITERFASSUNG -> ZeiterfassungPage(
            timeViewModel = timeViewModel,
            onBack = { sub = null },
        )
        SettingsSub.ABWESENHEIT -> AbwesenheitPage(
            absenceViewModel = absenceViewModel,
            onBack = { sub = null },
        )
    }
}

@Composable
private fun SettingsRoot(configRepository: ConfigRepository, onPick: (SettingsSub) -> Unit, onClose: () -> Unit) {
    HbScreenScaffold(
        appBar = {
            HbAppBar(
                eyebrow = stringResource(R.string.settings_eyebrow),
                title = stringResource(R.string.settings_overview),
                leftIcon = HbIcons.chevronLeft,
                onLeft = onClose,
                bordered = true,
            )
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Spacer(Modifier.size(8.dp))
            SettingsNavRow(
                icon = HbIcons.home,
                title = stringResource(R.string.settings_household),
                subtitle = stringResource(R.string.settings_household_sub),
                onClick = { onPick(SettingsSub.HOUSEHOLD) },
            )
            SettingsNavRow(
                icon = HbIcons.lock,
                title = stringResource(R.string.settings_account),
                subtitle = stringResource(R.string.settings_account_sub),
                onClick = { onPick(SettingsSub.KONTO) },
            )
            SettingsNavRow(
                icon = HbIcons.bell,
                title = stringResource(R.string.settings_notifications),
                subtitle = stringResource(R.string.settings_notifications_sub),
                onClick = { onPick(SettingsSub.NOTIFICATIONS) },
            )
            SettingsNavRow(
                icon = HbIcons.checkCircle,
                title = stringResource(R.string.settings_todos),
                subtitle = stringResource(R.string.settings_todos_sub),
                onClick = { onPick(SettingsSub.AUFGABEN) },
            )
            SettingsNavRow(
                icon = HbIcons.cart,
                title = stringResource(R.string.settings_shopping_cats),
                subtitle = stringResource(R.string.settings_shopping_cats_sub),
                onClick = { onPick(SettingsSub.SHOPPING) },
            )
            SettingsNavRow(
                icon = HbIcons.clock,
                title = stringResource(R.string.settings_time),
                subtitle = stringResource(R.string.settings_time_sub),
                onClick = { onPick(SettingsSub.ZEITERFASSUNG) },
            )
            SettingsNavRow(
                icon = HbIcons.calendar,
                title = stringResource(R.string.settings_absence),
                subtitle = stringResource(R.string.settings_absence_sub),
                onClick = { onPick(SettingsSub.ABWESENHEIT) },
            )
            // Language switcher (Issue #6) — flips the per-app locale (de/en) immediately and
            // persists it. Inline radio-style card so it needs no own subpage.
            LanguageCard()
            // Versionszeile (#626) — welcher Build läuft hier, App und Server. Abschluss der
            // Liste statt eigener Unterseite: rein informativ, nichts zum Einstellen.
            VersionFooter(configRepository)
        }
    }
}

/**
 * Version dieses App-Builds + die des Backends (#626). Die App-Version kommt aus BuildConfig
 * (gespeist aus der VERSION-Datei im Repo-Root), die Server-Version aus GET /version. Ein
 * fehlgeschlagener Abruf zeigt „nicht erreichbar" statt einer leeren Zeile — die Zeile ist beim
 * Debuggen genau dann interessant, wenn etwas nicht stimmt.
 */
@Composable
private fun VersionFooter(configRepository: ConfigRepository) {
    val unavailable = stringResource(R.string.settings_version_unavailable)
    var backend by remember { mutableStateOf("…") }
    LaunchedEffect(Unit) {
        configRepository.getVersion()
            .onSuccess { backend = formatVersion(it.version, it.commit) }
            .onFailure { backend = unavailable }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            stringResource(R.string.settings_version_app, formatVersion(BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA)),
            style = HbType.small.copy(fontSize = 12.5.sp),
            color = Hb.ink3,
        )
        Text(
            stringResource(R.string.settings_version_server, backend),
            style = HbType.small.copy(fontSize = 12.5.sp),
            color = Hb.ink3,
        )
    }
}

/** `1.1.0 (a1b2c3d)` bzw. nur `1.1.0`, wenn der Build keinen Commit kennt. */
private fun formatVersion(version: String, commit: String): String =
    if (commit.isBlank()) version else "$version ($commit)"

/**
 * Sprache / Language switcher (Issue #6). Two options (Deutsch/English) wired to
 * [LocaleManager], which uses AppCompat's per-app locales API; selecting one recreates the
 * activity so the whole UI re-renders in the new language right away. Styled like the other
 * settings rows (icon + title + subtitle), with a trailing segmented control for the choice.
 */
@Composable
private fun LanguageCard() {
    val current = LocaleManager.current()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        HbIcon(HbIcons.users, size = 21.dp, tint = Hb.ink2)
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.settings_language),
                style = HbType.rowTitle.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                color = Hb.ink,
            )
            Text(stringResource(R.string.settings_language_sub), style = HbType.small.copy(fontSize = 12.5.sp), color = Hb.ink3)
        }
        Row(
            Modifier.clip(HbPill).background(Hb.surface2, HbPill).padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            LanguageChip(
                label = stringResource(R.string.settings_language_de),
                active = current == LocaleManager.Language.GERMAN,
                onClick = { LocaleManager.set(LocaleManager.Language.GERMAN) },
            )
            LanguageChip(
                label = stringResource(R.string.settings_language_en),
                active = current == LocaleManager.Language.ENGLISH,
                onClick = { LocaleManager.set(LocaleManager.Language.ENGLISH) },
            )
        }
    }
}

@Composable
private fun LanguageChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(HbPill)
            .background(if (active) Hb.accent else Color.Transparent, HbPill)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = HbType.label.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            color = if (active) Hb.onAccent else Hb.ink2,
        )
    }
}

@Composable
private fun SettingsNavRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(HbRadiusSm)
            .clickable { onClick() }
            .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        HbIcon(icon, size = 21.dp, tint = Hb.ink2)
        Column(Modifier.weight(1f)) {
            Text(title, style = HbType.rowTitle.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold), color = Hb.ink)
            Text(subtitle, style = HbType.small.copy(fontSize = 12.5.sp), color = Hb.ink3)
        }
        HbIcon(HbIcons.chevronRight, size = 18.dp, tint = Hb.ink3)
    }
}

@Composable
private fun HouseholdPage(
    configRepository: ConfigRepository,
    initialName: String,
    onRenamed: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initialName) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val saveFailed = stringResource(R.string.common_save_failed)

    // Auto-clear the "Gespeichert" confirmation, mirroring the web's 2.5s timeout.
    LaunchedEffect(saved) { if (saved) { delay(2500); saved = false } }

    val save = {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty() && !saving) {
            saving = true
            error = null
            saved = false
            scope.launch {
                configRepository.updateHouseholdName(trimmed)
                    .onSuccess { persisted -> name = persisted; onRenamed(persisted); saved = true }
                    .onFailure { e -> error = e.message ?: saveFailed }
                saving = false
            }
        }
    }

    HbScreenScaffold(
        appBar = {
            HbAppBar(
                eyebrow = stringResource(R.string.settings_eyebrow),
                title = stringResource(R.string.settings_household),
                leftIcon = HbIcons.chevronLeft,
                onLeft = onBack,
                bordered = true,
            )
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Spacer(Modifier.size(10.dp))
            HbCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            stringResource(R.string.settings_household_name),
                            style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                            color = Hb.ink,
                        )
                        Text(
                            stringResource(R.string.settings_household_name_hint),
                            style = HbType.small.copy(fontSize = 12.5.sp),
                            color = Hb.ink3,
                        )
                    }
                    HbField(stringResource(R.string.common_field_name)) {
                        HbTextField(
                            value = name,
                            onValueChange = { name = it.take(60); saved = false; error = null },
                            placeholder = stringResource(R.string.settings_household_placeholder),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        HbButton(stringResource(R.string.action_save), onClick = save, enabled = !saving && name.trim().isNotEmpty())
                        if (saved) SavedHint()
                    }
                    if (error != null) ErrorText(error!!)
                }
            }
        }
    }
}

@Composable
private fun KontoPage(
    authRepository: AuthRepository,
    themeRepository: ThemeRepository,
    configRepository: ConfigRepository,
    currentUser: String?,
    onAvatarColorChanged: suspend () -> Unit,
    onLoggedOut: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmLogout by remember { mutableStateOf(false) }
    var confirmLogoutAll by remember { mutableStateOf(false) }
    var logoutAllError by remember { mutableStateOf<String?>(null) }

    val errPwMin = stringResource(R.string.settings_password_min)
    val errPwMismatch = stringResource(R.string.settings_password_mismatch)
    val errPwFailed = stringResource(R.string.settings_password_failed)

    LaunchedEffect(done) { if (done) { delay(3000); done = false } }

    val canSubmit = !saving && current.isNotEmpty() && next.isNotEmpty() && confirm.isNotEmpty()
    // Client-side checks mirror the web (length ≥ 8, confirm match) so the only server 400 is a
    // wrong current password — see AuthRepository.changePassword.
    val submit = {
        error = null
        done = false
        when {
            next.length < 8 -> error = errPwMin
            next != confirm -> error = errPwMismatch
            canSubmit -> {
                saving = true
                scope.launch {
                    authRepository.changePassword(current, next)
                        .onSuccess { current = ""; next = ""; confirm = ""; done = true }
                        .onFailure { e -> error = e.message ?: errPwFailed }
                    saving = false
                }
            }
        }
        Unit
    }

    HbScreenScaffold(
        appBar = {
            HbAppBar(eyebrow = stringResource(R.string.settings_eyebrow), title = stringResource(R.string.settings_account), leftIcon = HbIcons.chevronLeft, onLeft = onBack, bordered = true)
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Spacer(Modifier.size(10.dp))
            // Erscheinungsbild / theme picker (#244) — first card, mirroring the web Konto tab.
            ThemeCard(themeRepository)
            HbCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        HbAvatar(currentUser, size = 28.dp)
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.settings_change_password),
                                style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                                color = Hb.ink,
                            )
                            Text(
                                stringResource(R.string.settings_logged_in_as, displayName(currentUser)),
                                style = HbType.small.copy(fontSize = 12.5.sp),
                                color = Hb.ink3,
                            )
                        }
                    }
                    HbField(stringResource(R.string.settings_current_password)) {
                        HbTextField(value = current, onValueChange = { current = it; error = null; done = false }, password = true)
                    }
                    HbField(stringResource(R.string.settings_new_password)) {
                        HbTextField(value = next, onValueChange = { next = it; error = null; done = false }, password = true)
                    }
                    HbField(stringResource(R.string.settings_confirm_password)) {
                        HbTextField(value = confirm, onValueChange = { confirm = it; error = null; done = false }, password = true)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        HbButton(stringResource(R.string.settings_change_password), onClick = submit, icon = HbIcons.lock, enabled = canSubmit)
                        if (done) SavedHint(stringResource(R.string.settings_changed))
                    }
                    if (error != null) ErrorText(error!!)
                }
            }
            // Avatar-Farbe (#242): own-colour picker, gated on a known username (the avatar map
            // is keyed by it). Mirrors the web AvatarColorCard.
            if (currentUser != null) {
                AvatarColorCard(
                    currentUser = currentUser,
                    configRepository = configRepository,
                    onAvatarColorChanged = onAvatarColorChanged,
                )
            }
            // Abmelden (#141): the only UI caller of AuthRepository.logout(). Confirm first
            // (an accidental tap shouldn't sign you out), then clear the encrypted JWT and let
            // the auth-state observer in MainActivity route back to the login screen.
            HbCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            stringResource(R.string.settings_logout),
                            style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                            color = Hb.ink,
                        )
                        Text(
                            stringResource(R.string.settings_logout_hint),
                            style = HbType.small.copy(fontSize = 12.5.sp),
                            color = Hb.ink3,
                        )
                    }
                    HbButton(
                        stringResource(R.string.settings_logout),
                        onClick = { confirmLogout = true },
                        icon = HbIcons.logout,
                        variant = HbButtonVariant.Danger,
                    )
                }
            }
            // Überall abmelden (#654): revokes every session of this user server-side (all devices,
            // calendar-feed links), then signs this device out.
            HbCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            stringResource(R.string.settings_logout_all),
                            style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                            color = Hb.ink,
                        )
                        Text(
                            stringResource(R.string.settings_logout_all_hint),
                            style = HbType.small.copy(fontSize = 12.5.sp),
                            color = Hb.ink3,
                        )
                    }
                    HbButton(
                        stringResource(R.string.settings_logout_all),
                        onClick = { logoutAllError = null; confirmLogoutAll = true },
                        icon = HbIcons.logout,
                        variant = HbButtonVariant.Danger,
                    )
                    if (logoutAllError != null) ErrorText(logoutAllError!!)
                }
            }
        }
    }

    if (confirmLogoutAll) {
        val failed = stringResource(R.string.error_logout_all_failed)
        HbConfirmDialog(
            message = stringResource(R.string.settings_logout_all_confirm),
            confirmLabel = stringResource(R.string.settings_logout_all),
            onConfirm = {
                confirmLogoutAll = false
                scope.launch {
                    authRepository.logoutAll()
                        .onSuccess { onLoggedOut() }
                        .onFailure { e -> logoutAllError = e.message ?: failed }
                }
            },
            onDismiss = { confirmLogoutAll = false },
        )
    }

    if (confirmLogout) {
        HbConfirmDialog(
            message = stringResource(R.string.settings_logout_confirm),
            confirmLabel = stringResource(R.string.settings_logout),
            onConfirm = {
                confirmLogout = false
                scope.launch {
                    authRepository.logout()
                    onLoggedOut()
                }
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

/**
 * Erscheinungsbild / theme picker (#244) — the Android pendant of the web Konto tab's theme
 * SegmentedControl. A 3-way Hell/Dunkel/System control wired to [ThemeRepository]: selecting a
 * value applies it instantly app-wide (the repository's StateFlow drives HomeBaseTheme) and
 * persists it as a user_pref. Persistence is optimistic — on a failed PUT the choice still shows
 * and a non-blocking "couldn't save" hint appears (matching web). `System` follows the OS.
 */
@Composable
private fun ThemeCard(themeRepository: ThemeRepository) {
    val scope = rememberCoroutineScope()
    val current by themeRepository.theme.collectAsStateWithLifecycle()
    var saveFailed by remember { mutableStateOf(false) }

    val pick = { next: ThemePref ->
        if (next != current) {
            saveFailed = false
            scope.launch { saveFailed = !themeRepository.setTheme(next) }
        }
        Unit
    }

    HbCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    stringResource(R.string.settings_theme_title),
                    style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    color = Hb.ink,
                )
                Text(
                    stringResource(R.string.settings_theme_hint),
                    style = HbType.small.copy(fontSize = 12.5.sp),
                    color = Hb.ink3,
                )
            }
            Row(
                Modifier.clip(HbPill).background(Hb.surface2, HbPill).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ThemeChip(stringResource(R.string.settings_theme_light), current == ThemePref.LIGHT) { pick(ThemePref.LIGHT) }
                ThemeChip(stringResource(R.string.settings_theme_dark), current == ThemePref.DARK) { pick(ThemePref.DARK) }
                ThemeChip(stringResource(R.string.settings_theme_system), current == ThemePref.SYSTEM) { pick(ThemePref.SYSTEM) }
            }
            if (saveFailed) ErrorText(stringResource(R.string.settings_theme_save_failed))
        }
    }
}

/** One segment of the theme picker — same pill styling as [LanguageChip], sized to share a row of 3. */
@Composable
private fun RowScope.ThemeChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .weight(1f)
            .clip(HbPill)
            .background(if (active) Hb.accent else Color.Transparent, HbPill)
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = HbType.label.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            color = if (active) Hb.onAccent else Hb.ink2,
        )
    }
}

// The avatar-hue palette offered in the picker, mirroring web's AVATAR_HUE_SWATCHES (#242):
// 12 evenly-spaced points on the OKLCH hue wheel. Each renders as the real avatar circle
// (Hb.userColor → oklch(0.62, 0.09, h)), so a swatch matches the avatar it produces.
private val AVATAR_HUE_SWATCHES = listOf(0, 30, 60, 90, 120, 150, 180, 210, 240, 270, 300, 330)

/**
 * Avatar-colour picker (#242) — the Android pendant of the web's AvatarColorCard. A live preview of
 * the caller's own avatar plus a row: an "Automatisch" option (null → derived from the username hash)
 * and one swatch per [AVATAR_HUE_SWATCHES] hue. Selecting persists via PUT /users/me/avatar-color and
 * then refreshes the shared [LocalAvatarHues] map through [onAvatarColorChanged], so every avatar —
 * here and across the app — recolours without a restart; the partner sees it on their next roster
 * fetch. The current selection is read from the shared map (keyed by username), so it reflects that
 * app-wide state and updates after the refresh.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AvatarColorCard(
    currentUser: String,
    configRepository: ConfigRepository,
    onAvatarColorChanged: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val current = LocalAvatarHues.current[currentUser] // Int = override, null = automatic/derived
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val pick = { hue: Int? ->
        if (!saving && hue != current) {
            saving = true
            error = null
            scope.launch {
                configRepository.setMyAvatarColor(hue)
                    .onSuccess { onAvatarColorChanged() }
                    .onFailure { e -> error = e.message }
                saving = false
            }
        }
        Unit
    }

    HbCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        stringResource(R.string.settings_avatar_title),
                        style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                        color = Hb.ink,
                    )
                    Text(
                        stringResource(R.string.settings_avatar_hint),
                        style = HbType.small.copy(fontSize = 12.5.sp),
                        color = Hb.ink3,
                    )
                }
                // Live preview of the caller's own avatar in the chosen colour (reads the shared map).
                HbAvatar(currentUser, size = 34.dp)
            }
            Text(
                stringResource(R.string.settings_avatar_label),
                style = HbType.small.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                color = Hb.ink2,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Automatisch (derived) — the actual derived avatar so it's obvious which colour
                // "automatic" yields; selected when no override is set.
                AutoSwatch(
                    currentUser = currentUser,
                    active = current == null,
                    onClick = { pick(null) },
                )
                AVATAR_HUE_SWATCHES.forEach { hue ->
                    HueSwatch(
                        // Reuse the avatar colour mapping so the swatch equals the avatar it produces.
                        color = Hb.userColor(currentUser, hue),
                        active = current == hue,
                        onClick = { pick(hue) },
                    )
                }
            }
            if (error != null) ErrorText(error!!)
        }
    }
}

/** One colour swatch in the avatar picker; a ring marks the active selection. */
@Composable
private fun HueSwatch(color: Color, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .clip(HbPill)
            .background(color, HbPill)
            .then(
                if (active) {
                    Modifier
                        .border(2.dp, Hb.surface, HbPill)
                        .border(4.dp, Hb.ink2, HbPill)
                } else {
                    Modifier
                },
            )
            .clickable { onClick() },
    )
}

/** The "Automatisch" option — the derived avatar (no override) plus a label, ring when active. */
@Composable
private fun AutoSwatch(currentUser: String, active: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(HbPill)
            .background(Hb.surface2, HbPill)
            .then(if (active) Modifier.border(2.dp, Hb.ink2, HbPill) else Modifier)
            .clickable { onClick() }
            .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        // Force the derived hue regardless of the user's current override (CompositionLocal wins
        // inside HbAvatar, so we provide an empty override map for just this preview).
        CompositionLocalProvider(LocalAvatarHues provides emptyMap()) {
            HbAvatar(currentUser, size = 28.dp)
        }
        Text(
            stringResource(R.string.settings_avatar_auto),
            style = HbType.small.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            color = Hb.ink2,
        )
    }
}

@Composable
private fun NotificationsPage(configRepository: ConfigRepository, onBack: () -> Unit) {
    HbScreenScaffold(
        appBar = {
            HbAppBar(eyebrow = stringResource(R.string.settings_eyebrow), title = stringResource(R.string.settings_notifications), leftIcon = HbIcons.chevronLeft, onLeft = onBack, bordered = true)
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Spacer(Modifier.size(10.dp))
            // Morning briefing first (chronological), then the evening recap, then the recurring
            // safety-net — same order as the web's NotificationsSettings. The two digests share the
            // {time, enabled, sections} contract (only endpoint + copy differ, #189); the recurring
            // card is always-on, so just a time (#200).
            DigestCard(
                title = stringResource(R.string.settings_morning_digest),
                hint = stringResource(R.string.settings_morning_digest_hint),
                placeholder = "07:00",
                load = configRepository::getMorningDigest,
                save = configRepository::updateMorningDigest,
            )
            DigestCard(
                title = stringResource(R.string.settings_evening_digest),
                hint = stringResource(R.string.settings_evening_digest_hint),
                placeholder = "20:00",
                load = configRepository::getDigest,
                save = configRepository::updateDigest,
            )
            RecurringCard(configRepository = configRepository)
        }
    }
}

/**
 * Einstellungen → Aufgaben (#356). The Android pendant of the web's `TodosSettings`: household-wide
 * task-display options. Currently just the configurable "Erledigt"-window length; built to grow.
 */
@Composable
private fun AufgabenSettingsPage(configRepository: ConfigRepository, onBack: () -> Unit) {
    HbScreenScaffold(
        appBar = {
            HbAppBar(eyebrow = stringResource(R.string.settings_eyebrow), title = stringResource(R.string.settings_todos), leftIcon = HbIcons.chevronLeft, onLeft = onBack, bordered = true)
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Spacer(Modifier.size(10.dp))
            DoneWindowCard(configRepository = configRepository)
        }
    }
}

/**
 * "Erledigt"-history window length in days (#356). Mirrors the web's DoneWindowCard and the
 * RecurringCard plumbing: load-then-enable guard, client-side range validation (1..3650, same as
 * the backend), single-value PUT. The tasks view reads this value and applies it; the per-device
 * "Alle anzeigen" toggle (#340) still overrides it, and the counts stay on "today".
 * Labels mirror web/src/i18n/de.ts → settings.doneWindow*.
 */
@Composable
private fun DoneWindowCard(configRepository: ConfigRepository) {
    val scope = rememberCoroutineScope()
    // Kept as text so the number field can be cleared mid-edit; parsed + range-checked on save.
    var days by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val saveFailed = stringResource(R.string.common_save_failed)

    // Enable editing only after the GET lands, so a late response can't clobber a freshly-typed
    // value (same guard as the recurring + digest cards). A failed GET falls back to 14.
    LaunchedEffect(Unit) {
        configRepository.getDoneWindow()
            .onSuccess { days = it.days.toString() }
            .onFailure { days = "14" }
        loaded = true
    }
    LaunchedEffect(saved) { if (saved) { delay(2500); saved = false } }

    val dirty = { error = null; saved = false }
    val parsed = days.toIntOrNull()
    val valid = parsed != null && parsed in 1..3650
    val doSave = {
        if (loaded && valid && !saving) {
            saving = true
            error = null
            saved = false
            scope.launch {
                configRepository.updateDoneWindow(parsed!!)
                    .onSuccess { cfg -> days = cfg.days.toString(); saved = true }
                    .onFailure { e -> error = e.message ?: saveFailed }
                saving = false
            }
        }
        Unit
    }

    HbCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    stringResource(R.string.settings_done_window_title),
                    style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    color = Hb.ink,
                )
                Text(
                    stringResource(R.string.settings_done_window_hint),
                    style = HbType.small.copy(fontSize = 12.5.sp),
                    color = Hb.ink3,
                )
            }

            HbField(stringResource(R.string.settings_done_window_label)) {
                HbTextField(
                    value = days,
                    onValueChange = { input -> days = input.filter { it.isDigit() }.take(4); dirty() },
                    placeholder = "14",
                    mono = true,
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HbButton(stringResource(R.string.action_save), onClick = doSave, enabled = loaded && valid && !saving)
                if (saved) SavedHint()
            }
            Text(
                stringResource(R.string.settings_done_window_applies),
                style = HbType.small.copy(fontSize = 12.sp),
                color = Hb.ink3,
            )
            if (error != null) ErrorText(error!!)
        }
    }
}

// Section-id → localized label, mirroring web/src/i18n → settings.digestSections (#189). The
// backend's availableSections drives which rows show (in its display order); this only labels them,
// with a fallback to the raw id so a new server-side section never renders blank.
@Composable
private fun digestSectionLabel(id: String): String = when (id) {
    "evening_done_today" -> stringResource(R.string.digest_section_evening_done_today)
    "evening_new_inbox" -> stringResource(R.string.digest_section_evening_new_inbox)
    "evening_due_tomorrow" -> stringResource(R.string.digest_section_evening_due_tomorrow)
    "evening_absent_tomorrow" -> stringResource(R.string.digest_section_evening_absent_tomorrow)
    "evening_kita_tomorrow" -> stringResource(R.string.digest_section_evening_kita_tomorrow)
    "morning_due_today" -> stringResource(R.string.digest_section_morning_due_today)
    "morning_overdue" -> stringResource(R.string.digest_section_morning_overdue)
    "morning_inbox" -> stringResource(R.string.digest_section_morning_inbox)
    "morning_absent" -> stringResource(R.string.digest_section_morning_absent)
    "morning_kita" -> stringResource(R.string.digest_section_morning_kita)
    else -> id
}

/**
 * One Telegram-digest card (morning briefing or evening recap), the Android pendant of the web's
 * NotificationsSettings DigestCard (#189) — identical {time, enabled, sections} contract; only the
 * heading/hint/endpoint differ. On/off [enabled] toggles whether the digest sends; the section
 * checkbox group picks which content blocks it renders (driven by the backend's availableSections);
 * the time stays as before. `telegramConfigured` only drives the inactive hint — every control
 * stays editable regardless. Save sends all three fields in one PUT.
 */
@Composable
private fun DigestCard(
    title: String,
    hint: String,
    placeholder: String,
    load: suspend () -> Result<DigestConfigResponse>,
    save: suspend (time: String, enabled: Boolean, sections: List<String>) -> Result<DigestConfigResponse>,
) {
    val scope = rememberCoroutineScope()
    var time by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(true) }
    var telegramConfigured by remember { mutableStateOf(true) }
    var available by remember { mutableStateOf<List<String>>(emptyList()) }
    // Selected section ids; serialised back in `available` order on save so the payload is stable.
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val saveFailed = stringResource(R.string.common_save_failed)

    // Enable editing only after the GET lands, so a late response can't clobber freshly-typed
    // values (same guard as the household-name + web digest cards).
    LaunchedEffect(Unit) {
        load().onSuccess {
            time = it.time
            enabled = it.enabled
            telegramConfigured = it.telegramConfigured
            available = it.availableSections
            selected = it.sections.toSet()
        }
        loaded = true
    }
    LaunchedEffect(saved) { if (saved) { delay(2500); saved = false } }

    val dirty = { error = null; saved = false }
    val valid = time.matches(Regex("""\d{2}:\d{2}"""))
    val doSave = {
        if (loaded && valid && !saving) {
            saving = true
            error = null
            saved = false
            // Persist in the backend's display order so the stored value stays stable + readable.
            val sections = available.filter { it in selected }
            scope.launch {
                save(time, enabled, sections)
                    .onSuccess { cfg ->
                        time = cfg.time
                        enabled = cfg.enabled
                        selected = cfg.sections.toSet()
                        saved = true
                    }
                    .onFailure { e -> error = e.message ?: saveFailed }
                saving = false
            }
        }
        Unit
    }

    HbCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    title,
                    style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    color = Hb.ink,
                )
                Text(
                    hint,
                    style = HbType.small.copy(fontSize = 12.5.sp),
                    color = Hb.ink3,
                )
            }
            if (loaded && !telegramConfigured) {
                Text(
                    stringResource(R.string.settings_telegram_inactive),
                    style = HbType.small.copy(fontSize = 12.5.sp),
                    color = Hb.ink3,
                )
            }

            // On/off toggle (#189): a deselected digest skips sending entirely; the rest stays editable.
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(HbRadiusSm)
                    .clickable(enabled = loaded) { enabled = !enabled; dirty() }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HbCheck(checked = enabled, onCheckedChange = { if (loaded) { enabled = !enabled; dirty() } }, size = 22.dp)
                Text(stringResource(R.string.settings_digest_active), style = HbType.body.copy(fontSize = 14.sp), color = Hb.ink)
            }

            HbField(stringResource(R.string.settings_time_hhmm)) {
                HbTextField(
                    value = time,
                    onValueChange = { time = it.take(5); dirty() },
                    placeholder = placeholder,
                    mono = true,
                )
            }

            // Per-section checkbox group (#189): which content blocks this digest renders.
            if (available.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        stringResource(R.string.settings_digest_sections),
                        style = HbType.small.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                        color = Hb.ink2,
                    )
                    Text(
                        stringResource(R.string.settings_digest_sections_hint),
                        style = HbType.small.copy(fontSize = 12.sp),
                        color = Hb.ink3,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    available.forEach { id ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(HbRadiusSm)
                                .clickable(enabled = loaded) { toggleSection(id, selected) { selected = it }; dirty() }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            HbCheck(
                                checked = id in selected,
                                onCheckedChange = { if (loaded) { toggleSection(id, selected) { selected = it }; dirty() } },
                                size = 22.dp,
                            )
                            Text(
                                digestSectionLabel(id),
                                style = HbType.body.copy(fontSize = 14.sp),
                                color = Hb.ink,
                            )
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HbButton(stringResource(R.string.action_save), onClick = doSave, enabled = loaded && valid && !saving)
                if (saved) SavedHint()
            }
            Text(
                stringResource(R.string.settings_changes_next_run),
                style = HbType.small.copy(fontSize = 12.sp),
                color = Hb.ink3,
            )
            if (error != null) ErrorText(error!!)
        }
    }
}

/** Flips one section id in/out of [current], handing the new set to [onChange]. */
private fun toggleSection(id: String, current: Set<String>, onChange: (Set<String>) -> Unit) {
    onChange(if (id in current) current - id else current + id)
}

/**
 * Recurring-todo safety-net run time (#200) — the Android pendant of the web's NotificationsSettings
 * RecurringCard. The scheduler is always-on (it rolls overdue, still-open recurring todos forward to
 * the current period), so — unlike the digests — there's no enabled flag or section group, just a
 * validated HH:mm time. Same load-then-enable guard, HH:mm validation and persistence as the digest
 * cards. Labels mirror web/src/i18n/de.ts → settings.recurring*.
 */
@Composable
private fun RecurringCard(configRepository: ConfigRepository) {
    val scope = rememberCoroutineScope()
    var time by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val saveFailed = stringResource(R.string.common_save_failed)

    // Enable editing only after the GET lands, so a late response can't clobber a freshly-typed
    // value (same guard as the household-name + digest cards).
    LaunchedEffect(Unit) {
        configRepository.getRecurring().onSuccess { time = it.time }
        loaded = true
    }
    LaunchedEffect(saved) { if (saved) { delay(2500); saved = false } }

    val dirty = { error = null; saved = false }
    val valid = time.matches(Regex("""\d{2}:\d{2}"""))
    val doSave = {
        if (loaded && valid && !saving) {
            saving = true
            error = null
            saved = false
            scope.launch {
                configRepository.updateRecurring(time)
                    .onSuccess { cfg -> time = cfg.time; saved = true }
                    .onFailure { e -> error = e.message ?: saveFailed }
                saving = false
            }
        }
        Unit
    }

    HbCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    stringResource(R.string.settings_recurring_title),
                    style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    color = Hb.ink,
                )
                Text(
                    stringResource(R.string.settings_recurring_hint),
                    style = HbType.small.copy(fontSize = 12.5.sp),
                    color = Hb.ink3,
                )
            }

            HbField(stringResource(R.string.settings_time_hhmm)) {
                HbTextField(
                    value = time,
                    onValueChange = { time = it.take(5); dirty() },
                    placeholder = "00:30",
                    mono = true,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HbButton(stringResource(R.string.action_save), onClick = doSave, enabled = loaded && valid && !saving)
                if (saved) SavedHint()
            }
            Text(
                stringResource(R.string.settings_changes_next_run),
                style = HbType.small.copy(fontSize = 12.sp),
                color = Hb.ink3,
            )
            if (error != null) ErrorText(error!!)
        }
    }
}

/** Small "saved" confirmation row (check + label), shared by the settings pages. */
@Composable
private fun SavedHint(label: String = stringResource(R.string.settings_saved)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        HbIcon(HbIcons.check, size = 16.dp, tint = Hb.ink3)
        Text(label, style = HbType.small, color = Hb.ink3)
    }
}

/** Inline error line, shared by the settings pages. */
@Composable
private fun ErrorText(message: String) {
    Text(message, style = HbType.small.copy(fontSize = 13.sp), color = Hb.danger)
}

/**
 * Einstellungen → Zeiterfassung (#175). The Android pendant of the web's `TimeSettings`:
 * project management (rename/recolour/archive + "Archivierte anzeigen"), the Wochensoll
 * editor, and a CSV export with an optional date-range/project filter. Mirrors the web's
 * card grouping and labels. Project create stays on the tracker screen (start-a-timer flow);
 * this page owns the management actions that have no other entry point on Android.
 */
@Composable
private fun ZeiterfassungPage(timeViewModel: TimeViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val state by timeViewModel.uiState.collectAsStateWithLifecycle()
    var showTargets by remember { mutableStateOf(false) }
    var editProject by remember { mutableStateOf<ProjectDto?>(null) }
    var showArchived by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(toast) { if (toast != null) { delay(3500); toast = null } }

    // Active projects + archived ones that still carry a target, so an archived project's
    // Wochensoll stays editable — the same rule the tracker used before the move (#55).
    val targetProjects = state.projects.filter { p ->
        !p.archived || state.targets.any { it.projectId == p.id && (it.weeklyHours > 0 || it.isDefault) }
    }
    val configuredUsers = state.users.count { u ->
        state.targets.any { it.userId == u && (it.weeklyHours > 0 || it.isDefault) }
    }

    val activeProjects = state.projects.filter { !it.archived }
    val hasArchived = state.projects.any { it.archived }
    val shownProjects = if (showArchived) state.projects else activeProjects

    // Captured for the export callback, which runs outside composition.
    val csvChooser = stringResource(R.string.settings_csv_chooser)
    val exportFailed = stringResource(R.string.settings_export_failed)

    Box(Modifier.fillMaxSize()) {
        HbScreenScaffold(
            appBar = {
                HbAppBar(
                    eyebrow = stringResource(R.string.settings_eyebrow),
                    title = stringResource(R.string.settings_time),
                    leftIcon = HbIcons.chevronLeft,
                    onLeft = onBack,
                    bordered = true,
                )
            },
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Spacer(Modifier.size(10.dp))

                // --- Projekt-Verwaltung (mirrors web t.settings.projectsTitle/projectsHint) ---
                HbCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                stringResource(R.string.settings_projects),
                                style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                                color = Hb.ink,
                            )
                            Text(
                                stringResource(R.string.settings_projects_hint),
                                style = HbType.small.copy(fontSize = 12.5.sp),
                                color = Hb.ink3,
                            )
                        }
                        if (state.projects.isEmpty()) {
                            Text(
                                if (state.isLoading) stringResource(R.string.common_loading) else stringResource(R.string.settings_no_projects),
                                style = HbType.small.copy(fontSize = 12.5.sp),
                                color = Hb.ink3,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                shownProjects.forEach { p ->
                                    ProjectRow(
                                        project = p,
                                        onEdit = { editProject = p },
                                        onToggleArchive = { timeViewModel.setArchived(p.id, !p.archived) },
                                    )
                                }
                            }
                            if (hasArchived) {
                                Text(
                                    if (showArchived) stringResource(R.string.settings_hide_archived) else stringResource(R.string.settings_show_archived),
                                    style = HbType.small.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                                    color = Hb.accentInk,
                                    modifier = Modifier
                                        .clip(HbRadiusSm)
                                        .clickable { showArchived = !showArchived }
                                        .padding(vertical = 4.dp, horizontal = 2.dp),
                                )
                            }
                        }
                    }
                }

                // --- Wochensoll ---
                HbCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                stringResource(R.string.settings_weektargets),
                                style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                                color = Hb.ink,
                            )
                            Text(
                                stringResource(R.string.settings_weektargets_hint),
                                style = HbType.small.copy(fontSize = 12.5.sp),
                                color = Hb.ink3,
                            )
                        }
                        Text(
                            when {
                                state.projects.isEmpty() -> stringResource(R.string.settings_weektargets_no_project)
                                configuredUsers == 0 -> stringResource(R.string.settings_weektargets_none)
                                else -> stringResource(R.string.settings_weektargets_configured, configuredUsers, state.users.size)
                            },
                            style = HbType.small.copy(fontSize = 12.5.sp),
                            color = Hb.ink3,
                        )
                        HbButton(
                            stringResource(R.string.settings_weektargets_edit),
                            onClick = { showTargets = true },
                            icon = HbIcons.edit,
                            enabled = state.projects.isNotEmpty(),
                        )
                    }
                }

                // --- CSV-Export (mirrors web t.time.exportCsv / t.settings.exportOpen) ---
                HbCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                stringResource(R.string.settings_csv_export),
                                style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                                color = Hb.ink,
                            )
                            Text(
                                stringResource(R.string.settings_csv_export_hint),
                                style = HbType.small.copy(fontSize = 12.5.sp),
                                color = Hb.ink3,
                            )
                        }
                        HbButton(
                            stringResource(R.string.settings_csv_export_button),
                            onClick = { showExport = true },
                            icon = HbIcons.send,
                            variant = HbButtonVariant.Secondary,
                        )
                    }
                }
            }
        }

        // Reuses the tracker's editor (now internal); central settings is its only entry point.
        if (showTargets) {
            TargetsSheet(
                users = state.users,
                projects = targetProjects,
                targets = state.targets,
                onSave = { changes -> timeViewModel.saveTargets(changes); showTargets = false },
                onCreatePeriod = { validFrom -> timeViewModel.createTargetPeriod(state.users, validFrom) },
                onDeletePeriod = { validFrom -> timeViewModel.deleteTargetPeriod(state.users, validFrom) },
                onDismiss = { showTargets = false },
            )
        }

        editProject?.let { p ->
            ProjectEditSheet(
                project = p,
                onSave = { name, hex ->
                    timeViewModel.updateProject(p.id, name, hex)
                    editProject = null
                },
                onDismiss = { editProject = null },
            )
        }

        if (showExport) {
            ExportSheet(
                projects = state.projects,
                onExport = { from, to, projectId ->
                    showExport = false
                    timeViewModel.exportCsv(from, to, projectId) { result ->
                        result
                            .onSuccess { bytes ->
                                FileShare.share(
                                    context,
                                    "zeiterfassung_export.csv",
                                    "text/csv",
                                    bytes,
                                    chooserTitle = csvChooser,
                                )
                            }
                            .onFailure { e -> toast = e.message ?: exportFailed }
                    }
                },
                onDismiss = { showExport = false },
            )
        }

        // Project mutations surface their failure via the shared ViewModel error channel;
        // export failures (separate callback path) use this local toast.
        (toast ?: state.error)?.let { msg ->
            HbToast(
                message = msg,
                icon = HbIcons.x,
                actionLabel = stringResource(R.string.action_ok),
                onAction = { toast = null; timeViewModel.clearError() },
            )
        }
    }
}

/** One project row in the management list: colour dot, name (archived suffix), edit + archive toggle. */
@Composable
private fun ProjectRow(project: ProjectDto, onEdit: () -> Unit, onToggleArchive: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(Modifier.size(11.dp).clip(RoundedCornerShape(4.dp)).background(Format.parseColor(project.color)))
        Text(
            if (project.archived) stringResource(R.string.settings_project_archived_suffix, project.name) else project.name,
            style = HbType.rowTitle.copy(fontSize = 14.5.sp),
            color = if (project.archived) Hb.ink3 else Hb.ink,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        HbIconButton(HbIcons.edit, onEdit, iconSize = 18.dp, tint = Hb.ink2, contentDescription = stringResource(R.string.cd_edit))
        HbIconButton(
            HbIcons.archive,
            onToggleArchive,
            iconSize = 18.dp,
            tint = if (project.archived) Hb.accentInk else Hb.ink2,
            contentDescription = stringResource(R.string.cd_archive),
        )
    }
}

/**
 * Rename / recolour an existing project (#175) — the create flow stays on the tracker.
 * Mirrors the tracker's NewProjectSheet (name field + swatch picker); the current colour
 * is matched against the palette so a custom (seed) colour still shows a sensible default.
 */
@Composable
private fun ProjectEditSheet(project: ProjectDto, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(project.name) }
    var selected by remember {
        mutableStateOf(
            Hb.projectSwatches.firstOrNull { hexOf(it).equals(project.color, ignoreCase = true) }
                ?: Hb.projectSwatches.first(),
        )
    }

    HbBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.settings_project_edit_title),
        footer = {
            HbButton(
                stringResource(R.string.action_cancel),
                onClick = onDismiss,
                variant = HbButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
            HbButton(
                stringResource(R.string.action_save),
                onClick = { if (name.isNotBlank()) onSave(name.trim(), hexOf(selected)) },
                variant = HbButtonVariant.Primary,
                enabled = name.isNotBlank(),
                modifier = Modifier.weight(1f),
            )
        },
    ) {
        HbField(stringResource(R.string.common_field_name)) {
            HbTextField(value = name, onValueChange = { name = it }, placeholder = stringResource(R.string.time_project_name_placeholder))
        }
        HbField(stringResource(R.string.time_field_color)) {
            Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                Hb.projectSwatches.forEach { color ->
                    val isActive = color == selected
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(color, RoundedCornerShape(11.dp))
                            .then(
                                if (isActive) {
                                    Modifier
                                        .border(2.dp, Hb.surface, RoundedCornerShape(11.dp))
                                        .border(4.dp, Hb.ink2, RoundedCornerShape(13.dp))
                                } else {
                                    Modifier
                                },
                            )
                            .clickable { selected = color },
                    )
                }
            }
        }
    }
}

/**
 * CSV export filter (#175): optional from/to dates + project, mirroring the web ExportModal.
 * Dates are turned into the day's local start/end and sent as ISO-8601 instants (the same
 * conversion the web does); an empty form exports every completed entry. Archived projects
 * stay selectable so their history can still be exported.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportSheet(
    projects: List<ProjectDto>,
    onExport: (from: String?, to: String?, projectId: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    var from by remember { mutableStateOf<LocalDate?>(null) }
    var to by remember { mutableStateOf<LocalDate?>(null) }
    var projectId by remember { mutableStateOf("") }

    val projectName = projects.firstOrNull { it.id == projectId }?.name ?: stringResource(R.string.settings_all_projects)
    val allProjectsLabel = stringResource(R.string.settings_all_projects)

    HbBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.settings_export_title),
        footer = {
            HbButton(
                stringResource(R.string.action_cancel),
                onClick = onDismiss,
                variant = HbButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
            HbButton(
                stringResource(R.string.action_export),
                onClick = {
                    onExport(
                        from?.atStartOfDay(zone)?.toInstant()?.toString(),
                        to?.plusDays(1)?.atStartOfDay(zone)?.minusNanos(1_000_000)?.toInstant()?.toString(),
                        projectId.takeIf { it.isNotEmpty() },
                    )
                },
                variant = HbButtonVariant.Primary,
                modifier = Modifier.weight(1f),
            )
        },
    ) {
        Text(
            stringResource(R.string.settings_csv_export_hint),
            style = HbType.small.copy(fontSize = 12.5.sp),
            color = Hb.ink3,
        )
        HbField(stringResource(R.string.settings_field_from)) { DateFilterField(from) { from = it } }
        HbField(stringResource(R.string.settings_field_to)) { DateFilterField(to) { to = it } }
        HbField(stringResource(R.string.settings_field_project)) {
            SettingsSelectField(
                value = projectName,
                options = listOf(allProjectsLabel to "") + projects.map { it.name to it.id },
                onSelect = { projectId = it },
            )
        }
    }
}

/** Optional date field for the export filter: shows dd.MM.yyyy or a placeholder; clearable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateFilterField(value: LocalDate?, onChange: (LocalDate?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(HbRadiusSm).background(Hb.surface, HbRadiusSm)
            .border(1.dp, Hb.line, HbRadiusSm).clickable { open = true }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            value?.let { "%02d.%02d.%04d".format(it.dayOfMonth, it.monthValue, it.year) } ?: stringResource(R.string.settings_date_any),
            style = HbType.body.copy(fontSize = 14.sp),
            color = if (value != null) Hb.ink else Hb.ink3,
            modifier = Modifier.weight(1f),
        )
        if (value != null) HbIconButton(HbIcons.x, { onChange(null) }, iconSize = 16.dp, tint = Hb.ink3, contentDescription = stringResource(R.string.cd_clear))
    }
    if (open) {
        val initialMillis = (value ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { ms ->
                        onChange(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate())
                    }
                    open = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

/** Dropdown select (label/value pairs) for the settings sheets — same look as the tracker's. */
@Composable
private fun SettingsSelectField(value: String, options: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clip(HbRadiusSm).background(Hb.surface, HbRadiusSm)
                .border(1.dp, Hb.line, HbRadiusSm).clickable { open = true }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(value, style = HbType.body.copy(fontSize = 14.sp), color = Hb.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            HbIcon(HbIcons.chevronDown, size = 16.dp, tint = Hb.ink3)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (label, v) ->
                DropdownMenuItem(text = { Text(label, style = HbType.body, color = Hb.ink) }, onClick = { onSelect(v); open = false })
            }
        }
    }
}

/** Hex string of a Compose colour (`#RRGGBB`), matching the tracker's `hexOf` and the API contract. */
private fun hexOf(color: Color): String = "#%06X".format(0xFFFFFF and color.toArgb())

// The Abwesenheit window the settings PUT accepts — so the year stepper can never produce a
// year the backend would reject (mirrors web AbwesenheitSettings' YEAR_MIN/MAX, #99).
private const val ABS_YEAR_MIN = 2000
private const val ABS_YEAR_MAX = 2200

/**
 * Einstellungen → Abwesenheit (#101). The Familienkalender configuration relocated into the
 * central hub — pendant of the web's `AbwesenheitSettings`. Reuses the shared [AbwSettingsPanel]
 * (the same body the calendar's gear sheet shows) and brings its own year stepper, since the
 * per-person Kontingente/Übertrag are annual. The calendar screen keeps its gear too, so this
 * is an additional, discoverable entry point rather than a move.
 */
@Composable
private fun AbwesenheitPage(absenceViewModel: AbsenceViewModel, onBack: () -> Unit) {
    val state by absenceViewModel.uiState.collectAsStateWithLifecycle()
    val data = state.data
    val userIds = data.users
    var year by rememberSaveable { mutableStateOf(LocalDate.now().year) }

    // Honour per-user avatar-hue overrides like the calendar, so any colour cue stays consistent.
    val avatarHues = LocalAvatarHues.current
    val ctx = remember(data, year, userIds, avatarHues) { buildContext(data, year, userIds, avatarHues) }

    HbScreenScaffold(
        appBar = {
            HbAppBar(
                eyebrow = stringResource(R.string.settings_eyebrow),
                title = stringResource(R.string.settings_absence),
                leftIcon = HbIcons.chevronLeft,
                onLeft = onBack,
                bordered = true,
            )
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Spacer(Modifier.size(10.dp))
            HbCard {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                stringResource(R.string.settings_absence_quotas),
                                style = HbType.rowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                                color = Hb.ink,
                            )
                            Text(
                                stringResource(R.string.settings_absence_quotas_hint),
                                style = HbType.small.copy(fontSize = 12.5.sp),
                                color = Hb.ink3,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            HbIconButton(
                                HbIcons.chevronLeft,
                                { year = (year - 1).coerceIn(ABS_YEAR_MIN, ABS_YEAR_MAX) },
                                iconSize = 18.dp,
                                contentDescription = stringResource(R.string.cd_prev_year),
                            )
                            Text("$year", style = HbType.mono(16.0, FontWeight.SemiBold), color = Hb.ink)
                            HbIconButton(
                                HbIcons.chevronRight,
                                { year = (year + 1).coerceIn(ABS_YEAR_MIN, ABS_YEAR_MAX) },
                                iconSize = 18.dp,
                                contentDescription = stringResource(R.string.cd_next_year),
                            )
                        }
                    }
                    when {
                        state.isLoading && userIds.isEmpty() ->
                            Text(stringResource(R.string.common_loading), style = HbType.small.copy(fontSize = 12.5.sp), color = Hb.ink3)
                        userIds.isEmpty() ->
                            Text(stringResource(R.string.absence_load_failed), style = HbType.small.copy(fontSize = 12.5.sp), color = Hb.ink3)
                        else -> AbwSettingsPanel(ctx, data, userIds, year, absenceViewModel)
                    }
                }
            }
        }
    }
}
