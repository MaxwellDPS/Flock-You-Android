package com.flockyou.ui.screens

import androidx.biometric.BiometricManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.LockMethod
import com.flockyou.data.SecuritySettings
import com.flockyou.security.AppLockManager
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecuritySettingsScreen(
    appLockManager: AppLockManager,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by appLockManager.settings.collectAsStateWithLifecycle(initialValue = SecuritySettings())

    var showSetPinDialog by remember { mutableStateOf(false) }
    var showChangePinDialog by remember { mutableStateOf(false) }
    var showRemovePinDialog by remember { mutableStateOf(false) }

    val biometricManager = remember { BiometricManager.from(context) }
    // Re-check on every resume: the user may enroll (or remove) a fingerprint in system
    // settings and come back to this screen without it being recreated.
    val resumeTick by rememberResumeTick()
    val canUseBiometric = remember(resumeTick) {
        biometricManager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }
    val biometricStatus = remember(resumeTick) {
        when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)) {
            BiometricManager.BIOMETRIC_SUCCESS -> "Available"
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "No hardware"
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "Unavailable"
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "Not enrolled"
            else -> "Unknown"
        }
    }

    val isPinSet = appLockManager.isPinSet()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Security") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // App Lock Section
            item {
                Text(
                    text = "APP LOCK",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = if (settings.appLockEnabled)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Enable App Lock",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (settings.appLockEnabled)
                                    "App is protected"
                                else
                                    "Require authentication to access app",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.appLockEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    if (enabled && !isPinSet && !canUseBiometric) {
                                        showSetPinDialog = true
                                    } else {
                                        appLockManager.setAppLockEnabled(enabled)
                                        // Auto-select appropriate lock method when enabling
                                        if (enabled && settings.lockMethod == LockMethod.NONE) {
                                            when {
                                                isPinSet && canUseBiometric -> appLockManager.setLockMethod(LockMethod.PIN_OR_BIOMETRIC)
                                                canUseBiometric -> appLockManager.setLockMethod(LockMethod.BIOMETRIC)
                                                isPinSet -> appLockManager.setLockMethod(LockMethod.PIN)
                                            }
                                        }
                                    }
                                }
                            },
                            enabled = isPinSet || canUseBiometric || settings.appLockEnabled
                        )
                    }
                }
            }

            // Lock Method
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Lock Method",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        // PIN option
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = isPinSet) {
                                    scope.launch {
                                        appLockManager.setLockMethod(LockMethod.PIN)
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.lockMethod == LockMethod.PIN,
                                onClick = {
                                    if (isPinSet) {
                                        scope.launch { appLockManager.setLockMethod(LockMethod.PIN) }
                                    }
                                },
                                enabled = isPinSet
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "PIN",
                                    color = if (isPinSet) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = if (isPinSet) "PIN is set" else "Set up PIN first",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Biometric option
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = canUseBiometric) {
                                    scope.launch {
                                        appLockManager.setLockMethod(LockMethod.BIOMETRIC)
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.lockMethod == LockMethod.BIOMETRIC,
                                onClick = {
                                    if (canUseBiometric) {
                                        scope.launch { appLockManager.setLockMethod(LockMethod.BIOMETRIC) }
                                    }
                                },
                                enabled = canUseBiometric
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Biometric",
                                    color = if (canUseBiometric) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Status: $biometricStatus",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // PIN or Biometric option
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = isPinSet && canUseBiometric) {
                                    scope.launch {
                                        appLockManager.setLockMethod(LockMethod.PIN_OR_BIOMETRIC)
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.lockMethod == LockMethod.PIN_OR_BIOMETRIC,
                                onClick = {
                                    if (isPinSet && canUseBiometric) {
                                        scope.launch { appLockManager.setLockMethod(LockMethod.PIN_OR_BIOMETRIC) }
                                    }
                                },
                                enabled = isPinSet && canUseBiometric
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "PIN or Biometric",
                                    color = if (isPinSet && canUseBiometric) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Use either method to unlock",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // PIN Management
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "PIN MANAGEMENT",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                if (isPinSet) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showChangePinDialog = true }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Change PIN",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "Update your security PIN",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSetPinDialog = true }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Set Up PIN",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "Create a 4-8 digit PIN",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (isPinSet) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showRemovePinDialog = true },
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Remove PIN",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = "Delete your PIN (disables PIN-based lock)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Lock Behavior
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "LOCK BEHAVIOR",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ExitToApp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Lock on Background",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Lock when app goes to background",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.lockOnBackground,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    appLockManager.setLockOnBackground(enabled)
                                }
                            }
                        )
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    // Local thumb state; the store is written once when the drag ends.
                    // Keyed by the persisted value so a change made elsewhere resyncs it.
                    var localLockTimeout by remember(settings.lockTimeoutSeconds) {
                        mutableFloatStateOf(settings.lockTimeoutSeconds.toFloat())
                    }
                    val localLockTimeoutSeconds = localLockTimeout.toInt()
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Timer,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Lock Timeout",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = when (localLockTimeoutSeconds) {
                                        0 -> "Lock immediately"
                                        -1 -> "Only on app restart"
                                        else -> "Lock after $localLockTimeoutSeconds seconds"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Slider(
                            value = localLockTimeout,
                            onValueChange = { localLockTimeout = it },
                            onValueChangeFinished = {
                                val seconds = localLockTimeout.toInt()
                                scope.launch {
                                    appLockManager.setLockTimeoutSeconds(seconds)
                                }
                            },
                            valueRange = 0f..120f,
                            steps = 7 // 0, 15, 30, 45, 60, 75, 90, 105, 120
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Immediate",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "2 min",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    // Set PIN Dialog
    if (showSetPinDialog) {
        SetPinDialog(
            appLockManager = appLockManager,
            onDismiss = { showSetPinDialog = false },
            onPinSet = { showSetPinDialog = false }
        )
    }

    // Change PIN Dialog
    if (showChangePinDialog) {
        ChangePinDialog(
            appLockManager = appLockManager,
            onDismiss = { showChangePinDialog = false },
            onPinChanged = {
                showChangePinDialog = false
            }
        )
    }

    // Remove PIN Dialog
    if (showRemovePinDialog) {
        RemovePinDialog(
            appLockManager = appLockManager,
            biometricAvailable = canUseBiometric,
            onDismiss = { showRemovePinDialog = false },
            onPinRemoved = {
                showRemovePinDialog = false
            }
        )
    }
}

