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
 * If the names are wrong on a given release the outcome is benign: either the interface does
 * not exist on the boot class path (the stub is used, the framework never matches it, no
 * events arrive) or the method differs (the framework's call raises AbstractMethodError inside
 * the executor passed at registration, which {@code OemTelephonyMonitor} wraps in a catch-all).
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
