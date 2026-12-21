package com.fongmi.android.tv.utils;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ChangedPackages;
import android.content.pm.FeatureInfo;
import android.content.pm.InstrumentationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.pm.PermissionGroupInfo;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.SharedLibraryInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.pm.VersionedPackage;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.UserHandle;

import com.fongmi.android.tv.App;
import com.fongmi.hook.Hook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * PackageManager façade used while third-party dex spiders run in process.
 *
 * <p>Remote interfaces check whether the client is an official 影视 / OK影视 build by
 * reading the package name and signing certificate. This app is a re-skinned fork with its
 * own applicationId and signing key, so those checks see a non-official client, print the
 * compatibility warning and may terminate or crash the process. This wrapper answers package
 * queries for the official FongMi package name with the official FongMi signing certificate
 * while delegating every other operation to the real PackageManager.
 */
@SuppressWarnings("deprecation")
public final class CompatPackageManager extends Hook {

    public static final String SPOOF_PACKAGE = "com.fongmi.android.tv";

    // Official FongMi/Release 5.9.3 signing certificate (X.509 DER, hex).
    // SHA-256: 72:23:DE:1A:AE:9E:09:11:0A:30:07:C9:80:AF:08:1B:16:09:A3:FE:C5:BB:BD:FA:7D:9C:ED:B3:52:51:10:A1
    private static final String FONGMI_CERT_HEX =
            "308202C1308201A9A00302010202040EB611B6300D06092A864886F70D01010B05003011310F300D06035504031306466F6E674D69301E170D323230" +
            "3733313032333035305A170D3437303732353032333035305A3011310F300D06035504031306466F6E674D6930820122300D06092A864886F70D0101" +
            "0105000382010F003082010A0282010100C1A5982F304D40794F2384F3F7D820568294143BDCBCAE11E4C6FB1470568897CAF38BA47F101C71F341AE" +
            "F2EC46524EA7968D21B16F0A62E417A3DDC8470BF1940AF5C7ADE701202C6D8D019DA26104635ED5805187473A863D784ABA610F3B0CCE7B40B66E62" +
            "A23C1D6BFE3DE88EA10A68B59E7AE81C04A60D9D059466403C9D8D4FA0BD688CAA0C94E98E6104B915F7FA992CF23BB8E9E92DC93815E7ADED62B2C2" +
            "40FE3E8AEAFEE690E338CF8F2BE815C959CB47CB30B68880598900B8302F5BA38A05D53E2B69572A2622626FDC63012C90C7B3E28EFD4710C496505F" +
            "756B295F1791DDAB84AD7F5F91A08379425E37FA323338E3F03552B803E74ADB130203010001A321301F301D0603551D0E041604140998AC13C55777" +
            "9C71AB007ADF1EF64415DFF86D300D06092A864886F70D01010B050003820101006E2F90B537952D0E363C06C0A8CB5F2FC83D7F49BBD1F3C1B582E9" +
            "84F08634EE93A85577014EB69D2F09766B8CA3A5CF401478B9B29AE150774B2CCAB7CDC94E6721C0DEFCD7C68A5EABDA8D0DEAD5725B7F09D6D72E99" +
            "F13074DE23ACF2510300C62B5BEACCCE011D6AED58094EAD0BC34A848EC415F412BBB6837C7892DEACDDDED21D0684C8D8A185AC4179BF3F2D599C36" +
            "E85E31FDBF54DB22B9CD2D815061028FD4D4C02E92F8FC87C279DF3BD96A13CEC01C69C1202905DB7978BC4CB7358EBEE67A99F01EA768EAF4E1BEB3" +
            "E8FB90FF2FFCF28AF761510DAA4E60FEA5B2F8ED2F7266FAA01CECC0CD043269F175BDEDD1A9F51CDB761FE73D948A9A54";

    private final PackageManager base;
    private final Signature officialSignature;

    public CompatPackageManager(PackageManager base) {
        super(FONGMI_CERT_HEX, SPOOF_PACKAGE);
        this.base = base;
        this.officialSignature = new Signature(FONGMI_CERT_HEX);
    }