@Composable
private fun SetPinDialog(
    appLockManager: AppLockManager,
    onDismiss: () -> Unit,
    onPinSet: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var step by remember { mutableStateOf(1) } // 1 = enter, 2 = confirm

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Lock, contentDescription = null) },
        title = { Text(if (step == 1) "Set PIN" else "Confirm PIN") },
        text = {
            Column {
                Text(
                    text = if (step == 1) "Enter a 4-8 digit PIN" else "Re-enter your PIN to confirm",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = if (step == 1) pin else confirmPin,
                    onValueChange = { value ->
                        if (value.length <= 8 && value.all { it.isDigit() }) {
                            if (step == 1) pin = value else confirmPin = value
                            error = null
                        }
                    },
                    label = { Text("PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (step == 1) {
                        // Report weak PINs here instead of failing silently at the end
                        val complexityError = appLockManager.validatePinComplexity(pin)
                        if (complexityError != null) {
                            error = complexityError
                        } else {
                            step = 2
                        }
                    } else {
                        if (confirmPin != pin) {
                            error = "PINs don't match"
                            confirmPin = ""
                        } else if (!isSaving) {
                            isSaving = true
                            scope.launch {
                                try {
                                    val saveError = appLockManager.setPinChecked(pin)
                                    if (saveError == null) {
                                        onPinSet()
                                    } else {
                                        error = saveError
                                        step = 1
                                        pin = ""
                                        confirmPin = ""
                                    }
                                } finally {
                                    isSaving = false
                                }
                            }
                        }
                    }
                },
                enabled = !isSaving
            ) {
                Text(if (step == 1) "Next" else "Set PIN")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (step == 2) {
                    step = 1
                    confirmPin = ""
                    error = null
                } else {
                    onDismiss()
                }
            }) {
                Text(if (step == 2) "Back" else "Cancel")
            }
        }
    )
}

