package com.flockyou.service.telephony;

import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyCallback;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

/**
 * TelephonyCallback for the satellite monitor that drops null payloads. Java for the same
 * reason as {@link NullSafeCellCallback}: a Kotlin override would crash on the null.
 */
@RequiresApi(31)
public abstract class NullSafeSignalCallback extends TelephonyCallback implements
        TelephonyCallback.ServiceStateListener,
        TelephonyCallback.SignalStrengthsListener {

    protected abstract void onService(@NonNull ServiceState state);

    protected abstract void onSignal(@NonNull SignalStrength signal);

    @Override
    public final void onServiceStateChanged(@Nullable ServiceState serviceState) {
        if (serviceState != null) onService(serviceState);
    }

    @Override
    public final void onSignalStrengthsChanged(@Nullable SignalStrength signalStrength) {
        if (signalStrength != null) onSignal(signalStrength);
    }
}
