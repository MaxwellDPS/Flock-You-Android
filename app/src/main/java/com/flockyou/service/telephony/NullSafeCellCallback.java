package com.flockyou.service.telephony;

import android.telephony.CellInfo;
import android.telephony.ServiceState;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.util.List;

/**
 * TelephonyCallback for the cell watchers that drops null payloads.
 *
 * <p>Why this is Java: the SDK marks these parameters {@code @NonNull}, so a Kotlin override
 * must declare them non-null and the compiler then checks them on entry. Some Android 12
 * builds deliver a null cell list right after registration (issue #211, Galaxy Z Fold3,
 * API 32), and that check crashed the scanning process on every start. Java adds no such
 * check. A null carries no reading, so it is ignored, as the pre-API 31 listener does.
 */
@RequiresApi(31)
public abstract class NullSafeCellCallback extends TelephonyCallback implements
        TelephonyCallback.CellInfoListener,
        TelephonyCallback.ServiceStateListener,
        TelephonyCallback.DisplayInfoListener {

    protected abstract void onCells(@NonNull List<CellInfo> cells);

    protected abstract void onService(@NonNull ServiceState state);

    protected abstract void onDisplay(@NonNull TelephonyDisplayInfo info);

    @Override
    public final void onCellInfoChanged(@Nullable List<CellInfo> cellInfo) {
        if (cellInfo != null) onCells(cellInfo);
    }

    @Override
    public final void onServiceStateChanged(@Nullable ServiceState serviceState) {
        if (serviceState != null) onService(serviceState);
    }

    @Override
    public final void onDisplayInfoChanged(@Nullable TelephonyDisplayInfo displayInfo) {
        if (displayInfo != null) onDisplay(displayInfo);
    }
}
