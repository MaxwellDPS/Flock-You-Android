package com.flockyou.service.telephony;

import android.telephony.CellularIdentifierDisclosure;
import android.telephony.SecurityAlgorithmUpdate;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyCallback$CellularIdentifierDisclosedListener;
import android.telephony.TelephonyCallback$SecurityAlgorithmUpdateListener;
import android.telephony.TelephonyCallback$SecurityAlgorithmsListener;

import androidx.annotation.Keep;
import androidx.annotation.RequiresApi;

/**
 * TelephonyCallback that receives the platform's modem-reported security events:
 * ciphering/integrity algorithm changes and cellular identifier disclosures.
 *
 * <p>Why this is Java and why the odd imports: {@code TelephonyManager.registerTelephonyCallback}
 * works out which events to subscribe to with {@code instanceof} checks against the listener
 * interfaces, and later casts the callback to them. The callback object therefore has to
 * genuinely implement the framework interfaces; a {@code java.lang.reflect.Proxy} cannot be
 * used because it cannot also extend the {@code TelephonyCallback} class. The interfaces are
 * {@code @SystemApi} and missing from the public SDK, so same-named compile-time stubs live in
 * {@code app/src/main/java/android/telephony/}. Their binary names contain {@code $} (nested
 * interfaces of TelephonyCallback), which is a legal Java identifier character, so they are
 * declared as top-level types with a literal {@code $} in the name. At runtime the boot class
 * path wins, so on a platform that has the real interfaces this class implements those.
 *
 * <p>Assumed framework API (Android 16 line, {@code @SystemApi}, requires
 * READ_PRIVILEGED_PHONE_STATE; NOT verified against SDK stubs):
 * <pre>
 *   TelephonyCallback.SecurityAlgorithmsListener#onSecurityAlgorithmsChanged(SecurityAlgorithmUpdate)
 *   TelephonyCallback.CellularIdentifierDisclosedListener#onCellularIdentifierDisclosedChanged(CellularIdentifierDisclosure)
 * </pre>
 * If the names are wrong on a given release nothing crashes, but the feature does not work:
 * <ul>
 *   <li>the interface does not exist on the boot class path: the stub is used, the framework
 *       never matches it, {@code OemTelephonyMonitor} sees no platform listener and reports
 *       "not offered by this Android version";</li>
 *   <li>the interface exists but its method differs: {@code OemTelephonyMonitor} compares this
 *       class with the platform interface before registering ({@code ListenerSignatureCheck}),
 *       logs a warning and says so in the status; it still registers, because another method
 *       may match. Where the platform hides the interface's methods from reflection that check
 *       sees nothing. A call to a method this class lacks raises AbstractMethodError inside the
 *       executor passed at registration, which is wrapped in a catch-all that logs a warning
 *       per lost event.</li>
 * </ul>
 *
 * <p>Instantiated reflectively from Kotlin so the Kotlin compiler never has to resolve the
 * {@code $}-named supertypes. Keep the class and constructor: see {@code @Keep}.
 */
@Keep
@RequiresApi(31)
public final class OemSecurityCallback extends TelephonyCallback implements
        TelephonyCallback$SecurityAlgorithmsListener,
        TelephonyCallback$SecurityAlgorithmUpdateListener,
        TelephonyCallback$CellularIdentifierDisclosedListener {

    private final OemSecuritySink sink;

    @Keep
    public OemSecurityCallback(OemSecuritySink sink) {
        this.sink = sink;
    }

    @Override
    public void onSecurityAlgorithmsChanged(SecurityAlgorithmUpdate update) {
        if (update != null) {
            sink.onSecurityAlgorithmUpdate(update);
        }
    }

    @Override
    public void onCellularIdentifierDisclosedChanged(CellularIdentifierDisclosure disclosure) {
        if (disclosure != null) {
            sink.onIdentifierDisclosure(disclosure);
        }
    }
}