@Composable
private fun ChangePinDialog(
    appLockManager: AppLockManager,
    onDismiss: () -> Unit,
    onPinChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf(1) } // 1 = current, 2 = new, 3 = confirm

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Edit, contentDescription = null) },
        title = {
            Text(
                when (step) {
                    1 -> "Enter Current PIN"
                    2 -> "Enter New PIN"
                    else -> "Confirm New PIN"
                }
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = when (step) {
                        1 -> currentPin
                        2 -> newPin
                        else -> confirmPin
                    },
                    onValueChange = { value ->
                        if (value.length <= 8 && value.all { it.isDigit() }) {
                            when (step) {
                                1 -> currentPin = value
                                2 -> newPin = value
                                else -> confirmPin = value
                            }
                            error = null
                        }
                    },
                    label = { Text("PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when (step) {
                        1 -> {
                            if (!isVerifying) {
                                isVerifying = true
                                scope.launch {
                                    try {
                                        if (!appLockManager.verifyPinAsync(currentPin)) {
                                            error = "Incorrect PIN"
                                            currentPin = ""
                                        } else {
                                            step = 2
                                        }
                                    } finally {
                                        isVerifying = false
                                    }
                                }
                            }
                        }
                        2 -> {
                            val complexityError = appLockManager.validatePinComplexity(newPin)
                            if (complexityError != null) {
                                error = complexityError
                            } else {
                                step = 3
                            }
                        }
                        else -> {
                            if (confirmPin != newPin) {
                                error = "PINs don't match"
                                confirmPin = ""
                            } else if (!isVerifying) {
                                isVerifying = true
                                scope.launch {
                                    try {
                                        // Only report success when the PIN was really saved
                                        val saveError = appLockManager.setPinChecked(newPin)
                                        if (saveError == null) {
                                            onPinChanged()
                                        } else {
                                            error = saveError
                                            step = 2
                                            newPin = ""
                                            confirmPin = ""
                                        }
                                    } finally {
                                        isVerifying = false
                                    }
                                }
                            }
                        }
                    }
                },
                enabled = !isVerifying
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(if (step == 3) "Change PIN" else "Next")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (step > 1) {
                        step--
                        error = null
                    } else {
                        onDismiss()
                    }
                },
                enabled = !isVerifying
            ) {
                Text(if (step > 1) "Back" else "Cancel")
            }
        }
    )
}

@Composable
private fun RemovePinDialog(
    appLockManager: AppLockManager,
    biometricAvailable: Boolean,
    onDismiss: () -> Unit,
    onPinRemoved: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = { Text("Remove PIN?") },
        text = {
            Column {
                Text(
                    text = "Enter your current PIN to confirm removal. This will disable PIN-based app lock.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { value ->
                        if (value.length <= 8 && value.all { it.isDigit() }) {
                            pin = value
                            error = null
                        }
                    },
                    label = { Text("Current PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (!isVerifying) {
                        isVerifying = true
                        scope.launch {
                            try {
                                if (appLockManager.verifyPinAsync(pin)) {
                                    // Also moves the lock method off PIN so the app lock is
                                    // not left "enabled" without anything to unlock with
                                    appLockManager.removePinAndUpdateLock(biometricAvailable)
                                    onPinRemoved()
                                } else {
                                    error = "Incorrect PIN"
                                    pin = ""
                                }
                            } finally {
                                isVerifying = false
                            }
                        }
                    }
                },
                enabled = !isVerifying,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                )
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onError
                    )
                } else {
                    Text("Remove PIN")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isVerifying
            ) {
                Text("Cancel")
            }
        }
    )
}
