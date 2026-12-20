@file:OptIn(ExperimentalMaterial3Api::class)

package app.spamshield.ui

import android.Manifest
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.spamshield.core.Action
import app.spamshield.core.CALLED_NUMBER_DAYS
import app.spamshield.core.NeighborMode
import app.spamshield.core.PhoneNumbers
import app.spamshield.core.Rule
import app.spamshield.data.AppSettings
import java.util.Calendar

@Composable
fun RulesScreen(vm: MainViewModel) {
    val settings = vm.settings.collectAsStateWithLifecycle().value ?: return

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ScreenTitle(
                "Rules",
                "Silence lets a call ring quietly so you can still see it. Block hangs up and leaves it in your call history.",
            )
        }
        items(Rule.entries.toList(), key = { it.name }) { rule ->
            RuleCard(rule, settings.action(rule), onAction = { vm.setAction(rule, it) }) {
                when (rule) {
                    Rule.FTC -> FtcOptions(settings, vm)
                    Rule.NEIGHBOR -> NeighborOptions(settings, vm)
                    Rule.COMMUNITY -> CommunityOptions(settings, vm)
                    Rule.QUIET_HOURS -> QuietHoursOptions(settings, vm)
                    else -> Unit
                }
            }
        }
        item { LetTheseRingCard(settings, vm) }
    }
}

