package android.ext.settings;

import android.annotation.Hide;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.SystemApi;
import android.content.Context;
import android.provider.Settings;

import com.android.internal.R;

import static android.annotation.SystemApi.Client.MODULE_LIBRARIES;

@SystemApi(client = MODULE_LIBRARIES)
public class RemoteKeyProvisioningSettings {

    public static final int GRAPHENEOS_PROXY = 0;
    public static final int STANDARD_SERVER = 1;
    // DiamaneOS: no requests. Offered, and the default, only where needsNames() is true.
    @Hide
    public static final int OFF = 2;

    // DiamaneOS: the proxy choice uses the DiamaneOS proxy.
    private static final String GRAPHENEOS_PROXY_URL = "https://remoteprovisioning.diamaneos.de/v1";

    @Hide
    public static final IntSetting SERVER_SETTING = new IntSetting(
            Setting.Scope.GLOBAL, Settings.Global.REMOTE_KEY_PROVISIONING_SERVER,
            ctx -> needsNames(ctx) ? OFF : GRAPHENEOS_PROXY, // default
            STANDARD_SERVER, GRAPHENEOS_PROXY, OFF // valid values
    );

    /**
     * DiamaneOS: whether the device can provision keys only after its names were stored in KeyMint,
     * which Settings asks the user about.
     */
    @Hide
    public static boolean needsNames(@NonNull Context ctx) {
        return ctx.getResources().getBoolean(R.bool.config_remoteKeyProvisioningNeedsNames);
    }

    @Nullable
    public static String getServerUrlOverride(@NonNull Context ctx) {
        switch (SERVER_SETTING.get(ctx)) {
            case GRAPHENEOS_PROXY:
                return GRAPHENEOS_PROXY_URL;
            case OFF:
                // With an empty address the provisioning app makes no requests.
                return "";
            default:
                return null;
        }
    }

    private RemoteKeyProvisioningSettings() {}
}
