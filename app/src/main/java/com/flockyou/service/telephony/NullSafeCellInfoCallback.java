package com.flockyou.service.telephony;

import android.telephony.CellInfo;
import android.telephony.TelephonyManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.util.List;

/**
 * Answer to {@code requestCellInfoUpdate} that drops a null cell list. Java for the same
 * reason as {@link NullSafeCellCallback}: a Kotlin override would crash on the null.
 */
@RequiresApi(29)
public abstract class NullSafeCellInfoCallback extends TelephonyManager.CellInfoCallback {

    protected abstract void onCells(@NonNull List<CellInfo> cells);

    @Override
    public final void onCellInfo(@Nullable List<CellInfo> cellInfo) {
        if (cellInfo != null) onCells(cellInfo);
    }
}