/** Exceptions that win over the rules: repeat callers and numbers you've called. */
@Composable
private fun LetTheseRingCard(settings: AppSettings, vm: MainViewModel) {
    val callLogAllowed by vm.callLogAllowed.collectAsStateWithLifecycle()
    var denied by rememberSaveable { mutableStateOf(false) }
    val askForCallLog = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.refreshPermissions()
        if (granted) vm.setAllowCalledNumbers(true) else denied = true
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(vertical = 4.dp)) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                Text("Let these ring", style = MaterialTheme.typography.titleMedium)
                Text(
                    "These win over the rules above, so real people can still reach you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SwitchRow(
                "Repeat callers",
                "If a number calls again within ${settings.repeatMinutes} min, the second call rings normally. " +
                    "Not for numbers on your block list, reported as spam, or with a failed caller ID check.",
                settings.repeatCallers,
                vm::setRepeatCallers,
            )
            if (settings.repeatCallers) {
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                    Stepper("Within (minutes)", settings.repeatMinutes, 1..15, vm::setRepeatMinutes)
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            SwitchRow(
                "Numbers you've called",
                "Numbers you dialed in the last $CALLED_NUMBER_DAYS days ring normally, unless they're on your block list. " +
                    "Needs call log access; only outgoing calls are read, on this phone.",
                settings.allowCalledNumbers && callLogAllowed,
            ) { on ->
                when {
                    !on -> vm.setAllowCalledNumbers(false)
                    callLogAllowed -> vm.setAllowCalledNumbers(true)
                    else -> askForCallLog.launch(Manifest.permission.READ_CALL_LOG)
                }
            }
            if (denied && !callLogAllowed) {
                Text(
                    "Call log access was turned down. You can allow it in Settings → Apps → Spam Shield → Permissions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun QuietHoursOptions(settings: AppSettings, vm: MainViewModel) {
    val context = LocalContext.current
    fun pick(current: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(
            context,
            { _, hour, minute -> onPicked(hour * 60 + minute) },
            current / 60,
            current % 60,
            DateFormat.is24HourFormat(context),
        ).show()
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = { pick(settings.quietStart) { vm.setQuietHours(it, settings.quietEnd) } },
            modifier = Modifier.weight(1f),
        ) { Text("From ${clock(context, settings.quietStart)}") }
        OutlinedButton(
            onClick = { pick(settings.quietEnd) { vm.setQuietHours(settings.quietStart, it) } },
            modifier = Modifier.weight(1f),
        ) { Text("To ${clock(context, settings.quietEnd)}") }
    }
    Text(
        if (settings.quietStart == settings.quietEnd) {
            "Pick two different times."
        } else {
            "Contacts, your allow list, repeat callers and numbers you've called still ring."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Minutes after midnight as "10:00 PM" or "22:00", following the phone's 12/24-hour setting. */
private fun clock(context: Context, minutes: Int): String {
    val time = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, minutes / 60)
        set(Calendar.MINUTE, minutes % 60)
    }
    return DateFormat.getTimeFormat(context).format(time.time)
}

@Composable
private fun RuleCard(rule: Rule, action: Action, onAction: (Action) -> Unit, extras: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(rule.title, style = MaterialTheme.typography.titleMedium)
            Text(
                rule.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ActionSelector(action, onAction)
            if (action != Action.OFF && rule in setOf(Rule.FTC, Rule.NEIGHBOR, Rule.COMMUNITY, Rule.QUIET_HOURS)) {
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                extras()
            }
        }
    }
}

@Composable
private fun FtcOptions(settings: AppSettings, vm: MainViewModel) {
    val progress by vm.ftcProgress.collectAsStateWithLifecycle()
    val numbers by vm.ftcNumbers.collectAsStateWithLifecycle()

    Stepper("Reports needed", settings.ftcMinReports, 1..10, vm::setFtcMinReports)
    Text("Use reports from the last", style = MaterialTheme.typography.bodyMedium)
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(7, 14, 30, 60, 90).forEach { days ->
            FilterChip(
                selected = settings.ftcDays == days,
                onClick = { vm.setFtcDays(days) },
                label = { Text("$days days") },
            )
        }
    }
    val status = progress ?: if (settings.ftcUpdatedAt == 0L) {
        "Not downloaded yet"
    } else {
        String.format("%,d numbers on your phone · updated %s", numbers, relativeTime(settings.ftcUpdatedAt))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = vm::syncFtcNow, enabled = progress == null) { Text("Update now") }
    }
    if (settings.ftcError.isNotBlank() && progress == null) {
        Text(settings.ftcError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun NeighborOptions(settings: AppSettings, vm: MainViewModel) {
    var number by rememberSaveable { mutableStateOf(settings.myNumber) }
    val valid = PhoneNumbers.normalize(number)?.let { PhoneNumbers.isNanp(it) } == true

    OutlinedTextField(
        value = number,
        onValueChange = {
            number = it
            vm.setMyNumber(it)
        },
        label = { Text("Your phone number") },
        singleLine = true,
        isError = number.isNotBlank() && !valid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        supportingText = {
            Text(
                when {
                    number.isBlank() -> "Needed to spot look-alike numbers. It stays on this phone."
                    valid -> "Stays on this phone."
                    else -> "Enter your 10-digit number."
                }
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Text("Catch calls that share your", style = MaterialTheme.typography.bodyMedium)
    ChoiceRow(
        options = listOf(
            NeighborMode.SAME_PREFIX to "Area code + 3",
            NeighborMode.SAME_AREA_CODE to "Area code",
        ),
        selected = settings.neighborMode,
        onSelect = vm::setNeighborMode,
    )
    Text(
        if (settings.neighborMode == NeighborMode.SAME_PREFIX) {
            "Matches numbers like yours, e.g. 704-555-xxxx when you're 704-555-0199."
        } else {
            "Matches every unknown caller in your area code. Stricter, but local businesses get caught too."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CommunityOptions(settings: AppSettings, vm: MainViewModel) {
    var token by rememberSaveable { mutableStateOf(settings.communityToken) }

    Stepper("Reports needed", settings.communityMinVotes, 1..20, vm::setCommunityMinVotes)
    OutlinedTextField(
        value = token,
        onValueChange = {
            token = it
            vm.setCommunityToken(it)
        },
        label = { Text("PhoneBlock API key (optional)") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        "When an unknown number calls, it's sent to phoneblock.net to be checked. If the lookup takes too long, the call rings through.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
