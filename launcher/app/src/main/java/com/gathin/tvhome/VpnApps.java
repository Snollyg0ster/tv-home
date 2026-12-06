package com.gathin.tvhome;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.VpnService;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Launchable apps registered with Android as VPN providers. */
final class VpnApps {
    record App(String packageName, String label) {}

    private VpnApps() {}

    static List<App> list(PackageManager packages) {
        List<App> apps = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo match : packages.queryIntentServices(new Intent(VpnService.SERVICE_INTERFACE), 0)) {
            if (match.serviceInfo == null || !Manifest.permission.BIND_VPN_SERVICE.equals(match.serviceInfo.permission)) continue;
            String pkg = match.serviceInfo.packageName;
            if (!seen.add(pkg) || !isLaunchable(packages, pkg)) continue;
            apps.add(new App(pkg, label(packages, pkg)));
        }
        Collator order = Collator.getInstance();
        apps.sort((a, b) -> {
            int byLabel = order.compare(a.label(), b.label());
            return byLabel != 0 ? byLabel : a.packageName().compareTo(b.packageName());
        });
        return apps;
    }

    static boolean isLaunchable(PackageManager packages, String pkg) {
        return pkg != null && !pkg.isEmpty() && (packages.getLeanbackLaunchIntentForPackage(pkg) != null
                || packages.getLaunchIntentForPackage(pkg) != null);
    }

    static String label(PackageManager packages, String pkg) {
        try {
            return packages.getApplicationLabel(packages.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException removed) {
            return pkg;
        }
    }
}
