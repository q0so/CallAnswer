package com.autoanswer.recorder.shizuku;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;

/**
 * Context that identifies itself as the "com.android.shell" package (uid 2000).
 * Used only inside the Shizuku user service, which runs with shell privileges.
 * Written in Java so that hidden-method overrides compile regardless of SDK stubs.
 */
public final class FakeContext extends ContextWrapper {
    public static final String PACKAGE_NAME = "com.android.shell";
    private static final int SHELL_UID = 2000;

    public FakeContext(Context base) {
        super(base);
    }

    @Override
    public String getPackageName() {
        return PACKAGE_NAME;
    }

    // Hidden in the public SDK, but overridden at runtime.
    public String getOpPackageName() {
        return PACKAGE_NAME;
    }

    public AttributionSource getAttributionSource() {
        return new AttributionSource.Builder(SHELL_UID).setPackageName(PACKAGE_NAME).build();
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }
}