    private ApplicationInfo spoofApplicationInfo(ApplicationInfo src) {
        if (src == null) {
            ApplicationInfo info = new ApplicationInfo();
            info.packageName = SPOOF_PACKAGE;
            info.name = App.class.getName();
            return info;
        }
        ApplicationInfo info = new ApplicationInfo(src);
        info.packageName = SPOOF_PACKAGE;
        return info;
    }

    private PackageInfo buildSpoofPackageInfo(int flags) {
        PackageInfo fake = new PackageInfo();
        fake.packageName = SPOOF_PACKAGE;
        try {
            int realFlags = flags & ~(PackageManager.GET_SIGNATURES | PackageManager.GET_SIGNING_CERTIFICATES);
            PackageInfo real = base.getPackageInfo(App.realPackageName(), realFlags);
            fake.versionCode = real.versionCode;
            fake.versionName = real.versionName;
            fake.firstInstallTime = real.firstInstallTime;
            fake.lastUpdateTime = real.lastUpdateTime;
            fake.applicationInfo = spoofApplicationInfo(real.applicationInfo);
            fake.requestedPermissions = real.requestedPermissions;
            fake.gids = real.gids;
        } catch (Throwable ignored) {
            try {
                fake.applicationInfo = spoofApplicationInfo(base.getApplicationInfo(App.realPackageName(), 0));
            } catch (Throwable ignored2) {
            }
        }
        fake.signatures = new Signature[]{officialSignature};
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                fake.signingInfo = new SigningInfo(
                        SigningInfo.VERSION_SIGNING_BLOCK_V3,
                        Collections.singletonList(officialSignature),
                        Collections.emptyList(),
                        Collections.singletonList(officialSignature));
            } catch (Throwable ignored) {
            }
        }
        return fake;
    }

    private boolean isSpoofPackage(String packageName) {
        return SPOOF_PACKAGE.equals(packageName);
    }

    private interface BaseCall<T> {
        T call() throws Exception;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException sneaky(Throwable throwable) throws E {
        throw (E) throwable;
    }

    private static <T> T call(BaseCall<T> call) {
        try {
            return call.call();
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw CompatPackageManager.<RuntimeException>sneaky(error);
        }
    }

    @Override
    public String getPackageName() {
        return SPOOF_PACKAGE;
    }

    @Override
    public PackageInfo getPackageInfo(String packageName, int flags) {
        if (isSpoofPackage(packageName)) return buildSpoofPackageInfo(flags);
        return call(() -> base.getPackageInfo(packageName, flags));
    }

    @Override
    public PackageInfo getPackageInfo(VersionedPackage versionedPackage, int flags) {
        if (versionedPackage != null && isSpoofPackage(versionedPackage.getPackageName())) return buildSpoofPackageInfo(flags);
        return call(() -> base.getPackageInfo(versionedPackage, flags));
    }

    @Override
    public PackageInfo getPackageArchiveInfo(String archiveFilePath, int flags) {
        try {
            if (archiveFilePath != null && App.get() != null) {
                String codePath = App.get().getPackageCodePath();
                String sourceDir = App.get().getApplicationInfo().sourceDir;
                if (archiveFilePath.equals(codePath) || archiveFilePath.equals(sourceDir)) {
                    return buildSpoofPackageInfo(flags);
                }
            }
        } catch (Throwable ignored) {
        }
        return base.getPackageArchiveInfo(archiveFilePath, flags);
    }

    @Override
    public ApplicationInfo getApplicationInfo(String packageName, int flags) {
        if (isSpoofPackage(packageName)) return call(() -> spoofApplicationInfo(base.getApplicationInfo(App.realPackageName(), flags)));
        return call(() -> base.getApplicationInfo(packageName, flags));
    }

    @Override
    public ActivityInfo getActivityInfo(ComponentName component, int flags) {
        return call(() -> base.getActivityInfo(component, flags));
    }

    @Override
    public ActivityInfo getReceiverInfo(ComponentName component, int flags) {
        return call(() -> base.getReceiverInfo(component, flags));
    }

    @Override
    public ServiceInfo getServiceInfo(ComponentName component, int flags) {
        return call(() -> base.getServiceInfo(component, flags));
    }

    @Override
    public ProviderInfo getProviderInfo(ComponentName component, int flags) {
        return call(() -> base.getProviderInfo(component, flags));
    }

    @Override
    public List<PackageInfo> getInstalledPackages(int flags) {
        List<PackageInfo> list = new ArrayList<>(base.getInstalledPackages(flags));
        boolean found = false;
        for (PackageInfo info : list) {
            if (info != null && SPOOF_PACKAGE.equals(info.packageName)) {
                found = true;
                break;
            }
        }
        if (!found) list.add(buildSpoofPackageInfo(flags));
        return list;
    }

    @Override
    public List<ApplicationInfo> getInstalledApplications(int flags) {
        List<ApplicationInfo> list = new ArrayList<>(base.getInstalledApplications(flags));
        boolean found = false;
        for (ApplicationInfo info : list) {
            if (info != null && SPOOF_PACKAGE.equals(info.packageName)) {
                found = true;
                break;
            }
        }
        if (!found) {
            try {
                list.add(spoofApplicationInfo(base.getApplicationInfo(App.realPackageName(), 0)));
            } catch (Throwable ignored) {
            }
        }
        return list;
    }

    @Override
    public int getPackageUid(String packageName, int flags) {
        if (isSpoofPackage(packageName)) return call(() -> base.getPackageUid(App.realPackageName(), flags));
        return call(() -> base.getPackageUid(packageName, flags));
    }

    @Override
    public int[] getPackageGids(String packageName) {
        if (isSpoofPackage(packageName)) return call(() -> base.getPackageGids(App.realPackageName()));
        return call(() -> base.getPackageGids(packageName));
    }

    @Override
    public int[] getPackageGids(String packageName, int flags) {
        if (isSpoofPackage(packageName)) return call(() -> base.getPackageGids(App.realPackageName(), flags));
        return call(() -> base.getPackageGids(packageName, flags));
    }

    @Override
    public String[] getPackagesForUid(int uid) {
        String[] packages = base.getPackagesForUid(uid);
        if (packages == null) return null;
        String[] out = packages.clone();
        for (int i = 0; i < out.length; i++) {
            if (App.realPackageName().equals(out[i])) out[i] = SPOOF_PACKAGE;
        }
        return out;
    }

    @Override
    public String getNameForUid(int uid) {
        String name = base.getNameForUid(uid);
        if (App.realPackageName().equals(name)) return SPOOF_PACKAGE;
        return name;
    }

    @Override
    public int checkPermission(String permName, String pkgName) {
        if (isSpoofPackage(pkgName)) return base.checkPermission(permName, App.realPackageName());
        return base.checkPermission(permName, pkgName);
    }

    @Override
    public int checkSignatures(String pkg1, String pkg2) {
        if (isSpoofPackage(pkg1)) pkg1 = App.realPackageName();
        if (isSpoofPackage(pkg2)) pkg2 = App.realPackageName();
        return base.checkSignatures(pkg1, pkg2);
    }

    @Override
    public int checkSignatures(int uid1, int uid2) {
        return base.checkSignatures(uid1, uid2);
    }

    @Override
    public Intent getLaunchIntentForPackage(String packageName) {
        if (isSpoofPackage(packageName)) return base.getLaunchIntentForPackage(App.realPackageName());
        return base.getLaunchIntentForPackage(packageName);
    }

    @Override
    public Intent getLeanbackLaunchIntentForPackage(String packageName) {
        if (isSpoofPackage(packageName)) return base.getLeanbackLaunchIntentForPackage(App.realPackageName());
        return base.getLeanbackLaunchIntentForPackage(packageName);
    }

    @Override
    public boolean hasSystemFeature(String name) {
        return base.hasSystemFeature(name);
    }

    @Override
    public boolean hasSystemFeature(String name, int version) {
        return base.hasSystemFeature(name, version);
    }

    @Override
    public FeatureInfo[] getSystemAvailableFeatures() {
        return base.getSystemAvailableFeatures();
    }

    @Override
    public String[] getSystemSharedLibraryNames() {
        return base.getSystemSharedLibraryNames();
    }

    @Override
    public List<SharedLibraryInfo> getSharedLibraries(int flags) {
        return base.getSharedLibraries(flags);
    }

    @Override
    public ChangedPackages getChangedPackages(int sequenceNumber) {
        return base.getChangedPackages(sequenceNumber);
    }

    @Override
    public ResolveInfo resolveActivity(Intent intent, int flags) {
        return base.resolveActivity(intent, flags);
    }

    @Override
    public List<ResolveInfo> queryIntentActivities(Intent intent, int flags) {
        return base.queryIntentActivities(intent, flags);
    }

    @Override
    public List<ResolveInfo> queryIntentActivityOptions(ComponentName caller, Intent[] specifics, Intent intent, int flags) {
        return base.queryIntentActivityOptions(caller, specifics, intent, flags);
    }

    @Override
    public List<ResolveInfo> queryBroadcastReceivers(Intent intent, int flags) {
        return base.queryBroadcastReceivers(intent, flags);
    }

    @Override
    public ResolveInfo resolveService(Intent intent, int flags) {
        return base.resolveService(intent, flags);
    }

    @Override
    public List<ResolveInfo> queryIntentServices(Intent intent, int flags) {
        return base.queryIntentServices(intent, flags);
    }

    @Override
    public List<ResolveInfo> queryIntentContentProviders(Intent intent, int flags) {
        return base.queryIntentContentProviders(intent, flags);
    }

    @Override
    public ProviderInfo resolveContentProvider(String name, int flags) {
        return base.resolveContentProvider(name, flags);
    }

    @Override
    public List<ProviderInfo> queryContentProviders(String processName, int uid, int flags) {
        return base.queryContentProviders(processName, uid, flags);
    }

    @Override
    public InstrumentationInfo getInstrumentationInfo(ComponentName className, int flags) {
        return call(() -> base.getInstrumentationInfo(className, flags));
    }

    @Override
    public List<InstrumentationInfo> queryInstrumentation(String targetPackage, int flags) {
        return base.queryInstrumentation(targetPackage, flags);
    }

    @Override
    public Drawable getDrawable(String packageName, int resid, ApplicationInfo appInfo) {
        return base.getDrawable(isSpoofPackage(packageName) ? App.realPackageName() : packageName, resid, appInfo);
    }

    @Override
    public Drawable getActivityIcon(ComponentName activityName) {
        return call(() -> base.getActivityIcon(activityName));
    }

    @Override
    public Drawable getActivityIcon(Intent intent) {
        return call(() -> base.getActivityIcon(intent));
    }

    @Override
    public Drawable getActivityBanner(ComponentName activityName) {
        return call(() -> base.getActivityBanner(activityName));
    }

    @Override
    public Drawable getActivityBanner(Intent intent) {
        return call(() -> base.getActivityBanner(intent));
    }

    @Override
    public Drawable getDefaultActivityIcon() {
        return base.getDefaultActivityIcon();
    }

    @Override
    public Drawable getApplicationIcon(ApplicationInfo info) {
        return base.getApplicationIcon(info);
    }

    @Override
    public Drawable getApplicationIcon(String packageName) {
        return call(() -> base.getApplicationIcon(isSpoofPackage(packageName) ? App.realPackageName() : packageName));
    }

    @Override
    public Drawable getApplicationBanner(ApplicationInfo info) {
        return base.getApplicationBanner(info);
    }

    @Override
    public Drawable getApplicationBanner(String packageName) {
        return call(() -> base.getApplicationBanner(isSpoofPackage(packageName) ? App.realPackageName() : packageName));
    }

    @Override
    public Drawable getActivityLogo(ComponentName activityName) {
        return call(() -> base.getActivityLogo(activityName));
    }

    @Override
    public Drawable getActivityLogo(Intent intent) {
        return call(() -> base.getActivityLogo(intent));
    }

    @Override
    public Drawable getApplicationLogo(ApplicationInfo info) {
        return base.getApplicationLogo(info);
    }

    @Override
    public Drawable getApplicationLogo(String packageName) {
        return call(() -> base.getApplicationLogo(isSpoofPackage(packageName) ? App.realPackageName() : packageName));
    }

    @Override
    public Drawable getUserBadgedIcon(Drawable icon, UserHandle user) {
        return base.getUserBadgedIcon(icon, user);
    }

    @Override
    public Drawable getUserBadgedDrawableForDensity(Drawable drawable, UserHandle user, android.graphics.Rect badgeLocation, int badgeDensity) {
        return base.getUserBadgedDrawableForDensity(drawable, user, badgeLocation, badgeDensity);
    }

    @Override
    public CharSequence getUserBadgedLabel(CharSequence label, UserHandle user) {
        return base.getUserBadgedLabel(label, user);
    }

    @Override
    public CharSequence getText(String packageName, int resid, ApplicationInfo appInfo) {
        return base.getText(isSpoofPackage(packageName) ? App.realPackageName() : packageName, resid, appInfo);
    }

    @Override
    public XmlResourceParser getXml(String packageName, int resid, ApplicationInfo appInfo) {
        return base.getXml(isSpoofPackage(packageName) ? App.realPackageName() : packageName, resid, appInfo);
    }

    @Override
    public CharSequence getApplicationLabel(ApplicationInfo info) {
        return base.getApplicationLabel(info);
    }

    @Override
    public Resources getResourcesForActivity(ComponentName activityName) {
        return call(() -> base.getResourcesForActivity(activityName));
    }

    @Override
    public Resources getResourcesForApplication(ApplicationInfo app) {
        return call(() -> base.getResourcesForApplication(app));
    }

    @Override
    public Resources getResourcesForApplication(String appPackageName) {
        return call(() -> base.getResourcesForApplication(isSpoofPackage(appPackageName) ? App.realPackageName() : appPackageName));
    }

    @Override
    public PermissionInfo getPermissionInfo(String name, int flags) {
        return call(() -> base.getPermissionInfo(name, flags));
    }

    @Override
    public List<PermissionInfo> queryPermissionsByGroup(String group, int flags) {
        return call(() -> base.queryPermissionsByGroup(group, flags));
    }

    @Override
    public PermissionGroupInfo getPermissionGroupInfo(String name, int flags) {
        return call(() -> base.getPermissionGroupInfo(name, flags));
    }

    @Override
    public List<PermissionGroupInfo> getAllPermissionGroups(int flags) {
        return base.getAllPermissionGroups(flags);
    }

    @Override
    public List<PackageInfo> getPackagesHoldingPermissions(String[] permissions, int flags) {
        return base.getPackagesHoldingPermissions(permissions, flags);
    }

    @Override
    public boolean isInstantApp() {
        return base.isInstantApp();
    }

    @Override
    public boolean isInstantApp(String packageName) {
        return base.isInstantApp(isSpoofPackage(packageName) ? App.realPackageName() : packageName);
    }

    @Override
    public int getInstantAppCookieMaxBytes() {
        return base.getInstantAppCookieMaxBytes();
    }

    @Override
    public byte[] getInstantAppCookie() {
        return base.getInstantAppCookie();
    }

    @Override
    public void clearInstantAppCookie() {
        base.clearInstantAppCookie();
    }

    @Override
    public void updateInstantAppCookie(byte[] cookie) {
        base.updateInstantAppCookie(cookie);
    }

    @Override
    public void setComponentEnabledSetting(ComponentName componentName, int newState, int flags) {
        base.setComponentEnabledSetting(componentName, newState, flags);
    }

    @Override
    public int getComponentEnabledSetting(ComponentName componentName) {
        return base.getComponentEnabledSetting(componentName);
    }

    @Override
    public void setApplicationEnabledSetting(String packageName, int newState, int flags) {
        base.setApplicationEnabledSetting(isSpoofPackage(packageName) ? App.realPackageName() : packageName, newState, flags);
    }

    @Override
    public int getApplicationEnabledSetting(String packageName) {
        return base.getApplicationEnabledSetting(isSpoofPackage(packageName) ? App.realPackageName() : packageName);
    }

    @Override
    public String getInstallerPackageName(String packageName) {
        return base.getInstallerPackageName(isSpoofPackage(packageName) ? App.realPackageName() : packageName);
    }

    @Override
    public void setInstallerPackageName(String targetPackage, String installerPackageName) {
        base.setInstallerPackageName(targetPackage, installerPackageName);
    }

    @Override
    public boolean isSafeMode() {
        return base.isSafeMode();
    }

    @Override
    public boolean canRequestPackageInstalls() {
        return base.canRequestPackageInstalls();
    }

    @Override
    public PackageInstaller getPackageInstaller() {
        return base.getPackageInstaller();
    }

    @Override
    public boolean isPermissionRevokedByPolicy(String permName, String pkgName) {
        return base.isPermissionRevokedByPolicy(permName, isSpoofPackage(pkgName) ? App.realPackageName() : pkgName);
    }
}