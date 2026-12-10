package com.flockyou.service.telephony;

import androidx.annotation.Keep;

/**
 * Receives the raw platform objects from {@link OemSecurityCallback}.
 *
 * The arguments are typed {@code Object} on purpose: the real classes
 * ({@code android.telephony.SecurityAlgorithmUpdate},
 * {@code android.telephony.CellularIdentifierDisclosure}) are not in the SDK the app is
 * compiled against, so they are only ever read reflectively.
 */
@Keep
public interface OemSecuritySink {
    void onSecurityAlgorithmUpdate(Object update);

    void onIdentifierDisclosure(Object disclosure);
}
